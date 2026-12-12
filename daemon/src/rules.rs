use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::RwLock;

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};

use crate::config::url_matches_pattern;

const REWRITE_RULES_FILE: &str = "rewrite_rules.json";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RewriteRule {
    pub id: u64,
    pub name: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    pub url_pattern: String,
    #[serde(default)]
    pub method: String,
    pub action_type: String, // "rewrite_headers" | "map_local" | "map_remote"
    #[serde(default)]
    pub add_req_headers: Vec<(String, String)>,
    #[serde(default)]
    pub add_res_headers: Vec<(String, String)>,
    #[serde(default)]
    pub remove_req_headers: Vec<String>,
    #[serde(default)]
    pub remove_res_headers: Vec<String>,
    #[serde(default = "default_mock_status")]
    pub mock_status: u16,
    #[serde(default = "default_mock_content_type")]
    pub mock_content_type: String,
    #[serde(default)]
    pub mock_body: String,
    #[serde(default)]
    pub map_remote_url: String,
    #[serde(default)]
    pub res_body_replace_from: String,
    #[serde(default)]
    pub res_body_replace_to: String,
    #[serde(default)]
    pub delay_ms: u64,
}

#[derive(Debug, Clone, Deserialize)]
pub struct UpsertRewriteRuleRequest {
    #[serde(default)]
    pub id: Option<u64>,
    pub name: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    pub url_pattern: String,
    #[serde(default)]
    pub method: String,
    #[serde(default = "default_action_type")]
    pub action_type: String,
    #[serde(default)]
    pub add_req_headers: Vec<(String, String)>,
    #[serde(default)]
    pub add_res_headers: Vec<(String, String)>,
    #[serde(default)]
    pub remove_req_headers: Vec<String>,
    #[serde(default)]
    pub remove_res_headers: Vec<String>,
    #[serde(default = "default_mock_status")]
    pub mock_status: u16,
    #[serde(default = "default_mock_content_type")]
    pub mock_content_type: String,
    #[serde(default)]
    pub mock_body: String,
    #[serde(default)]
    pub map_remote_url: String,
    #[serde(default)]
    pub res_body_replace_from: String,
    #[serde(default)]
    pub res_body_replace_to: String,
    #[serde(default)]
    pub delay_ms: u64,
}

fn default_true() -> bool {
    true
}

fn default_action_type() -> String {
    "rewrite_headers".to_string()
}

fn default_mock_status() -> u16 {
    200
}

fn default_mock_content_type() -> String {
    "application/json".to_string()
}

pub struct RuleManager {
    storage_path: PathBuf,
    next_id: AtomicU64,
    rules: RwLock<Vec<RewriteRule>>,
}

impl RuleManager {
    pub fn load_or_create(data_dir: &Path) -> Self {
        let storage_path = data_dir.join(REWRITE_RULES_FILE);
        let rules: Vec<RewriteRule> = if storage_path.exists() {
            match fs::read_to_string(&storage_path)
                .ok()
                .and_then(|raw| serde_json::from_str::<Vec<RewriteRule>>(&raw).ok())
            {
                Some(loaded) => loaded,
                None => {
                    tracing::warn!(
                        "Failed to parse {}, starting with empty rewrite rules",
                        storage_path.display()
                    );
                    Vec::new()
                }
            }
        } else {
            Vec::new()
        };

        let max_id = rules.iter().map(|r| r.id).max().unwrap_or(0);
        Self {
            storage_path,
            next_id: AtomicU64::new(max_id + 1),
            rules: RwLock::new(rules),
        }
    }

    pub fn list(&self) -> Vec<RewriteRule> {
        self.rules.read().unwrap().clone()
    }

