use std::fs;
use std::net::IpAddr;
use std::path::{Path, PathBuf};
use std::sync::{Arc, RwLock};

use anyhow::{anyhow, Context, Result};
use dashmap::DashMap;
use rcgen::{
    BasicConstraints, Certificate, CertificateParams, DnType, ExtendedKeyUsagePurpose, IsCa,
    KeyPair, KeyUsagePurpose, SanType, PKCS_ECDSA_P256_SHA256,
};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use rustls::ServerConfig;
use serde::Serialize;
use md5::Md5;
use sha2::{Digest, Sha256};
use ::time::{Duration, OffsetDateTime};
use x509_parser::prelude::{ASN1Time, FromDer, X509Certificate, X509Name};

const CA_CERT_FILENAME: &str = "skynet_ca.crt";
const CA_KEY_FILENAME: &str = "skynet_ca.key";
const CA_COMMON_NAME: &str = "SkyNet Local Debug CA";
const CA_ORG_NAME: &str = "SkyNet";

#[derive(Debug, Clone, Serialize)]
pub struct CaInfo {
    pub exists: bool,
    pub cert_path: String,
    pub subject_hash_name: String,
    pub sha256_fingerprint: String,
    pub subject: String,
    pub not_before: String,
    pub not_after: String,
}

struct CaMaterial {
    ca_cert_rcgen: Certificate,
    ca_key_pair: KeyPair,
    info: CaInfo,
}

pub struct CaManager {
    ca_dir: PathBuf,
    material: RwLock<CaMaterial>,
    leaf_cache: DashMap<String, Arc<ServerConfig>>,
}

impl CaManager {
    /// Load existing CA from `<data_dir>/ca/` or generate a fresh one on first run.
    pub fn load_or_create(data_dir: &Path) -> Result<Self> {
        let ca_dir = data_dir.join("ca");
        fs::create_dir_all(&ca_dir)
            .with_context(|| format!("failed to create CA dir {}", ca_dir.display()))?;

        let cert_path = ca_dir.join(CA_CERT_FILENAME);
        let key_path = ca_dir.join(CA_KEY_FILENAME);

        let material = if cert_path.exists() && key_path.exists() {
            match Self::load_from_disk(&cert_path, &key_path) {
                Ok(m) => m,
                Err(err) => {
                    tracing::warn!("Existing CA failed to load ({err}), regenerating new CA");
                    Self::generate_and_save(&cert_path, &key_path)?
                }
            }
        } else {
            Self::generate_and_save(&cert_path, &key_path)?
        };

        Ok(Self {
            ca_dir,
            material: RwLock::new(material),
            leaf_cache: DashMap::new(),
        })
    }

    pub fn info(&self) -> CaInfo {
        self.material.read().unwrap().info.clone()
    }

    /// Regenerate the Root CA on disk and clear the dynamic leaf certificate cache.
    pub fn regenerate(&self) -> Result<CaInfo> {
        fs::create_dir_all(&self.ca_dir)?;
        let cert_path = self.ca_dir.join(CA_CERT_FILENAME);
        let key_path = self.ca_dir.join(CA_KEY_FILENAME);

        let new_material = Self::generate_and_save(&cert_path, &key_path)?;
        let info = new_material.info.clone();

        {
            let mut guard = self.material.write().unwrap();
            *guard = new_material;
        }
        self.leaf_cache.clear();
        Ok(info)
    }

