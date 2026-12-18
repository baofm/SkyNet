use std::path::PathBuf;

use clap::Parser;
use serde::{Deserialize, Serialize};

pub const DAEMON_VERSION: &str = env!("CARGO_PKG_VERSION");

#[derive(Debug, Clone, Parser)]
#[command(name = "skynet-daemon", version, about = "SkyNet local HTTP/HTTPS debugging proxy daemon")]
pub struct CliArgs {
    /// Local port for the HTTP/HTTPS proxy (transparent & explicit)
    #[arg(long, default_value_t = 18080)]
    pub proxy_port: u16,

    /// Local port for the Control HTTP/JSON API (bound to 127.0.0.1)
    #[arg(long, default_value_t = 18081)]
    pub api_port: u16,

    /// Directory for CA certificates and persistent daemon data
    #[arg(long, default_value = "/data/local/tmp/skynet")]
    pub data_dir: PathBuf,

    /// Manage root iptables NAT/filter rules when capture starts/stops (Android/Linux)
    #[arg(long, default_value_t = false)]
    pub manage_iptables: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum CaptureMode {
    #[default]
    Whitelist,
    Blacklist,
    All,
}

impl CaptureMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            CaptureMode::Whitelist => "whitelist",
            CaptureMode::Blacklist => "blacklist",
            CaptureMode::All => "all",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, Default)]
#[serde(rename_all = "lowercase")]
pub enum PortMode {
    #[default]
    Standard,
    Custom,
    All,
}

impl PortMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            PortMode::Standard => "standard",
            PortMode::Custom => "custom",
            PortMode::All => "all",
        }
    }
}

pub fn default_custom_ports() -> Vec<u16> {
    vec![80, 443, 8080, 8443]
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct UpstreamProxyConfig {
    #[serde(default)]
    pub enabled: bool,
    #[serde(default = "default_proxy_scheme")]
    pub scheme: String, // "http" | "socks5"
    #[serde(default)]
    pub host: String,
    #[serde(default = "default_upstream_proxy_port")]
    pub port: u16,
    #[serde(default)]
    pub username: String,
    #[serde(default)]
    pub password: String,
}

fn default_proxy_scheme() -> String {
    "http".to_string()
}

fn default_upstream_proxy_port() -> u16 {
    7890
}

impl Default for UpstreamProxyConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            scheme: default_proxy_scheme(),
            host: String::new(),
            port: default_upstream_proxy_port(),
            username: String::new(),
            password: String::new(),
        }
    }
}

impl UpstreamProxyConfig {
    pub fn is_active(&self) -> bool {
        self.enabled && !self.host.trim().is_empty() && self.port > 0
    }