    pub fn upsert(&self, req: UpsertRewriteRuleRequest) -> Result<RewriteRule> {
        let mut guard = self.rules.write().unwrap();

        let action_type = if req.action_type.eq_ignore_ascii_case("map_local") {
            "map_local".to_string()
        } else if req.action_type.eq_ignore_ascii_case("map_remote") {
            "map_remote".to_string()
        } else {
            "rewrite_headers".to_string()
        };

        let saved = if let Some(existing_id) = req.id {
            if let Some(existing) = guard.iter_mut().find(|r| r.id == existing_id) {
                existing.name = req.name;
                existing.enabled = req.enabled;
                existing.url_pattern = req.url_pattern;
                existing.method = req.method.trim().to_ascii_uppercase();
                existing.action_type = action_type;
                existing.add_req_headers = req.add_req_headers;
                existing.add_res_headers = req.add_res_headers;
                existing.remove_req_headers = req.remove_req_headers;
                existing.remove_res_headers = req.remove_res_headers;
                existing.mock_status = req.mock_status;
                existing.mock_content_type = req.mock_content_type;
                existing.mock_body = req.mock_body;
                existing.map_remote_url = req.map_remote_url;
                existing.res_body_replace_from = req.res_body_replace_from;
                existing.res_body_replace_to = req.res_body_replace_to;
                existing.delay_ms = req.delay_ms;
                existing.clone()
            } else {
                let id = self.next_id.fetch_add(1, Ordering::Relaxed);
                let rule = RewriteRule {
                    id,
                    name: req.name,
                    enabled: req.enabled,
                    url_pattern: req.url_pattern,
                    method: req.method.trim().to_ascii_uppercase(),
                    action_type,
                    add_req_headers: req.add_req_headers,
                    add_res_headers: req.add_res_headers,
                    remove_req_headers: req.remove_req_headers,
                    remove_res_headers: req.remove_res_headers,
                    mock_status: req.mock_status,
                    mock_content_type: req.mock_content_type,
                    mock_body: req.mock_body,
                    map_remote_url: req.map_remote_url,
                    res_body_replace_from: req.res_body_replace_from,
                    res_body_replace_to: req.res_body_replace_to,
                    delay_ms: req.delay_ms,
                };
                guard.push(rule.clone());
                rule
            }
        } else {
            let id = self.next_id.fetch_add(1, Ordering::Relaxed);
            let rule = RewriteRule {
                id,
                name: req.name,
                enabled: req.enabled,
                url_pattern: req.url_pattern,
                method: req.method.trim().to_ascii_uppercase(),
                action_type,
                add_req_headers: req.add_req_headers,
                add_res_headers: req.add_res_headers,
                remove_req_headers: req.remove_req_headers,
                remove_res_headers: req.remove_res_headers,
                mock_status: req.mock_status,
                mock_content_type: req.mock_content_type,
                mock_body: req.mock_body,
                map_remote_url: req.map_remote_url,
                res_body_replace_from: req.res_body_replace_from,
                res_body_replace_to: req.res_body_replace_to,
                delay_ms: req.delay_ms,
            };
            guard.push(rule.clone());
            rule
        };

        self.persist_locked(&guard)?;
        Ok(saved)
    }

    pub fn toggle(&self, id: u64) -> Result<Option<RewriteRule>> {
        let mut guard = self.rules.write().unwrap();
        let updated = if let Some(rule) = guard.iter_mut().find(|r| r.id == id) {
            rule.enabled = !rule.enabled;
            Some(rule.clone())
        } else {
            None
        };
        if updated.is_some() {
            self.persist_locked(&guard)?;
        }
        Ok(updated)
    }

    pub fn delete(&self, id: u64) -> Result<bool> {
        let mut guard = self.rules.write().unwrap();
        let before = guard.len();
        guard.retain(|r| r.id != id);
        let removed = guard.len() != before;
        if removed {
            self.persist_locked(&guard)?;
        }
        Ok(removed)
    }

    /// Return the first enabled rewrite rule matching `method` and `url`.
    pub fn find_match(&self, method: &str, url: &str) -> Option<RewriteRule> {
        let guard = self.rules.read().unwrap();
        guard
            .iter()
            .find(|r| {
                if !r.enabled {
                    return false;
                }
                if !r.method.trim().is_empty() && !r.method.trim().eq_ignore_ascii_case(method) {
                    return false;
                }
                url_matches_pattern(url, &r.url_pattern)
            })
            .cloned()
    }