    /// Return a cached or freshly signed `rustls::ServerConfig` for the given SNI hostname or IP.
    pub fn server_config_for_host(&self, host: &str) -> Result<Arc<ServerConfig>> {
        let key = host.trim().to_ascii_lowercase();
        if let Some(cached) = self.leaf_cache.get(&key) {
            return Ok(Arc::clone(cached.value()));
        }

        let (leaf_der, leaf_key_der) = {
            let guard = self.material.read().unwrap();
            let mut params = CertificateParams::default();
            params.distinguished_name.push(DnType::CommonName, key.clone());
            params.distinguished_name.push(DnType::OrganizationName, CA_ORG_NAME);

            let now = OffsetDateTime::now_utc();
            params.not_before = now - Duration::days(1);
            // Keep leaf validity within 180 days (under CA/B Forum's 200-day limit effective Mar 2026)
            params.not_after = now + Duration::days(180);
            params.is_ca = IsCa::NoCa;
            // ECDSA P-256 leaf certs must only set DigitalSignature (RFC 5480 / Chromium KeyUsage check)
            params.key_usages = vec![KeyUsagePurpose::DigitalSignature];
            params.extended_key_usages = vec![ExtendedKeyUsagePurpose::ServerAuth];

            if let Ok(ip) = key.parse::<IpAddr>() {
                params.subject_alt_names = vec![SanType::IpAddress(ip)];
            } else {
                let ia5 = rcgen::Ia5String::try_from(key.clone())
                    .with_context(|| format!("invalid DNS name for SAN: {key}"))?;
                params.subject_alt_names = vec![SanType::DnsName(ia5)];
            }

            let leaf_key = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)
                .context("failed to generate leaf ECDSA P-256 key")?;
            let leaf_cert = params
                .signed_by(&leaf_key, &guard.ca_cert_rcgen, &guard.ca_key_pair)
                .context("failed to sign leaf certificate with Root CA")?;

            (
                leaf_cert.der().to_vec(),
                leaf_key.serialize_der(),
            )
        };

        // Only send the leaf certificate (RFC 8446 §4.4.2: self-signed trust anchors should be omitted)
        let cert_chain = vec![CertificateDer::from(leaf_der)];
        let private_key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(leaf_key_der));

        let mut server_config = ServerConfig::builder()
            .with_no_client_auth()
            .with_single_cert(cert_chain, private_key)
            .context("failed to build rustls ServerConfig for leaf cert")?;
        server_config.alpn_protocols = vec![b"http/1.1".to_vec()];

        let arc = Arc::new(server_config);
        // Cap cache size to prevent unbounded growth in long-running sessions
        if self.leaf_cache.len() > 2048 {
            self.leaf_cache.clear();
        }
        self.leaf_cache.insert(key, Arc::clone(&arc));
        Ok(arc)
    }

    fn load_from_disk(cert_path: &Path, key_path: &Path) -> Result<CaMaterial> {
        let cert_pem = fs::read_to_string(cert_path)
            .with_context(|| format!("failed to read {}", cert_path.display()))?;
        let key_pem = fs::read_to_string(key_path)
            .with_context(|| format!("failed to read {}", key_path.display()))?;

        let ca_key_pair = KeyPair::from_pem(&key_pem).context("invalid CA private key PEM")?;

        let mut reader = std::io::Cursor::new(cert_pem.as_bytes());
        let cert_der = rustls_pemfile::certs(&mut reader)
            .next()
            .ok_or_else(|| anyhow!("no certificate found in {}", cert_path.display()))??
            .to_vec();

        let params = CertificateParams::from_ca_cert_pem(&cert_pem)
            .context("failed to parse CA cert params from PEM")?;
        let ca_cert_rcgen = params
            .self_signed(&ca_key_pair)
            .context("failed to construct rcgen CA issuer")?;

        let info = build_ca_info(cert_path, &cert_der)?;
        Ok(CaMaterial {
            ca_cert_rcgen,
            ca_key_pair,
            info,
        })
    }

    fn generate_and_save(cert_path: &Path, key_path: &Path) -> Result<CaMaterial> {
        let mut params = CertificateParams::default();
        params
            .distinguished_name
            .push(DnType::CommonName, CA_COMMON_NAME);
        params
            .distinguished_name
            .push(DnType::OrganizationName, CA_ORG_NAME);

        let now = OffsetDateTime::now_utc();
        params.not_before = now - Duration::days(1);
        params.not_after = now + Duration::days(3650);
        params.is_ca = IsCa::Ca(BasicConstraints::Unconstrained);
        params.key_usages = vec![
            KeyUsagePurpose::KeyCertSign,
            KeyUsagePurpose::CrlSign,
            KeyUsagePurpose::DigitalSignature,
        ];

        let ca_key_pair = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)
            .context("failed to generate Root CA ECDSA P-256 key")?;
        let ca_cert_rcgen = params
            .self_signed(&ca_key_pair)
            .context("failed to self-sign Root CA certificate")?;

        let cert_pem = ca_cert_rcgen.pem();
        let key_pem = ca_key_pair.serialize_pem();
        let cert_der = ca_cert_rcgen.der().to_vec();

        fs::write(cert_path, &cert_pem)
            .with_context(|| format!("failed to write {}", cert_path.display()))?;
        fs::write(key_path, &key_pem)
            .with_context(|| format!("failed to write {}", key_path.display()))?;

        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(key_path, fs::Permissions::from_mode(0o600));
            let _ = fs::set_permissions(cert_path, fs::Permissions::from_mode(0o644));
        }

        let info = build_ca_info(cert_path, &cert_der)?;
        Ok(CaMaterial {
            ca_cert_rcgen,
            ca_key_pair,
            info,
        })
    }
}

