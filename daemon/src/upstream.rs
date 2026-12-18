use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;

use anyhow::{anyhow, bail, Context, Result};
use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine;
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, RootCertStore, SignatureScheme};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::TcpStream;

use crate::config::{resolve_host_mapping, HostMapping, UpstreamProxyConfig};

const DIAL_TIMEOUT: Duration = Duration::from_secs(30);

/// Build the strict (default) upstream TLS ClientConfig backed by WebPKI roots.
pub fn build_strict_tls_config() -> Arc<ClientConfig> {
    let mut root_store = RootCertStore::empty();
    root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());

    let mut tls_cfg = ClientConfig::builder()
        .with_root_certificates(root_store)
        .with_no_client_auth();
    tls_cfg.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    Arc::new(tls_cfg)
}

/// Build an insecure upstream TLS ClientConfig that accepts self-signed or
/// expired upstream certificates when explicitly enabled for dev/test servers.
pub fn build_insecure_tls_config() -> Arc<ClientConfig> {
    let mut tls_cfg = ClientConfig::builder()
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(NoCertificateVerification))
        .with_no_client_auth();
    tls_cfg.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    Arc::new(tls_cfg)
}

#[derive(Debug)]
struct NoCertificateVerification;

impl ServerCertVerifier for NoCertificateVerification {
    fn verify_server_cert(
        &self,
        _end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> std::result::Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        _message: &[u8],
        _cert: &CertificateDer<'_>,
        _dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        Ok(HandshakeSignatureValid::assertion())
    }

    fn verify_tls13_signature(
        &self,
        _message: &[u8],
        _cert: &CertificateDer<'_>,
        _dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        Ok(HandshakeSignatureValid::assertion())
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        #[allow(deprecated)]
        let provider = rustls::crypto::ring::default_provider();
        provider.signature_verification_algorithms.supported_schemes()
    }
}

#[derive(Debug, Clone)]
pub struct DialOptions {
    pub upstream_proxy: Option<UpstreamProxyConfig>,
    pub host_mappings: Vec<HostMapping>,
    pub ignore_upstream_tls_errors: bool,
}

impl DialOptions {
    pub fn tls_config(
        &self,
        strict: &Arc<ClientConfig>,
        insecure: &Arc<ClientConfig>,
    ) -> Arc<ClientConfig> {
        if self.ignore_upstream_tls_errors {
            Arc::clone(insecure)
        } else {
            Arc::clone(strict)
        }
    }
}

/// Connect a TCP stream to `(host, port)` honouring custom Hosts overrides and
/// optional HTTP CONNECT / SOCKS5 upstream proxy.
/// Returns `(stream, remote_addr_display)`.
pub async fn connect_upstream_tcp(
    host: &str,
    port: u16,
    fallback_addr: Option<SocketAddr>,
    opts: &DialOptions,
) -> Result<(TcpStream, String)> {
    // 1. Apply custom host mapping first (overrides both DNS and transparent orig_dst).
    let (dial_host, dial_port, mapped_override) =
        if let Some((target, port_override)) = resolve_host_mapping(host, &opts.host_mappings) {
            (target, port_override.unwrap_or(port), true)
        } else {
            (host.to_string(), port, false)
        };

    // 2. Route through upstream proxy when configured and enabled.
    if let Some(ref proxy) = opts.upstream_proxy {
        if proxy.is_active() {
            let stream = match proxy.scheme.to_ascii_lowercase().as_str() {
                "socks5" | "socks5h" => {
                    connect_via_socks5(proxy, &dial_host, dial_port).await?
                }
                "http" | "https" => {
                    connect_via_http_connect(proxy, &dial_host, dial_port).await?
                }
                other => bail!("unsupported upstream proxy scheme: {other}"),
            };
            let _ = stream.set_nodelay(true);
            let label = format!(
                "{dial_host}:{dial_port} via {}://{}:{}",
                proxy.scheme, proxy.host, proxy.port
            );
            return Ok((stream, label));
        }
    }

    // 3. Direct TCP connection (respecting transparent orig_dst when no custom host mapping matched).
    let tcp = if !mapped_override {
        if let Some(addr) = fallback_addr {
            tokio::time::timeout(DIAL_TIMEOUT, TcpStream::connect(addr))
                .await
                .context("upstream TCP connect timed out")??
        } else {
            tokio::time::timeout(DIAL_TIMEOUT, TcpStream::connect((dial_host.as_str(), dial_port)))
                .await
                .context("upstream TCP connect timed out")??
        }
    } else {
        tokio::time::timeout(DIAL_TIMEOUT, TcpStream::connect((dial_host.as_str(), dial_port)))
            .await
            .context("mapped host TCP connect timed out")??
    };
    let _ = tcp.set_nodelay(true);
    let remote = tcp
        .peer_addr()
        .map(|a| a.to_string())
        .unwrap_or_else(|_| format!("{dial_host}:{dial_port}"));
    Ok((tcp, remote))
}