    pub fn normalized(mut self) -> Self {
        let scheme = self.scheme.trim().to_ascii_lowercase();
        self.scheme = match scheme.as_str() {
            "socks5" | "socks5h" => "socks5".to_string(),
            _ => "http".to_string(),
        };
        self.host = self.host.trim().to_string();
        self.username = self.username.trim().to_string();
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HostMapping {
    pub host: String,
    pub target: String,
    #[serde(default)]
    pub port: Option<u16>,
}

#[derive(Debug, Clone)]
pub struct CaptureConfig {
    pub capturing: bool,
    pub mode: CaptureMode,
    pub target_uids: Vec<u32>,
    pub bypass_hosts: Vec<String>,
    pub block_quic: bool,
    pub port_mode: PortMode,
    pub custom_ports: Vec<u16>,
    pub upstream_proxy: Option<UpstreamProxyConfig>,
    pub host_mappings: Vec<HostMapping>,
    pub ignore_upstream_tls_errors: bool,
}

impl Default for CaptureConfig {
    fn default() -> Self {
        Self {
            capturing: false,
            mode: CaptureMode::Whitelist,
            target_uids: Vec::new(),
            bypass_hosts: Vec::new(),
            block_quic: true,
            port_mode: PortMode::Standard,
            custom_ports: default_custom_ports(),
            upstream_proxy: None,
            host_mappings: Vec::new(),
            ignore_upstream_tls_errors: false,
        }
    }
}

/// Strip optional `:port` suffix from a host string (handling IPv6 bracketed literals).
pub fn normalize_host(host: &str) -> String {
    let h = host.trim();
    if let Some(rest) = h.strip_prefix('[') {
        if let Some(end) = rest.find(']') {
            return rest[..end].to_ascii_lowercase();
        }
    }
    match h.rsplit_once(':') {
        Some((name, port)) if !name.contains(':') && port.chars().all(|c| c.is_ascii_digit()) => {
            name.to_ascii_lowercase()
        }
        _ => h.to_ascii_lowercase(),
    }
}

/// Check if a hostname matches any bypass pattern.
/// Supports:
/// - exact host: `api.example.com`
/// - leading wildcard domain: `*.example.com` (matches `a.example.com`, `a.b.example.com`, and `example.com`, but NOT `notexample.com`)
/// - general glob with `*`
pub fn host_matches_bypass(host: &str, patterns: &[String]) -> bool {
    let normalized = normalize_host(host);
    if normalized.is_empty() {
        return false;
    }

    for raw_pattern in patterns {
        let pat = normalize_host(raw_pattern);
        if pat.is_empty() {
            continue;
        }
        if pat == "*" {
            return true;
        }
        if let Some(suffix) = pat.strip_prefix("*.") {
            if normalized == suffix || normalized.ends_with(&format!(".{suffix}")) {
                return true;
            }
        } else if pat.contains('*') {
            if wildcard_match(&pat, &normalized) {
                return true;
            }
        } else if normalized == pat {
            return true;
        }
    }
    false
}

/// Resolve custom host mapping (`host -> (target_host_or_ip, optional_port)`).
/// Supports exact host, `*.domain.com` wildcards, and glob patterns.
/// Target itself may optionally include `:port` (e.g. `127.0.0.1:8080` or `[::1]:8080`).
pub fn resolve_host_mapping(host: &str, mappings: &[HostMapping]) -> Option<(String, Option<u16>)> {
    let normalized = normalize_host(host);
    if normalized.is_empty() {
        return None;
    }
    for entry in mappings {
        let pat = normalize_host(&entry.host);
        if pat.is_empty() {
            continue;
        }
        let matched = if pat == "*" {
            true
        } else if let Some(suffix) = pat.strip_prefix("*.") {
            normalized == suffix || normalized.ends_with(&format!(".{suffix}"))
        } else if pat.contains('*') {
            wildcard_match(&pat, &normalized)
        } else {
            normalized == pat
        };
        if !matched {
            continue;
        }
        let raw_target = entry.target.trim();
        if raw_target.is_empty() {
            continue;
        }
        let (target_host, embedded_port) = split_target_host_port(raw_target);
        if target_host.is_empty() {
            continue;
        }
        return Some((target_host, entry.port.or(embedded_port)));
    }
    None
}

fn split_target_host_port(raw: &str) -> (String, Option<u16>) {
    let trimmed = raw.trim();
    if let Some(rest) = trimmed.strip_prefix('[') {
        if let Some(end) = rest.find(']') {
            let ip = rest[..end].to_string();
            let port = rest[end + 1..]
                .strip_prefix(':')
                .and_then(|p| p.parse::<u16>().ok());
            return (ip, port);
        }
    }
    if let Some((h, p)) = trimmed.rsplit_once(':') {
        if !h.contains(':') {
            if let Ok(port) = p.parse::<u16>() {
                return (h.trim().to_string(), Some(port));
            }
        }
    }
    (trimmed.to_string(), None)
}

/// Match a URL against a substring or wildcard (`*`) pattern (case-insensitive).
pub fn url_matches_pattern(url: &str, pattern: &str) -> bool {
    let pat = pattern.trim();
    if pat.is_empty() {
        return false;
    }
    let url_lower = url.to_ascii_lowercase();
    let pat_lower = pat.to_ascii_lowercase();
    if pat_lower == "*" {
        return true;
    }
    if pat_lower.contains('*') {
        let wrapped = format!("*{pat_lower}*");
        wildcard_match(&wrapped, &url_lower)
    } else {
        url_lower.contains(&pat_lower)
    }
}

pub(crate) fn wildcard_match(pattern: &str, text: &str) -> bool {
    let p: Vec<char> = pattern.chars().collect();
    let t: Vec<char> = text.chars().collect();
    let (mut pi, mut ti) = (0, 0);
    let mut star_idx: Option<usize> = None;
    let mut match_idx = 0;

    while ti < t.len() {
        if pi < p.len() && p[pi] == t[ti] {
            pi += 1;
            ti += 1;
        } else if pi < p.len() && p[pi] == '*' {
            star_idx = Some(pi);
            match_idx = ti;
            pi += 1;
        } else if let Some(si) = star_idx {
            pi = si + 1;
            match_idx += 1;
            ti = match_idx;
        } else {
            return false;
        }
    }
    while pi < p.len() && p[pi] == '*' {
        pi += 1;
    }
    pi == p.len()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_bypass_host_matching() {
        let patterns = vec![
            "*.icbc.com.cn".to_string(),
            "*.alipay.com".to_string(),
            "exact.example.org".to_string(),
            "api-*.internal.net".to_string(),
        ];

        assert!(host_matches_bypass("m.icbc.com.cn", &patterns));
        assert!(host_matches_bypass("a.b.icbc.com.cn:443", &patterns));
        assert!(host_matches_bypass("ICBC.COM.CN", &patterns));
        assert!(!host_matches_bypass("evil-icbc.com.cn", &patterns));

        assert!(host_matches_bypass("mapi.alipay.com", &patterns));
        assert!(host_matches_bypass("exact.example.org", &patterns));
        assert!(!host_matches_bypass("sub.exact.example.org", &patterns));

        assert!(host_matches_bypass("api-v2.internal.net", &patterns));
        assert!(!host_matches_bypass("web-v2.internal.net", &patterns));
    }

    #[test]
    fn test_resolve_host_mapping() {
        let mappings = vec![
            HostMapping {
                host: "api.example.com".to_string(),
                target: "192.168.1.50:8443".to_string(),
                port: None,
            },
            HostMapping {
                host: "*.dev.local".to_string(),
                target: "127.0.0.1".to_string(),
                port: Some(9000),
            },
            HostMapping {
                host: "ipv6.test".to_string(),
                target: "[::1]:8080".to_string(),
                port: None,
            },
        ];

        assert_eq!(
            resolve_host_mapping("API.EXAMPLE.COM:443", &mappings),
            Some(("192.168.1.50".to_string(), Some(8443)))
        );
        assert_eq!(
            resolve_host_mapping("pay.dev.local", &mappings),
            Some(("127.0.0.1".to_string(), Some(9000)))
        );
        assert_eq!(
            resolve_host_mapping("ipv6.test", &mappings),
            Some(("::1".to_string(), Some(8080)))
        );
        assert_eq!(resolve_host_mapping("other.example.com", &mappings), None);
    }
}