fn build_ca_info(cert_path: &Path, cert_der: &[u8]) -> Result<CaInfo> {
    let (_, cert) = X509Certificate::from_der(cert_der)
        .map_err(|e| anyhow!("failed to parse X.509 DER: {e}"))?;

    let subject_hash_name = compute_openssl_subject_hash(cert.subject())?;
    let sha256_fingerprint = compute_sha256_fingerprint(cert_der);

    let cn = cert
        .subject()
        .iter_common_name()
        .next()
        .and_then(|a| a.as_str().ok())
        .unwrap_or(CA_COMMON_NAME);
    let org = cert
        .subject()
        .iter_organization()
        .next()
        .and_then(|a| a.as_str().ok())
        .unwrap_or(CA_ORG_NAME);
    let subject = format!("CN={cn}, O={org}");

    let not_before = format_x509_time(cert.validity().not_before);
    let not_after = format_x509_time(cert.validity().not_after);

    Ok(CaInfo {
        exists: true,
        cert_path: cert_path.to_string_lossy().into_owned(),
        subject_hash_name,
        sha256_fingerprint,
        subject,
        not_before,
        not_after,
    })
}

fn format_x509_time(t: ASN1Time) -> String {
    let dt = t.to_datetime();
    let format = ::time::format_description::well_known::Rfc3339;
    dt.format(&format).unwrap_or_else(|_| t.to_string())
}

pub fn compute_sha256_fingerprint(der: &[u8]) -> String {
    let digest = Sha256::digest(der);
    digest
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(":")
}

/// Compute OpenSSL `X509_NAME_hash_old` (`openssl x509 -subject_hash_old -noout`),
/// which Android's Conscrypt `TrustedCertificateStore` (`/system/etc/security/cacerts/<hash>.0`) uses.
///
/// Algorithm: MD5 hash of the raw DER-encoded Subject X509Name (including outer SEQUENCE tag/length),
/// taking the first 4 bytes as a little-endian `u32`.
pub fn compute_openssl_subject_hash(subject: &X509Name<'_>) -> Result<String> {
    let digest = Md5::digest(subject.as_raw());
    let hash_u32 = u32::from_le_bytes([digest[0], digest[1], digest[2], digest[3]]);
    Ok(format!("{hash_u32:08x}.0"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_ca_generate_load_and_leaf_cert() {
        let dir = tempfile::tempdir().unwrap();
        let mgr = CaManager::load_or_create(dir.path()).unwrap();
        let info1 = mgr.info();

        assert!(info1.exists);
        assert!(info1.subject_hash_name.ends_with(".0"));
        assert_eq!(info1.subject_hash_name.len(), 10);
        assert_eq!(info1.sha256_fingerprint.split(':').count(), 32);
        assert!(info1.subject.contains("SkyNet Local Debug CA"));

        // Reloading from disk preserves exact same fingerprint & hash
        let mgr2 = CaManager::load_or_create(dir.path()).unwrap();
        let info2 = mgr2.info();
        assert_eq!(info1.sha256_fingerprint, info2.sha256_fingerprint);
        assert_eq!(info1.subject_hash_name, info2.subject_hash_name);

        // Dynamic leaf cert generation for DNS & IP
        let cfg1 = mgr2.server_config_for_host("api.example.com").unwrap();
        let cfg1_cached = mgr2.server_config_for_host("API.EXAMPLE.COM").unwrap();
        assert!(Arc::ptr_eq(&cfg1, &cfg1_cached));

        let _cfg_ip = mgr2.server_config_for_host("127.0.0.1").unwrap();

        // Regenerating changes fingerprint and clears leaf cache
        let info3 = mgr2.regenerate().unwrap();
        assert_ne!(info1.sha256_fingerprint, info3.sha256_fingerprint);
        let cfg1_new = mgr2.server_config_for_host("api.example.com").unwrap();
        assert!(!Arc::ptr_eq(&cfg1, &cfg1_new));
    }
}
