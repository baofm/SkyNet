use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, RwLock};
use std::time::Duration;

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use tokio::sync::oneshot;

use crate::config::url_matches_pattern;
use crate::store::now_timestamp_ms;

const BREAKPOINT_RULES_FILE: &str = "breakpoint_rules.json";
pub const DEFAULT_BREAKPOINT_TIMEOUT: Duration = Duration::from_secs(60);

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BreakpointRule {
    pub id: u64,
    pub name: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    pub url_pattern: String,
    #[serde(default)]
    pub method: String,
    #[serde(default = "default_phase")]
    pub phase: String, // "request" | "response" | "both"
}

#[derive(Debug, Clone, Deserialize)]
pub struct UpsertBreakpointRuleRequest {
    #[serde(default)]
    pub id: Option<u64>,
    pub name: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    pub url_pattern: String,
    #[serde(default)]
    pub method: String,
    #[serde(default = "default_phase")]
    pub phase: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct PendingBreakpoint {
    pub id: u64,
    pub phase: String, // "request" | "response"
    pub method: String,
    pub url: String,
    pub status: u16,
    pub headers: Vec<(String, String)>,
    pub body_text: String,
    pub created_at_ms: i64,
}

#[derive(Debug, Clone, Deserialize)]
pub struct BreakpointResolution {
    #[serde(default = "default_continue")]
    pub action: String, // "continue" | "abort"
    #[serde(default)]
    pub status: Option<u16>,
    #[serde(default)]
    pub headers: Option<Vec<(String, String)>>,
    #[serde(default)]
    pub body_text: Option<String>,
}

fn default_true() -> bool {
    true
}

fn default_phase() -> String {
    "request".to_string()
}

fn default_continue() -> String {
    "continue".to_string()
}

fn normalize_phase(phase: &str) -> String {
    match phase.trim().to_ascii_lowercase().as_str() {
        "response" => "response".to_string(),
        "both" => "both".to_string(),
        _ => "request".to_string(),
    }
}

struct PendingEntry {
    info: PendingBreakpoint,
    tx: oneshot::Sender<BreakpointResolution>,
}

pub struct BreakpointManager {
    storage_path: PathBuf,
    next_rule_id: AtomicU64,
    next_pending_id: AtomicU64,
    rules: RwLock<Vec<BreakpointRule>>,
    pending: Mutex<HashMap<u64, PendingEntry>>,
}

impl BreakpointManager {
    pub fn load_or_create(data_dir: &Path) -> Self {
        let storage_path = data_dir.join(BREAKPOINT_RULES_FILE);
        let rules: Vec<BreakpointRule> = if storage_path.exists() {
            match fs::read_to_string(&storage_path)
                .ok()
                .and_then(|raw| serde_json::from_str::<Vec<BreakpointRule>>(&raw).ok())
            {
                Some(loaded) => loaded,
                None => {
                    tracing::warn!(
                        "Failed to parse {}, starting with empty breakpoint rules",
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
            next_rule_id: AtomicU64::new(max_id + 1),
            next_pending_id: AtomicU64::new(1),
            rules: RwLock::new(rules),
            pending: Mutex::new(HashMap::new()),
        }
    }

    pub fn list_rules(&self) -> Vec<BreakpointRule> {
        self.rules.read().unwrap().clone()
    }

    pub fn upsert_rule(&self, req: UpsertBreakpointRuleRequest) -> Result<BreakpointRule> {
        let mut guard = self.rules.write().unwrap();
        let phase = normalize_phase(&req.phase);

        let saved = if let Some(existing_id) = req.id {
            if let Some(existing) = guard.iter_mut().find(|r| r.id == existing_id) {
                existing.name = req.name;
                existing.enabled = req.enabled;
                existing.url_pattern = req.url_pattern;
                existing.method = req.method.trim().to_ascii_uppercase();
                existing.phase = phase;
                existing.clone()
            } else {
                let id = self.next_rule_id.fetch_add(1, Ordering::Relaxed);
                let rule = BreakpointRule {
                    id,
                    name: req.name,
                    enabled: req.enabled,
                    url_pattern: req.url_pattern,
                    method: req.method.trim().to_ascii_uppercase(),
                    phase,
                };
                guard.push(rule.clone());
                rule
            }
        } else {
            let id = self.next_rule_id.fetch_add(1, Ordering::Relaxed);
            let rule = BreakpointRule {
                id,
                name: req.name,
                enabled: req.enabled,
                url_pattern: req.url_pattern,
                method: req.method.trim().to_ascii_uppercase(),
                phase,
            };
            guard.push(rule.clone());
            rule
        };

        self.persist_locked(&guard)?;
        Ok(saved)
    }

    pub fn toggle_rule(&self, id: u64) -> Result<Option<BreakpointRule>> {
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

    pub fn delete_rule(&self, id: u64) -> Result<bool> {
        let mut guard = self.rules.write().unwrap();
        let before = guard.len();
        guard.retain(|r| r.id != id);
        let removed = guard.len() != before;
        if removed {
            self.persist_locked(&guard)?;
        }
        Ok(removed)
    }

    pub fn matches_phase(&self, method: &str, url: &str, phase: &str) -> Option<BreakpointRule> {
        let guard = self.rules.read().unwrap();
        guard
            .iter()
            .find(|r| {
                if !r.enabled {
                    return false;
                }
                if !(r.phase.eq_ignore_ascii_case("both") || r.phase.eq_ignore_ascii_case(phase)) {
                    return false;
                }
                if !r.method.trim().is_empty() && !r.method.trim().eq_ignore_ascii_case(method) {
                    return false;
                }
                url_matches_pattern(url, &r.url_pattern)
            })
            .cloned()
    }

    pub fn pending_count(&self) -> usize {
        self.pending.lock().unwrap().len()
    }

    pub fn list_pending(&self) -> Vec<PendingBreakpoint> {
        let guard = self.pending.lock().unwrap();
        let mut items: Vec<PendingBreakpoint> =
            guard.values().map(|entry| entry.info.clone()).collect();
        items.sort_by_key(|p| p.id);
        items
    }

    pub fn resolve(&self, id: u64, resolution: BreakpointResolution) -> bool {
        let entry = self.pending.lock().unwrap().remove(&id);
        if let Some(entry) = entry {
            let _ = entry.tx.send(resolution);
            true
        } else {
            false
        }
    }

    /// Pause execution until resolved via `resolve(id, ...)` or until `timeout` elapses.
    /// Returns `None` on timeout (fail-safe auto-continue so target apps never hang).
    #[allow(clippy::too_many_arguments)]
    pub async fn pause(
        &self,
        phase: &str,
        method: &str,
        url: &str,
        status: u16,
        headers: Vec<(String, String)>,
        body_text: String,
        timeout: Duration,
    ) -> Option<BreakpointResolution> {
        let id = self.next_pending_id.fetch_add(1, Ordering::Relaxed);
        let (tx, rx) = oneshot::channel();

        let info = PendingBreakpoint {
            id,
            phase: phase.to_string(),
            method: method.to_string(),
            url: url.to_string(),
            status,
            headers,
            body_text,
            created_at_ms: now_timestamp_ms(),
        };

        {
            let mut guard = self.pending.lock().unwrap();
            guard.insert(id, PendingEntry { info, tx });
        }

        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(resolution)) => Some(resolution),
            Ok(Err(_)) => {
                self.pending.lock().unwrap().remove(&id);
                None
            }
            Err(_) => {
                tracing::warn!(
                    "Breakpoint #{id} ({phase} {method} {url}) timed out after {}s; auto-continuing",
                    timeout.as_secs()
                );
                self.pending.lock().unwrap().remove(&id);
                None
            }
        }
    }

    fn persist_locked(&self, rules: &[BreakpointRule]) -> Result<()> {
        if let Some(parent) = self.storage_path.parent() {
            fs::create_dir_all(parent)
                .with_context(|| format!("failed to create dir {}", parent.display()))?;
        }
        let json = serde_json::to_string_pretty(rules)
            .context("failed to serialize breakpoint rules")?;
        fs::write(&self.storage_path, json)
            .with_context(|| format!("failed to write {}", self.storage_path.display()))?;
        Ok(())
    }
}