async fn connect_via_http_connect(
    proxy: &UpstreamProxyConfig,
    target_host: &str,
    target_port: u16,
) -> Result<TcpStream> {
    let stream = tokio::time::timeout(
        DIAL_TIMEOUT,
        TcpStream::connect((proxy.host.as_str(), proxy.port)),
    )
    .await
    .context("upstream HTTP proxy connect timed out")?
    .with_context(|| {
        format!(
            "failed to connect to upstream HTTP proxy {}:{}",
            proxy.host, proxy.port
        )
    })?;
    let _ = stream.set_nodelay(true);

    let authority = if target_host.contains(':') && !target_host.starts_with('[') {
        format!("[{target_host}]:{target_port}")
    } else {
        format!("{target_host}:{target_port}")
    };

    let mut req = format!("CONNECT {authority} HTTP/1.1\r\nHost: {authority}\r\nProxy-Connection: Keep-Alive\r\n");
    if !proxy.username.is_empty() || !proxy.password.is_empty() {
        let cred = format!("{}:{}", proxy.username, proxy.password);
        let encoded = BASE64_STANDARD.encode(cred.as_bytes());
        req.push_str(&format!("Proxy-Authorization: Basic {encoded}\r\n"));
    }
    req.push_str("\r\n");

    let mut stream = stream;
    tokio::time::timeout(DIAL_TIMEOUT, stream.write_all(req.as_bytes()))
        .await
        .context("upstream HTTP CONNECT write timed out")??;
    stream.flush().await?;

    let mut reader = BufReader::new(stream);
    let mut status_line = String::new();
    let n = tokio::time::timeout(DIAL_TIMEOUT, reader.read_line(&mut status_line))
        .await
        .context("upstream HTTP CONNECT response timed out")??;
    if n == 0 {
        bail!("upstream HTTP proxy closed connection before responding");
    }

    let status_code = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .ok_or_else(|| anyhow!("malformed HTTP proxy status line: {}", status_line.trim()))?;

    // Drain response headers until blank line.
    let mut header_count = 0usize;
    loop {
        let mut line = String::new();
        let read = tokio::time::timeout(DIAL_TIMEOUT, reader.read_line(&mut line))
            .await
            .context("upstream HTTP CONNECT header read timed out")??;
        if read == 0 || line == "\r\n" || line == "\n" {
            break;
        }
        header_count += 1;
        if header_count > 128 {
            bail!("upstream HTTP proxy returned too many headers");
        }
    }

    if !(200..300).contains(&status_code) {
        bail!(
            "upstream HTTP proxy rejected CONNECT {authority}: {}",
            status_line.trim()
        );
    }

    // Ensure no trailing unread bytes stay buffered inside BufReader (standard HTTP CONNECT
    // tunnel starts immediately after the blank line).
    Ok(reader.into_inner())
}

