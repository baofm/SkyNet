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

#[derive(Debug, Clone)]
pub struct CaptureConfig {
    pub capturing: bool,
    pub mode: CaptureMode,
    pub target_uids: Vec<u32>,
    pub bypass_hosts: Vec<String>,
    pub block_quic: bool,
    pub port_mode: PortMode,
    pub custom_ports: Vec<u16>,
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
}