    fn persist_locked(&self, rules: &[RewriteRule]) -> Result<()> {
        if let Some(parent) = self.storage_path.parent() {
            fs::create_dir_all(parent)
                .with_context(|| format!("failed to create dir {}", parent.display()))?;
        }
        let json = serde_json::to_string_pretty(rules)
            .context("failed to serialize rewrite rules")?;
        fs::write(&self.storage_path, json)
            .with_context(|| format!("failed to write {}", self.storage_path.display()))?;
        Ok(())
    }
}

/// Apply header additions/overrides (case-insensitive replacement if header already exists).
pub fn apply_header_overrides(headers: &mut Vec<(String, String)>, overrides: &[(String, String)]) {
    for (k, v) in overrides {
        let key = k.trim();
        if key.is_empty() {
            continue;
        }
        if let Some(existing) = headers
            .iter_mut()
            .find(|(ek, _)| ek.eq_ignore_ascii_case(key))
        {
            existing.1 = v.clone();
        } else {
            headers.push((key.to_string(), v.clone()));
        }
    }
}

/// Remove headers matching any name in `removals` (case-insensitive).
pub fn apply_header_removals(headers: &mut Vec<(String, String)>, removals: &[String]) {
    if removals.is_empty() {
        return;
    }
    headers.retain(|(k, _)| {
        !removals
            .iter()
            .map(|r| r.trim())
            .filter(|r| !r.is_empty())
            .any(|r| k.eq_ignore_ascii_case(r))
    });
}

/// Resolve a `map_remote_url` (e.g. `https://staging.example.com:8443` or `http://10.0.0.2:8080/v2`)
/// against the original request's `path_and_query`.
/// Returns `(scheme, host, port, new_path_and_query)`.
pub fn resolve_map_remote(
    target_url: &str,
    orig_path_and_query: &str,
) -> Option<(String, String, u16, String)> {
    let trimmed = target_url.trim();
    if trimmed.is_empty() {
        return None;
    }
    let uri: http::Uri = trimmed.parse().ok()?;
    let scheme = uri.scheme_str()?.to_ascii_lowercase();
    if scheme != "http" && scheme != "https" {
        return None;
    }
    let host = uri.host()?.trim_matches(|c| c == '[' || c == ']').to_string();
    if host.is_empty() {
        return None;
    }
    let port = uri
        .port_u16()
        .unwrap_or_else(|| if scheme == "https" { 443 } else { 80 });

    let base_path = uri.path();
    let new_path_and_query = if let Some(target_pq) = uri.path_and_query() {
        if base_path.is_empty() || base_path == "/" && target_pq.query().is_none() {
            orig_path_and_query.to_string()
        } else {
            target_pq.as_str().to_string()
        }
    } else {
        orig_path_and_query.to_string()
    };

    Some((scheme, host, port, new_path_and_query))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_header_removals_and_map_remote_resolution() {
        let mut hdrs = vec![
            ("Accept-Encoding".into(), "gzip".into()),
            ("X-Keep".into(), "1".into()),
            ("x-drop-me".into(), "2".into()),
        ];
        apply_header_removals(&mut hdrs, &["X-Drop-Me".into(), "accept-encoding".into()]);
        assert_eq!(hdrs, vec![("X-Keep".into(), "1".into())]);

        // Host-only target preserves original path & query
        let (scheme, host, port, pq) =
            resolve_map_remote("https://staging.example.com:8443", "/v1/items?a=1").unwrap();
        assert_eq!(scheme, "https");
        assert_eq!(host, "staging.example.com");
        assert_eq!(port, 8443);
        assert_eq!(pq, "/v1/items?a=1");

        // Target with explicit path overrides path
        let (scheme, host, port, pq) =
            resolve_map_remote("http://127.0.0.1:9000/mock/v2", "/v1/items").unwrap();
        assert_eq!(scheme, "http");
        assert_eq!(host, "127.0.0.1");
        assert_eq!(port, 9000);
        assert_eq!(pq, "/mock/v2");
    }
}