async fn connect_via_socks5(
    proxy: &UpstreamProxyConfig,
    target_host: &str,
    target_port: u16,
) -> Result<TcpStream> {
    let mut stream = tokio::time::timeout(
        DIAL_TIMEOUT,
        TcpStream::connect((proxy.host.as_str(), proxy.port)),
    )
    .await
    .context("upstream SOCKS5 proxy connect timed out")?
    .with_context(|| {
        format!(
            "failed to connect to upstream SOCKS5 proxy {}:{}",
            proxy.host, proxy.port
        )
    })?;
    let _ = stream.set_nodelay(true);

    let has_auth = !proxy.username.is_empty() || !proxy.password.is_empty();
    let greeting: &[u8] = if has_auth {
        &[0x05, 0x02, 0x00, 0x02]
    } else {
        &[0x05, 0x01, 0x00]
    };

    tokio::time::timeout(DIAL_TIMEOUT, stream.write_all(greeting))
        .await
        .context("SOCKS5 greeting write timed out")??;

    let mut method_resp = [0u8; 2];
    tokio::time::timeout(DIAL_TIMEOUT, stream.read_exact(&mut method_resp))
        .await
        .context("SOCKS5 greeting read timed out")??;
    if method_resp[0] != 0x05 {
        bail!("invalid SOCKS5 server version: {}", method_resp[0]);
    }

    match method_resp[1] {
        0x00 => {} // No authentication required
        0x02 => {
            if !has_auth {
                bail!("SOCKS5 proxy requires username/password authentication");
            }
            let user = proxy.username.as_bytes();
            let pass = proxy.password.as_bytes();
            if user.len() > 255 || pass.len() > 255 {
                bail!("SOCKS5 username/password exceeds 255 bytes");
            }
            let mut auth_req = Vec::with_capacity(3 + user.len() + pass.len());
            auth_req.push(0x01); // subnegotiation version
            auth_req.push(user.len() as u8);
            auth_req.extend_from_slice(user);
            auth_req.push(pass.len() as u8);
            auth_req.extend_from_slice(pass);
            tokio::time::timeout(DIAL_TIMEOUT, stream.write_all(&auth_req))
                .await
                .context("SOCKS5 auth write timed out")??;

            let mut auth_resp = [0u8; 2];
            tokio::time::timeout(DIAL_TIMEOUT, stream.read_exact(&mut auth_resp))
                .await
                .context("SOCKS5 auth read timed out")??;
            if auth_resp[1] != 0x00 {
                bail!("SOCKS5 authentication rejected (status={})", auth_resp[1]);
            }
        }
        0xFF => bail!("SOCKS5 proxy rejected all offered auth methods"),
        other => bail!("unsupported SOCKS5 auth method selected: {other}"),
    }

    // Build CONNECT request (ATYP: IPv4 / IPv6 / Domain).
    let mut req = Vec::with_capacity(7 + target_host.len());
    req.extend_from_slice(&[0x05, 0x01, 0x00]); // VER=5, CMD=CONNECT, RSV=0
    let clean_host = target_host
        .strip_prefix('[')
        .and_then(|s| s.strip_suffix(']'))
        .unwrap_or(target_host);
    if let Ok(ip) = clean_host.parse::<IpAddr>() {
        match ip {
            IpAddr::V4(v4) => {
                req.push(0x01);
                req.extend_from_slice(&v4.octets());
            }
            IpAddr::V6(v6) => {
                req.push(0x04);
                req.extend_from_slice(&v6.octets());
            }
        }
    } else {
        let host_bytes = clean_host.as_bytes();
        if host_bytes.is_empty() || host_bytes.len() > 255 {
            bail!("invalid SOCKS5 target domain length: {clean_host}");
        }
        req.push(0x03);
        req.push(host_bytes.len() as u8);
        req.extend_from_slice(host_bytes);
    }
    req.extend_from_slice(&target_port.to_be_bytes());

    tokio::time::timeout(DIAL_TIMEOUT, stream.write_all(&req))
        .await
        .context("SOCKS5 CONNECT write timed out")??;

    let mut head = [0u8; 4];
    tokio::time::timeout(DIAL_TIMEOUT, stream.read_exact(&mut head))
        .await
        .context("SOCKS5 CONNECT response read timed out")??;
    if head[0] != 0x05 {
        bail!("invalid SOCKS5 CONNECT reply version: {}", head[0]);
    }
    if head[1] != 0x00 {
        bail!("SOCKS5 CONNECT failed with reply code 0x{:02x}", head[1]);
    }

    // Consume BND.ADDR + BND.PORT.
    match head[3] {
        0x01 => {
            let mut rest = [0u8; 6];
            stream.read_exact(&mut rest).await?;
        }
        0x03 => {
            let mut len = [0u8; 1];
            stream.read_exact(&mut len).await?;
            let mut rest = vec![0u8; len[0] as usize + 2];
            stream.read_exact(&mut rest).await?;
        }
        0x04 => {
            let mut rest = [0u8; 18];
            stream.read_exact(&mut rest).await?;
        }
        other => bail!("invalid SOCKS5 reply ATYP: {other}"),
    }

    Ok(stream)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::net::TcpListener;

    #[tokio::test]
    async fn test_connect_via_http_connect_with_basic_auth() {
        let proxy_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy_addr = proxy_listener.local_addr().unwrap();

        let target_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let target_addr = target_listener.local_addr().unwrap();

        tokio::spawn(async move {
            if let Ok((mut s, _)) = target_listener.accept().await {
                let mut buf = [0u8; 4];
                if s.read_exact(&mut buf).await.is_ok() {
                    let _ = s.write_all(b"PONG").await;
                }
            }
        });

        tokio::spawn(async move {
            if let Ok((sock, _)) = proxy_listener.accept().await {
                let mut reader = BufReader::new(sock);
                let mut line = String::new();
                reader.read_line(&mut line).await.unwrap();
                assert!(line.starts_with(&format!("CONNECT 127.0.0.1:{}", target_addr.port())));
                let mut saw_auth = false;
                loop {
                    let mut h = String::new();
                    reader.read_line(&mut h).await.unwrap();
                    if h.to_ascii_lowercase().starts_with("proxy-authorization: basic ") {
                        saw_auth = true;
                    }
                    if h == "\r\n" || h == "\n" {
                        break;
                    }
                }
                assert!(saw_auth, "expected Proxy-Authorization header");
                let mut client = reader.into_inner();
                client
                    .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
                    .await
                    .unwrap();
                let mut upstream = TcpStream::connect(target_addr).await.unwrap();
                let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
            }
        });

        let opts = DialOptions {
            upstream_proxy: Some(UpstreamProxyConfig {
                enabled: true,
                scheme: "http".to_string(),
                host: "127.0.0.1".to_string(),
                port: proxy_addr.port(),
                username: "alice".to_string(),
                password: "secret".to_string(),
            }),
            host_mappings: vec![],
            ignore_upstream_tls_errors: false,
        };

        let (mut stream, label) =
            connect_upstream_tcp("127.0.0.1", target_addr.port(), None, &opts)
                .await
                .unwrap();
        assert!(label.contains("via http://127.0.0.1:"));
        stream.write_all(b"PING").await.unwrap();
        let mut resp = [0u8; 4];
        stream.read_exact(&mut resp).await.unwrap();
        assert_eq!(&resp, b"PONG");
    }

    #[tokio::test]
    async fn test_connect_via_socks5_with_auth_and_host_mapping() {
        let proxy_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy_addr = proxy_listener.local_addr().unwrap();

        let target_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let target_addr = target_listener.local_addr().unwrap();

        tokio::spawn(async move {
            if let Ok((mut s, _)) = target_listener.accept().await {
                let mut buf = [0u8; 2];
                if s.read_exact(&mut buf).await.is_ok() {
                    let _ = s.write_all(b"OK").await;
                }
            }
        });

        tokio::spawn(async move {
            if let Ok((mut client, _)) = proxy_listener.accept().await {
                let mut greet = [0u8; 4];
                client.read_exact(&mut greet).await.unwrap();
                assert_eq!(greet[0], 0x05);
                // Select username/password auth (0x02)
                client.write_all(&[0x05, 0x02]).await.unwrap();
                let mut auth_head = [0u8; 2];
                client.read_exact(&mut auth_head).await.unwrap();
                let mut user = vec![0u8; auth_head[1] as usize];
                client.read_exact(&mut user).await.unwrap();
                let mut plen = [0u8; 1];
                client.read_exact(&mut plen).await.unwrap();
                let mut pass = vec![0u8; plen[0] as usize];
                client.read_exact(&mut pass).await.unwrap();
                assert_eq!(&user, b"dev");
                assert_eq!(&pass, b"pw");
                client.write_all(&[0x01, 0x00]).await.unwrap();

                let mut req_head = [0u8; 4];
                client.read_exact(&mut req_head).await.unwrap();
                assert_eq!(req_head[0], 0x05);
                assert_eq!(req_head[1], 0x01);
                assert_eq!(req_head[3], 0x01); // IPv4 (mapped from fake.dev -> 127.0.0.1)
                let mut addr_port = [0u8; 6];
                client.read_exact(&mut addr_port).await.unwrap();
                let port = u16::from_be_bytes([addr_port[4], addr_port[5]]);
                assert_eq!(port, target_addr.port());
                client
                    .write_all(&[0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0])
                    .await
                    .unwrap();
                let mut upstream = TcpStream::connect(target_addr).await.unwrap();
                let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
            }
        });

        let opts = DialOptions {
            upstream_proxy: Some(UpstreamProxyConfig {
                enabled: true,
                scheme: "socks5".to_string(),
                host: "127.0.0.1".to_string(),
                port: proxy_addr.port(),
                username: "dev".to_string(),
                password: "pw".to_string(),
            }),
            host_mappings: vec![HostMapping {
                host: "*.dev.internal".to_string(),
                target: "127.0.0.1".to_string(),
                port: Some(target_addr.port()),
            }],
            ignore_upstream_tls_errors: false,
        };

        let (mut stream, _) = connect_upstream_tcp("api.dev.internal", 443, None, &opts)
            .await
            .unwrap();
        stream.write_all(b"HI").await.unwrap();
        let mut out = [0u8; 2];
        stream.read_exact(&mut out).await.unwrap();
        assert_eq!(&out, b"OK");
    }
}
