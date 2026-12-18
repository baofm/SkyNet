use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::RwLock;

use anyhow::{anyhow, bail, Context, Result};
use flate2::read::GzDecoder;
use flate2::write::GzEncoder;
use flate2::Compression;
use serde::{Deserialize, Serialize};

use crate::store::{now_timestamp_ms, FlowDetail};

const INDEX_FILE: &str = "index.json";
const MAX_SESSIONS: usize = 64;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SessionMeta {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub note: String,
    pub created_at_ms: i64,
    pub updated_at_ms: i64,
    pub flow_count: usize,
    pub size_bytes: u64,
    #[serde(default = "default_source")]
    pub source: String, // "capture" | "har"
}

fn default_source() -> String {
    "capture".to_string()
}

pub struct SessionManager {
    dir: PathBuf,
    index: RwLock<Vec<SessionMeta>>,
}

impl SessionManager {
    pub fn load_or_create(data_dir: &Path) -> Self {
        let dir = data_dir.join("sessions");
        let _ = fs::create_dir_all(&dir);
        let index_path = dir.join(INDEX_FILE);
        let mut sessions: Vec<SessionMeta> = if index_path.exists() {
            fs::read_to_string(&index_path)
                .ok()
                .and_then(|raw| serde_json::from_str::<Vec<SessionMeta>>(&raw).ok())
                .unwrap_or_default()
        } else {
            Vec::new()
        };
        // Drop any index entries whose backing payload file no longer exists.
        sessions.retain(|s| is_valid_session_id(&s.id) && dir.join(format!("{}.json.gz", s.id)).exists());
        sessions.sort_by(|a, b| b.updated_at_ms.cmp(&a.updated_at_ms));

        Self {
            dir,
            index: RwLock::new(sessions),
        }
    }

    pub fn list(&self) -> Vec<SessionMeta> {
        let mut items = self.index.read().unwrap().clone();
        items.sort_by(|a, b| b.updated_at_ms.cmp(&a.updated_at_ms));
        items
    }

    pub fn save_snapshot(
        &self,
        name: Option<String>,
        note: Option<String>,
        source: &str,
        flows: &[FlowDetail],
    ) -> Result<SessionMeta> {
        fs::create_dir_all(&self.dir)
            .with_context(|| format!("failed to create sessions dir {}", self.dir.display()))?;

        let now = now_timestamp_ms();
        let id = self.generate_unique_id(now);
        let clean_name = name
            .map(|s| s.trim().chars().take(64).collect::<String>())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| format!("会话 {}", format_compact_ts(now)));
        let clean_note = note
            .map(|s| s.trim().chars().take(240).collect::<String>())
            .unwrap_or_default();

        let payload_path = self.payload_path(&id);
        let tmp_path = self.dir.join(format!("{id}.tmp"));

        let serialized = serde_json::to_vec(flows).context("failed to serialize session flows")?;
        {
            let file = fs::File::create(&tmp_path)
                .with_context(|| format!("failed to create {}", tmp_path.display()))?;
            let mut gz = GzEncoder::new(file, Compression::fast());
            gz.write_all(&serialized)?;
            gz.finish()?.sync_all()?;
        }
        fs::rename(&tmp_path, &payload_path)
            .with_context(|| format!("failed to move session archive to {}", payload_path.display()))?;
        let size_bytes = fs::metadata(&payload_path).map(|m| m.len()).unwrap_or(0);

        let meta = SessionMeta {
            id,
            name: clean_name,
            note: clean_note,
            created_at_ms: now,
            updated_at_ms: now,
            flow_count: flows.len(),
            size_bytes,
            source: source.to_string(),
        };

        let mut guard = self.index.write().unwrap();
        guard.insert(0, meta.clone());
        while guard.len() > MAX_SESSIONS {
            if let Some(evicted) = guard.pop() {
                let _ = fs::remove_file(self.payload_path(&evicted.id));
            }
        }
        self.persist_index_locked(&guard)?;
        Ok(meta)
    }

    pub fn load_flows(&self, id: &str) -> Result<(SessionMeta, Vec<FlowDetail>)> {
        if !is_valid_session_id(id) {
            bail!("无效的会话 ID");
        }
        let meta = self
            .index
            .read()
            .unwrap()
            .iter()
            .find(|s| s.id == id)
            .cloned()
            .ok_or_else(|| anyhow!("会话不存在: {id}"))?;
        let path = self.payload_path(id);
        let file = fs::File::open(&path)
            .with_context(|| format!("无法打开会话文件 {}", path.display()))?;
        let mut gz = GzDecoder::new(file);
        let mut raw = Vec::new();
        gz.read_to_end(&mut raw)
            .context("会话档案解压失败")?;
        let flows: Vec<FlowDetail> =
            serde_json::from_slice(&raw).context("会话档案 JSON 解析失败")?;
        Ok((meta, flows))
    }

    pub fn update_meta(
        &self,
        id: &str,
        name: Option<String>,
        note: Option<String>,
    ) -> Result<Option<SessionMeta>> {
        if !is_valid_session_id(id) {
            return Ok(None);
        }
        let mut guard = self.index.write().unwrap();
        let Some(item) = guard.iter_mut().find(|s| s.id == id) else {
            return Ok(None);
        };
        if let Some(n) = name {
            let clean: String = n.trim().chars().take(64).collect();
            if !clean.is_empty() {
                item.name = clean;
            }
        }
        if let Some(nt) = note {
            item.note = nt.trim().chars().take(240).collect();
        }
        item.updated_at_ms = now_timestamp_ms();
        let updated = item.clone();
        self.persist_index_locked(&guard)?;
        Ok(Some(updated))
    }

    pub fn delete(&self, id: &str) -> Result<bool> {
        if !is_valid_session_id(id) {
            return Ok(false);
        }
        let mut guard = self.index.write().unwrap();
        let before = guard.len();
        guard.retain(|s| s.id != id);
        if guard.len() == before {
            return Ok(false);
        }
        let _ = fs::remove_file(self.payload_path(id));
        self.persist_index_locked(&guard)?;
        Ok(true)
    }

    fn payload_path(&self, id: &str) -> PathBuf {
        self.dir.join(format!("{id}.json.gz"))
    }

    fn generate_unique_id(&self, now_ms: i64) -> String {
        let guard = self.index.read().unwrap();
        let mut seq = 0u32;
        loop {
            let candidate = if seq == 0 {
                format!("sess_{now_ms}")
            } else {
                format!("sess_{now_ms}_{seq}")
            };
            if !guard.iter().any(|s| s.id == candidate) {
                return candidate;
            }
            seq += 1;
        }
    }

    fn persist_index_locked(&self, sessions: &[SessionMeta]) -> Result<()> {
        fs::create_dir_all(&self.dir)?;
        let index_path = self.dir.join(INDEX_FILE);
        let tmp_path = self.dir.join("index.json.tmp");
        let bytes = serde_json::to_vec_pretty(sessions)?;
        fs::write(&tmp_path, bytes)?;
        fs::rename(&tmp_path, &index_path)?;
        Ok(())
    }
}

fn is_valid_session_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 64
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '_' || c == '-')
}

fn format_compact_ts(ms: i64) -> String {
    let secs = ms / 1000;
    let dt = time::OffsetDateTime::from_unix_timestamp(secs)
        .unwrap_or(time::OffsetDateTime::UNIX_EPOCH);
    format!(
        "{:04}-{:02}-{:02} {:02}:{:02}:{:02}",
        dt.year(),
        u8::from(dt.month()),
        dt.day(),
        dt.hour(),
        dt.minute(),
        dt.second()
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::{FlowStore, NewFlow};

    #[test]
    fn test_session_save_reload_rename_and_delete() {
        let dir = tempfile::tempdir().unwrap();
        let store = FlowStore::new(100);
        store.insert(NewFlow {
            uid: Some(10234),
            method: "POST".to_string(),
            scheme: "https".to_string(),
            host: "api.example.com".to_string(),
            port: 443,
            path: "/v1/items".to_string(),
            url: "https://api.example.com/v1/items".to_string(),
            protocol: "HTTP/2.0".to_string(),
            status: 201,
            req_size: 12,
            res_size: 18,
            remote_addr: "1.2.3.4:443".to_string(),
            req_headers: vec![("content-type".to_string(), "application/json".to_string())],
            res_headers: vec![("content-type".to_string(), "application/json".to_string())],
            req_body: b"{\"name\":\"a\"}".to_vec(),
            res_body: b"{\"created\":true}".to_vec(),
            duration_ms: 45,
            timestamp_ms: 1733754800000,
            error: None,
            rewritten: false,
            matched_rule: None,
        });

        let mgr = SessionManager::load_or_create(dir.path());
        let saved = mgr
            .save_snapshot(Some("登录排查".into()), Some("复现 201".into()), "capture", &store.snapshot_all())
            .unwrap();
        assert_eq!(saved.flow_count, 1);
        assert!(saved.size_bytes > 0);

        // Reload manager from disk to verify persistence across restarts.
        let mgr2 = SessionManager::load_or_create(dir.path());
        let list = mgr2.list();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].name, "登录排查");

        let renamed = mgr2
            .update_meta(&saved.id, Some("支付排查".into()), Some("已更新".into()))
            .unwrap()
            .unwrap();
        assert_eq!(renamed.name, "支付排查");
        assert_eq!(renamed.note, "已更新");

        let (_meta, loaded) = mgr2.load_flows(&saved.id).unwrap();
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].res_body_text, "{\"created\":true}");

        assert!(mgr2.delete(&saved.id).unwrap());
        assert!(mgr2.list().is_empty());
    }
}
