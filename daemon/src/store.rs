use std::collections::{HashSet, VecDeque};
use std::io::Read;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::RwLock;

use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine;
use flate2::read::{DeflateDecoder, GzDecoder, ZlibDecoder};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use time::OffsetDateTime;

use crate::config::DAEMON_VERSION;

pub const MAX_FLOWS: usize = 2000;
pub const MAX_BODY_BYTES: usize = 1024 * 1024; // 1 MiB
pub const MAX_WS_FRAMES_PER_FLOW: usize = 500;
pub const MAX_WS_FRAME_PREVIEW_BYTES: usize = 64 * 1024; // 64 KiB

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WsFrame {
    pub id: u64,
    pub direction: String, // "send" | "recv"
    pub opcode: String,    // "text" | "binary" | "ping" | "pong" | "close" | "continuation"
    pub payload_text: String,
    pub size: usize,
    pub timestamp_ms: i64,
}

#[derive(Debug, Clone, Serialize)]
pub struct FlowSummary {
    pub id: u64,
    pub uid: Option<u32>,
    pub method: String,
    pub scheme: String,
    pub host: String,
    pub port: u16,
    pub path: String,
    pub url: String,
    pub protocol: String,
    pub status: u16,
    pub content_type: String,
    pub req_size: usize,
    pub res_size: usize,
    pub duration_ms: u64,
    pub timestamp_ms: i64,
    pub error: Option<String>,
    pub rewritten: bool,
    pub matched_rule: Option<String>,
    pub ws_frame_count: usize,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub matches: Vec<usize>,
    pub request_type: Option<String>,
    pub response_type: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FlowDetail {
    pub id: u64,
    pub uid: Option<u32>,
    pub method: String,
    pub scheme: String,
    pub host: String,
    pub port: u16,
    pub path: String,
    pub url: String,
    pub protocol: String,
    pub status: u16,
    pub content_type: String,
    pub req_size: usize,
    pub res_size: usize,
    pub duration_ms: u64,
    pub timestamp_ms: i64,
    pub remote_addr: String,
    pub req_headers: Vec<(String, String)>,
    pub res_headers: Vec<(String, String)>,
    pub req_body_base64: String,
    pub res_body_base64: String,
    pub req_body_text: String,
    pub res_body_text: String,
    pub req_is_binary: bool,
    pub res_is_binary: bool,
    pub req_text_truncated: bool,
    pub res_text_truncated: bool,
    pub error: Option<String>,
    pub rewritten: bool,
    pub matched_rule: Option<String>,
    pub ws_frames: Vec<WsFrame>,
}

impl FlowDetail {
    pub fn summary(&self) -> FlowSummary {
        FlowSummary {
            id: self.id,
            uid: self.uid,
            method: self.method.clone(),
            scheme: self.scheme.clone(),
            host: self.host.clone(),
            port: self.port,
            path: self.path.clone(),
            url: self.url.clone(),
            protocol: self.protocol.clone(),
            status: self.status,
            content_type: self.content_type.clone(),
            req_size: self.req_size,
            res_size: self.res_size,
            duration_ms: self.duration_ms,
            timestamp_ms: self.timestamp_ms,
            error: self.error.clone(),
            rewritten: self.rewritten,
            matched_rule: self.matched_rule.clone(),
            ws_frame_count: self.ws_frames.len(),
            matches: Vec::new(),
            request_type: find_header(&self.req_headers, "content-type").map(str::to_owned),
            response_type: find_header(&self.res_headers, "content-type").map(str::to_owned),
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct FlowFilter {
    pub since_id: u64,
    pub limit: usize,
    pub q: Option<String>,
    pub method: Option<String>,
    pub status_group: Option<String>,
    pub uid: Option<u32>,
    pub body_q: Option<String>,
    pub req_body_q: Option<String>,
    pub res_body_q: Option<String>,
    pub header_q: Option<String>,
    pub req_header_q: Option<String>,
    pub res_header_q: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ContentField {
    Body, RequestBody, ResponseBody, Header, RequestHeader, ResponseHeader,
}

#[derive(Deserialize)]
pub struct ContentTerm {
    field: ContentField,
    pattern: String,
    #[serde(default)]
    regex: bool,
}

impl ContentTerm {
    fn compile(self) -> Result<(ContentField, regex::Regex), String> {
        use ContentField::*;
        let body = matches!(self.field, Body | RequestBody | ResponseBody);
        let pattern = if self.regex { self.pattern } else { regex::escape(&self.pattern) };
        let re = regex::RegexBuilder::new(&pattern)
            .case_insensitive(true)
            .multi_line(!body)
            .dot_matches_new_line(body)
            .size_limit(1024 * 1024)
            .dfa_size_limit(512 * 1024)
            .build()
            .map_err(|_| "正文或标头正则无效或过于复杂，不支持环视和反向引用".to_string())?;
        Ok((self.field, re))
    }
}

impl ContentField {
    fn matches(&self, re: &regex::Regex, f: &FlowDetail) -> bool {
        use ContentField::*;
        let headers = |items: &[(String, String)]| {
            items.iter().any(|(name, value)| re.is_match(&format!("{name}: {value}")))
        };
        match self {
            Body | RequestBody | ResponseBody => {
                let req = !matches!(self, ResponseBody);
                let res = !matches!(self, RequestBody);
                (req && re.is_match(&f.req_body_text))
                    || (res && f.status > 0 && re.is_match(&f.res_body_text))
                    || f.ws_frames.iter().any(|frame| {
                        ((req && frame.direction == "send") || (res && frame.direction == "recv"))
                            && re.is_match(&frame.payload_text)
                    })
            }
            Header => headers(&f.req_headers) || headers(&f.res_headers),
            RequestHeader => headers(&f.req_headers),
            ResponseHeader => headers(&f.res_headers),
        }
    }
}

pub struct NewFlow {
    pub uid: Option<u32>,
    pub method: String,
    pub scheme: String,
    pub host: String,
    pub port: u16,
    pub path: String,
    pub url: String,
    pub protocol: String,
    pub status: u16,
    pub remote_addr: String,
    pub req_headers: Vec<(String, String)>,
    pub res_headers: Vec<(String, String)>,
    pub req_body: Vec<u8>,
    pub res_body: Vec<u8>,
    pub req_size: usize,
    pub res_size: usize,
    pub duration_ms: u64,
    pub timestamp_ms: i64,
    pub error: Option<String>,
    pub rewritten: bool,
    pub matched_rule: Option<String>,
}

#[derive(Deserialize, PartialEq, Eq, Hash, Clone, Copy)]
pub struct FlowRef {
    id: u64,
    timestamp_ms: i64,
}

impl From<&FlowDetail> for FlowRef {
    fn from(f: &FlowDetail) -> Self {
        Self { id: f.id, timestamp_ms: f.timestamp_ms }
    }
}

// Check the complete selection under the same lock as the operation. A stale
// dialog must never expand to all rows or affect a reused id after a restart.
fn selection(
    rows: &VecDeque<FlowDetail>,
    refs: Vec<FlowRef>,
) -> Result<HashSet<FlowRef>, &'static str> {
    let selected: HashSet<_> = refs.into_iter().collect();
    if selected.is_empty()
        || rows.iter().filter(|f| selected.contains(&FlowRef::from(*f))).count() != selected.len()
    {
        return Err("记录已变化，请刷新列表后重试");
    }
    Ok(selected)
}

pub struct FlowStore {
    next_id: AtomicU64,
    max_flows: usize,
    flows: RwLock<VecDeque<FlowDetail>>,
}

impl FlowStore {
    pub fn new(max_flows: usize) -> Self {
        Self {
            next_id: AtomicU64::new(1),
            max_flows: max_flows.max(1),
            flows: RwLock::new(VecDeque::with_capacity(max_flows.min(2048))),
        }
    }

    pub fn insert(&self, input: NewFlow) -> u64 {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);

        let content_type = find_header(&input.res_headers, "content-type")
            .unwrap_or_default()
            .split(';')
            .next()
            .unwrap_or("")
            .trim()
            .to_string();

        let req_ct = find_header(&input.req_headers, "content-type").unwrap_or_default();
        let req_ce = find_header(&input.req_headers, "content-encoding");
        let res_ce = find_header(&input.res_headers, "content-encoding");

        let req_capped = cap_slice(&input.req_body, MAX_BODY_BYTES);
        let res_capped = cap_slice(&input.res_body, MAX_BODY_BYTES);

        let req = decode_body(&input.req_body, req_ce, req_ct, MAX_BODY_BYTES);
        let res = decode_body(&input.res_body, res_ce, &content_type, MAX_BODY_BYTES);

        let detail = FlowDetail {
            id,
            uid: input.uid,
            method: input.method,
            scheme: input.scheme,
            host: input.host,
            port: input.port,
            path: input.path,
            url: input.url,
            protocol: input.protocol,
            status: input.status,
            content_type,
            req_size: input.req_size,
            res_size: input.res_size,
            duration_ms: input.duration_ms,
            timestamp_ms: input.timestamp_ms,
            remote_addr: input.remote_addr,
            req_headers: input.req_headers,
            res_headers: input.res_headers,
            req_body_base64: BASE64_STANDARD.encode(req_capped),
            res_body_base64: BASE64_STANDARD.encode(res_capped),
            req_body_text: req.text,
            res_body_text: res.text,
            req_is_binary: req.binary,
            res_is_binary: res.binary,
            req_text_truncated: req.truncated,
            res_text_truncated: res.truncated,
            error: input.error,
            rewritten: input.rewritten,
            matched_rule: input.matched_rule,
            ws_frames: Vec::new(),
        };

        let mut guard = self.flows.write().unwrap();
        if guard.len() >= self.max_flows {
            guard.pop_front();
        }
        guard.push_back(detail);
        id
    }

    pub fn append_ws_frame(&self, flow_id: u64, mut frame: WsFrame) {
        let mut guard = self.flows.write().unwrap();
        if let Some(flow) = guard.iter_mut().rev().find(|f| f.id == flow_id) {
            if flow.ws_frames.len() >= MAX_WS_FRAMES_PER_FLOW {
                return;
            }
            if frame.id == 0 {
                frame.id = flow.ws_frames.len() as u64 + 1;
            }
            flow.ws_frames.push(frame);
        }
    }

    pub fn len(&self) -> usize {
        self.flows.read().unwrap().len()
    }

    pub fn clear(&self) -> usize {
        let mut guard = self.flows.write().unwrap();
        let count = guard.len();
        guard.clear();
        count
    }

    pub fn remove_selected(&self, refs: Vec<FlowRef>) -> Result<usize, &'static str> {
        let mut guard = self.flows.write().unwrap();
        let selected = selection(&guard, refs)?;
        guard.retain(|f| !selected.contains(&FlowRef::from(f)));
        Ok(selected.len())
    }

    pub fn get(&self, id: u64) -> Option<FlowDetail> {
        let guard = self.flows.read().unwrap();
        guard.iter().find(|f| f.id == id).cloned()
    }

    pub fn snapshot_all(&self) -> Vec<FlowDetail> {
        self.flows.read().unwrap().iter().cloned().collect()
    }

    /// Load a batch of saved flows into the active store (optionally replacing existing flows).
    /// Each loaded flow receives a fresh monotonic id to prevent collisions.
    pub fn load_details(&self, details: Vec<FlowDetail>, replace: bool) -> usize {
        let mut guard = self.flows.write().unwrap();
        if replace {
            guard.clear();
        }
        let mut loaded = 0usize;
        for mut item in details {
            item.id = self.next_id.fetch_add(1, Ordering::Relaxed);
            if guard.len() >= self.max_flows {
                guard.pop_front();
            }
            guard.push_back(item);
            loaded += 1;
        }
        loaded
    }

    /// Parse a HAR 1.2 JSON document and import entries into the active store.
    pub fn import_har(&self, har_json: &str, replace: bool) -> Result<usize, String> {
        let root: Value =
            serde_json::from_str(har_json).map_err(|e| format!("HAR JSON 解析失败: {e}"))?;
        let entries = root
            .get("log")
            .and_then(|l| l.get("entries"))
            .and_then(Value::as_array)
            .ok_or_else(|| "HAR 缺少 log.entries 数组".to_string())?;

        if replace {
            self.clear();
        }

        let mut imported = 0usize;
        for entry in entries.iter().take(self.max_flows) {
            let Some(req) = entry.get("request") else {
                continue;
            };
            let res = entry.get("response");
            let method = req
                .get("method")
                .and_then(Value::as_str)
                .unwrap_or("GET")
                .to_ascii_uppercase();
            let raw_url = req.get("url").and_then(Value::as_str).unwrap_or("").trim();
            if raw_url.is_empty() {
                continue;
            }
            let (scheme, host, port, path) = parse_har_url(raw_url);
            let protocol = res
                .and_then(|r| r.get("httpVersion"))
                .or_else(|| req.get("httpVersion"))
                .and_then(Value::as_str)
                .filter(|v| !v.is_empty())
                .unwrap_or("HTTP/1.1")
                .to_string();
            let status = res
                .and_then(|r| r.get("status"))
                .and_then(Value::as_u64)
                .unwrap_or(0) as u16;
            let req_headers = parse_har_headers(req.get("headers"));
            let res_headers = parse_har_headers(res.and_then(|r| r.get("headers")));

            let req_body = req
                .get("postData")
                .and_then(|pd| pd.get("text"))
                .and_then(Value::as_str)
                .map(|s| s.as_bytes().to_vec())
                .unwrap_or_default();

            let (res_body, res_mime) = res
                .and_then(|r| r.get("content"))
                .map(|c| {
                    let mime = c
                        .get("mimeType")
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .to_string();
                    let text = c.get("text").and_then(Value::as_str).unwrap_or("");
                    let is_b64 = c
                        .get("encoding")
                        .and_then(Value::as_str)
                        .map(|e| e.eq_ignore_ascii_case("base64"))
                        .unwrap_or(false);
                    let bytes = if is_b64 {
                        BASE64_STANDARD
                            .decode(text.trim())
                            .unwrap_or_else(|_| text.as_bytes().to_vec())
                    } else {
                        text.as_bytes().to_vec()
                    };
                    (bytes, mime)
                })
                .unwrap_or_else(|| (Vec::new(), String::new()));

            let mut final_res_headers = res_headers;
            if !res_mime.is_empty() && find_header(&final_res_headers, "content-type").is_none() {
                final_res_headers.push(("content-type".to_string(), res_mime));
            }
            // Imported HAR bodies are already decoded text/bytes; drop stale Content-Encoding so decode_body doesn't double-gunzip.
            final_res_headers.retain(|(k, _)| !k.eq_ignore_ascii_case("content-encoding"));

            let duration_ms = entry
                .get("time")
                .and_then(Value::as_f64)
                .map(|t| t.max(0.0).round() as u64)
                .unwrap_or(0);
            let timestamp_ms = entry
                .get("startedDateTime")
                .and_then(Value::as_str)
                .and_then(parse_rfc3339_ms)
                .unwrap_or_else(now_timestamp_ms);
            let remote_addr = entry
                .get("serverIPAddress")
                .and_then(Value::as_str)
                .filter(|s| !s.is_empty())
                .map(|ip| format!("{ip}:{port}"))
                .unwrap_or_else(|| format!("{host}:{port}"));

            let req_size = req_body.len();
            let res_size = res_body.len();
            let error = entry
                .get("comment")
                .and_then(Value::as_str)
                .filter(|c| c.starts_with("Error: "))
                .map(|c| c.trim_start_matches("Error: ").to_string());

            self.insert(NewFlow {
                uid: None,
                method,
                scheme,
                host,
                port,
                path,
                url: raw_url.to_string(),
                protocol,
                status,
                req_size,
                res_size,
                remote_addr,
                req_headers,
                res_headers: final_res_headers,
                req_body,
                res_body,
                duration_ms,
                timestamp_ms,
                error,
                rewritten: false,
                matched_rule: None,
            });
            imported += 1;
        }
        Ok(imported)
    }

    /// Update the captured response body and metrics for a streaming/SSE flow in place.
    pub fn update_response_body(&self, id: u64, res_body: &[u8], res_size: usize, duration_ms: u64) {
        let mut guard = self.flows.write().unwrap();
        if let Some(flow) = guard.iter_mut().rev().find(|f| f.id == id) {
            let res_ce = find_header(&flow.res_headers, "content-encoding").map(str::to_string);
            let res_capped = cap_slice(res_body, MAX_BODY_BYTES);
            let decoded = decode_body(res_body, res_ce.as_deref(), &flow.content_type, MAX_BODY_BYTES);
            flow.res_size = res_size;
            flow.duration_ms = duration_ms;
            flow.res_body_base64 = BASE64_STANDARD.encode(res_capped);
            flow.res_body_text = decoded.text;
            flow.res_is_binary = decoded.binary;
            flow.res_text_truncated = decoded.truncated;
        }
    }

    // Return every retained summary from one snapshot. Android evaluates the full
    // expression, so even a row with no matching content terms may be selected.
    pub fn view(&self, terms: Vec<ContentTerm>) -> Result<Vec<FlowSummary>, String> {
        if terms.len() > 32 || terms.iter().any(|t| t.pattern.is_empty() || t.pattern.len() > 4096) {
            return Err("最多 32 个内容条件，每项须为 1 至 4096 字节".into());
        }
        let terms = terms.into_iter().map(ContentTerm::compile).collect::<Result<Vec<_>, _>>()?;
        let guard = self.flows.read().unwrap();
        Ok(guard.iter().rev().map(|f| {
            let mut row = f.summary();
            for (index, (field, re)) in terms.iter().enumerate() {
                if field.matches(re, f) {
                    row.matches.push(index);
                }
            }
            row
        }).collect())
    }

    pub fn query(&self, filter: &FlowFilter) -> (Vec<FlowSummary>, usize) {
        let limit = if filter.limit == 0 {
            200
        } else {
            filter.limit.min(1000)
        };
        let q_lower = normalize_needle(filter.q.as_deref());
        let body_q = normalize_needle(filter.body_q.as_deref());
        let req_body_q = normalize_needle(filter.req_body_q.as_deref());
        let res_body_q = normalize_needle(filter.res_body_q.as_deref());
        let header_q = normalize_needle(filter.header_q.as_deref());
        let req_header_q = normalize_needle(filter.req_header_q.as_deref());
        let res_header_q = normalize_needle(filter.res_header_q.as_deref());
        let method_upper = filter
            .method
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_ascii_uppercase);
        let status_group = filter
            .status_group
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_ascii_lowercase);

        let guard = self.flows.read().unwrap();

        let matches = |f: &&FlowDetail| -> bool {
            if f.id <= filter.since_id {
                return false;
            }
            if let Some(uid) = filter.uid {
                if f.uid != Some(uid) {
                    return false;
                }
            }
            if let Some(ref m) = method_upper {
                if !f.method.eq_ignore_ascii_case(m) {
                    return false;
                }
            }
            if let Some(ref sg) = status_group {
                let ok = match sg.as_str() {
                    "2xx" => (200..300).contains(&f.status),
                    "3xx" => (300..400).contains(&f.status),
                    "4xx" => (400..500).contains(&f.status),
                    "5xx" => (500..600).contains(&f.status),
                    "err" => f.error.is_some() || f.status == 0,
                    _ => true,
                };
                if !ok {
                    return false;
                }
            }
            if let Some(ref q) = q_lower {
                if !contains_ignore_case(&f.url, q)
                    && !contains_ignore_case(&f.host, q)
                    && !contains_ignore_case(&f.path, q)
                {
                    return false;
                }
            }
            if let Some(ref bq) = req_body_q {
                if !contains_ignore_case(&f.req_body_text, bq) {
                    return false;
                }
            }
            if let Some(ref bq) = res_body_q {
                if !contains_ignore_case(&f.res_body_text, bq) {
                    return false;
                }
            }
            if let Some(ref bq) = body_q {
                let in_req = contains_ignore_case(&f.req_body_text, bq);
                let in_res = !in_req && contains_ignore_case(&f.res_body_text, bq);
                let in_ws = !in_req
                    && !in_res
                    && f.ws_frames
                        .iter()
                        .any(|fr| contains_ignore_case(&fr.payload_text, bq));
                if !in_req && !in_res && !in_ws {
                    return false;
                }
            }
            if let Some(ref hq) = req_header_q {
                if !headers_contain(&f.req_headers, hq) {
                    return false;
                }
            }
            if let Some(ref hq) = res_header_q {
                if !headers_contain(&f.res_headers, hq) {
                    return false;
                }
            }
            if let Some(ref hq) = header_q {
                if !headers_contain(&f.req_headers, hq) && !headers_contain(&f.res_headers, hq) {
                    return false;
                }
            }
            true
        };

        let mut matched: Vec<FlowSummary> = if filter.since_id == 0 {
            guard
                .iter()
                .rev()
                .filter(matches)
                .map(FlowDetail::summary)
                .collect()
        } else {
            guard
                .iter()
                .filter(matches)
                .map(FlowDetail::summary)
                .collect()
        };

        let total = matched.len();
        matched.truncate(limit);
        (matched, total)
    }

    pub fn export_selected(&self, refs: Vec<FlowRef>, redact: bool) -> Result<Value, &'static str> {
        let guard = self.flows.read().unwrap();
        let selected = selection(&guard, refs)?;
        let entries = guard.iter()
            .filter(|f| selected.contains(&FlowRef::from(*f)))
            .map(|f| flow_to_har_entry(f, redact))
            .collect();
        Ok(Self::har_document(entries))
    }

    #[cfg(test)]
    pub fn export_har(&self) -> Value {
        self.export_har_with_options(false)
    }

    /// Export all stored flows as HAR 1.2, optionally redacting sensitive headers & query params.
    pub fn export_har_with_options(&self, redact: bool) -> Value {
        let guard = self.flows.read().unwrap();
        let entries: Vec<Value> = guard
            .iter()
            .map(|f| flow_to_har_entry(f, redact))
            .collect();

        Self::har_document(entries)
    }

    fn har_document(entries: Vec<Value>) -> Value {
        json!({
            "log": {
                "version": "1.2",
                "creator": {
                    "name": "SkyNet",
                    "version": DAEMON_VERSION
                },
                "entries": entries
            }
        })
    }
}

fn is_sensitive_header(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    matches!(
        lower.as_str(),
        "authorization"
            | "proxy-authorization"
            | "cookie"
            | "set-cookie"
            | "x-api-key"
            | "x-auth-token"
            | "x-access-token"
            | "x-csrf-token"
            | "x-xsrf-token"
            | "x-session-token"
    ) || lower.contains("token")
        || lower.contains("secret")
        || lower.contains("api-key")
}

fn is_sensitive_query_key(name: &str) -> bool {
    let lower = name.trim().to_ascii_lowercase();
    matches!(
        lower.as_str(),
        "token"
            | "access_token"
            | "refresh_token"
            | "id_token"
            | "api_key"
            | "apikey"
            | "key"
            | "secret"
            | "password"
            | "passwd"
            | "pwd"
            | "auth"
            | "session"
            | "sessionid"
            | "sig"
            | "signature"
    ) || lower.contains("token")
        || lower.contains("secret")
        || lower.contains("password")
}

fn redact_url_query(url: &str) -> String {
    let Some((base, qs)) = url.split_once('?') else {
        return url.to_string();
    };
    let redacted_qs = qs
        .split('&')
        .map(|pair| match pair.split_once('=') {
            Some((k, _)) if is_sensitive_query_key(k) => format!("{k}=[REDACTED]"),
            _ => pair.to_string(),
        })
        .collect::<Vec<_>>()
        .join("&");
    format!("{base}?{redacted_qs}")
}

fn flow_to_har_entry(f: &FlowDetail, redact: bool) -> Value {
    let started = format_timestamp_ms(f.timestamp_ms);
    let req_headers_har: Vec<Value> = f
        .req_headers
        .iter()
        .map(|(k, v)| {
            let val = if redact && is_sensitive_header(k) {
                "[REDACTED]"
            } else {
                v.as_str()
            };
            json!({ "name": k, "value": val })
        })
        .collect();
    let res_headers_har: Vec<Value> = f
        .res_headers
        .iter()
        .map(|(k, v)| {
            let val = if redact && is_sensitive_header(k) {
                "[REDACTED]"
            } else {
                v.as_str()
            };
            json!({ "name": k, "value": val })
        })
        .collect();

    let query_string = parse_query_params(&f.path, redact);
    let export_url = if redact {
        redact_url_query(&f.url)
    } else {
        f.url.clone()
    };
    let req_mime = find_header(&f.req_headers, "content-type")
        .unwrap_or("application/octet-stream")
        .to_string();

    let mut request_obj = json!({
        "method": f.method,
        "url": export_url,
        "httpVersion": f.protocol,
        "cookies": [],
        "headers": req_headers_har,
        "queryString": query_string,
        "headersSize": -1,
        "bodySize": f.req_size as i64
    });

    if f.req_size > 0 {
        let post_text = if f.req_is_binary {
            f.req_body_base64.clone()
        } else {
            f.req_body_text.clone()
        };
        request_obj["postData"] = json!({
            "mimeType": req_mime,
            "text": post_text
        });
    }

    let mut content_obj = json!({
        "size": f.res_size,
        "mimeType": if f.content_type.is_empty() { "application/octet-stream" } else { &f.content_type }
    });
    if f.res_is_binary {
        content_obj["text"] = json!(f.res_body_base64);
        content_obj["encoding"] = json!("base64");
    } else {
        content_obj["text"] = json!(f.res_body_text);
    }

    let redirect_url = find_header(&f.res_headers, "location").unwrap_or("");

    let response_obj = json!({
        "status": f.status,
        "statusText": status_reason(f.status),
        "httpVersion": f.protocol,
        "cookies": [],
        "headers": res_headers_har,
        "content": content_obj,
        "redirectURL": redirect_url,
        "headersSize": -1,
        "bodySize": f.res_size as i64
    });

    json!({
        "startedDateTime": started,
        "time": f.duration_ms,
        "request": request_obj,
        "response": response_obj,
        "cache": {},
        "timings": {
            "send": 0,
            "wait": f.duration_ms,
            "receive": 0
        },
        "serverIPAddress": f.remote_addr.split(':').next().unwrap_or("")
    })
}

fn parse_query_params(path: &str, redact: bool) -> Vec<Value> {
    let Some((_, qs)) = path.split_once('?') else {
        return Vec::new();
    };
    qs.split('&')
        .filter(|p| !p.is_empty())
        .map(|pair| match pair.split_once('=') {
            Some((k, v)) => {
                let val = if redact && is_sensitive_query_key(k) {
                    "[REDACTED]"
                } else {
                    v
                };
                json!({ "name": k, "value": val })
            }
            None => json!({ "name": pair, "value": "" }),
        })
        .collect()
}

fn parse_har_headers(val: Option<&Value>) -> Vec<(String, String)> {
    val.and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(|item| {
                    let name = item.get("name")?.as_str()?.trim();
                    if name.is_empty() || name.starts_with(':') {
                        return None;
                    }
                    let value = item.get("value").and_then(Value::as_str).unwrap_or("");
                    Some((name.to_string(), value.to_string()))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn parse_har_url(raw: &str) -> (String, String, u16, String) {
    let (scheme, rest) = match raw.split_once("://") {
        Some((s, r)) => (s.to_ascii_lowercase(), r),
        None => ("https".to_string(), raw),
    };
    let default_port = if scheme == "http" || scheme == "ws" { 80 } else { 443 };
    let (authority, path) = match rest.find('/') {
        Some(idx) => (&rest[..idx], rest[idx..].to_string()),
        None => match rest.find('?') {
            Some(idx) => (&rest[..idx], format!("/{}", &rest[idx..])),
            None => (rest, "/".to_string()),
        },
    };
    let authority_no_auth = authority.rsplit_once('@').map(|(_, h)| h).unwrap_or(authority);
    let (host, port) = if let Some(v6) = authority_no_auth.strip_prefix('[') {
        if let Some(end) = v6.find(']') {
            let h = v6[..end].to_string();
            let p = v6[end + 1..]
                .strip_prefix(':')
                .and_then(|s| s.parse::<u16>().ok())
                .unwrap_or(default_port);
            (h, p)
        } else {
            (authority_no_auth.to_string(), default_port)
        }
    } else if let Some((h, p)) = authority_no_auth.rsplit_once(':') {
        match p.parse::<u16>() {
            Ok(port) => (h.to_string(), port),
            Err(_) => (authority_no_auth.to_string(), default_port),
        }
    } else {
        (authority_no_auth.to_string(), default_port)
    };
    (scheme, host, port, path)
}

fn parse_rfc3339_ms(s: &str) -> Option<i64> {
    time::OffsetDateTime::parse(s, &time::format_description::well_known::Rfc3339)
        .ok()
        .map(|dt| (dt.unix_timestamp_nanos() / 1_000_000) as i64)
}

fn format_timestamp_ms(ms: i64) -> String {
    let nanos = (ms as i128) * 1_000_000;
    OffsetDateTime::from_unix_timestamp_nanos(nanos)
        .ok()
        .and_then(|dt| dt.format(&time::format_description::well_known::Rfc3339).ok())
        .unwrap_or_else(|| "1970-01-01T00:00:00Z".to_string())
}

fn status_reason(status: u16) -> &'static str {
    http::StatusCode::from_u16(status)
        .ok()
        .and_then(|s| s.canonical_reason())
        .unwrap_or("")
}

pub fn find_header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k.eq_ignore_ascii_case(name))
        .map(|(_, v)| v.as_str())
}

fn cap_slice(data: &[u8], max_len: usize) -> &[u8] {
    if data.len() > max_len {
        &data[..max_len]
    } else {
        data
    }
}

/// Decompress gzip/deflate/br body (capped at MAX_BODY_BYTES) and determine whether it is text or binary.
pub fn decode_body_for_display(
    raw: &[u8],
    content_encoding: Option<&str>,
    content_type: &str,
) -> (String, bool) {
    let body = decode_body(raw, content_encoding, content_type, raw.len());
    (body.text, body.binary)
}

struct DisplayBody {
    text: String,
    binary: bool,
    truncated: bool,
}

fn decode_body(
    raw: &[u8],
    content_encoding: Option<&str>,
    content_type: &str,
    raw_limit: usize,
) -> DisplayBody {
    // Read one extra decoded byte so an exact fit is distinguishable from a cut.
    let probe_limit = MAX_BODY_BYTES + 1;
    let decoded_owned: Option<Vec<u8>> = content_encoding.and_then(|ce| {
        let enc = ce.trim().to_ascii_lowercase();
        if enc.contains("gzip") {
            decompress_limited(GzDecoder::new(raw), probe_limit)
        } else if enc.contains("br") {
            decompress_limited(brotli::Decompressor::new(raw, 4096), probe_limit)
        } else if enc.contains("deflate") {
            decompress_limited(ZlibDecoder::new(raw), probe_limit)
                .or_else(|| decompress_limited(DeflateDecoder::new(raw), probe_limit))
        } else if enc.contains("zstd") {
            ruzstd::StreamingDecoder::new(raw)
                .ok()
                .and_then(|dec| decompress_limited(dec, probe_limit))
        } else {
            None
        }
    });

    let (source, limit) = match decoded_owned.as_deref() {
        Some(decoded) => (decoded, MAX_BODY_BYTES),
        None => (raw, raw_limit),
    };
    let truncated = source.len() > limit;
    let bytes = cap_slice(source, limit);
    let binary = DisplayBody {
        text: String::new(),
        binary: true,
        truncated: false,
    };
    if !bytes.is_empty() && (is_binary_content_type(content_type) || bytes.contains(&0)) {
        return binary;
    }
    let text = match std::str::from_utf8(bytes) {
        Ok(text) => text,
        Err(e) if truncated && e.error_len().is_none() => {
            std::str::from_utf8(&bytes[..e.valid_up_to()]).unwrap()
        }
        Err(_) => return binary,
    };
    // Some servers send UTF-8 JSON as generic binary. Keep other octet streams in Hex.
    let mime = content_type.split(';').next().unwrap_or("").trim();
    if !text.is_empty() && mime.eq_ignore_ascii_case("application/octet-stream") {
        let mut chars = text
            .trim_start_matches('\u{feff}')
            .chars()
            .filter(|c| !c.is_whitespace());
        let json = matches!(
            (chars.next(), chars.next()),
            (Some('{'), Some('"' | '}'))
                | (
                    Some('['),
                    Some(']' | '{' | '[' | '"' | '-' | '0'..='9' | 't' | 'f' | 'n')
                )
        );
        if !json {
            return binary;
        }
    }
    DisplayBody {
        text: text.to_owned(),
        binary: false,
        truncated,
    }
}

fn decompress_limited<R: Read>(reader: R, max_bytes: usize) -> Option<Vec<u8>> {
    let mut out = Vec::new();
    let mut limited = reader.take(max_bytes as u64);
    limited.read_to_end(&mut out).ok()?;
    Some(out)
}

fn is_binary_content_type(ct: &str) -> bool {
    let lower = ct.to_ascii_lowercase();
    lower.starts_with("image/")
        || lower.starts_with("audio/")
        || lower.starts_with("video/")
        || lower.starts_with("font/")
        || lower.contains("application/pdf")
        || lower.contains("application/zip")
        || lower.contains("application/gzip")
        || lower.contains("application/protobuf")
        || lower.contains("application/grpc")
}

pub fn now_timestamp_ms() -> i64 {
    let now = OffsetDateTime::now_utc();
    (now.unix_timestamp_nanos() / 1_000_000) as i64
}

fn normalize_needle(raw: Option<&str>) -> Option<String> {
    raw.map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_lowercase())
}

/// Zero-allocation ASCII case-insensitive substring check with Unicode fallback.
fn contains_ignore_case(haystack: &str, needle_lower: &str) -> bool {
    if needle_lower.is_empty() {
        return true;
    }
    if haystack.len() < needle_lower.len() {
        return false;
    }
    if needle_lower.is_ascii() {
        let h = haystack.as_bytes();
        let n = needle_lower.as_bytes();
        let first_lo = n[0];
        let first_hi = first_lo.to_ascii_uppercase();
        let last_start = h.len() - n.len();
        let mut i = 0;
        while i <= last_start {
            let b = h[i];
            if (b == first_lo || b == first_hi) && h[i..i + n.len()].eq_ignore_ascii_case(n) {
                return true;
            }
            i += 1;
        }
        return false;
    }
    // Non-ASCII needle (e.g. CJK): fast direct check first, then lowercase fallback if mixed case
    if haystack.contains(needle_lower) {
        return true;
    }
    if needle_lower.chars().any(|c| c.is_ascii_alphabetic()) {
        haystack.to_lowercase().contains(needle_lower)
    } else {
        false
    }
}

fn headers_contain(headers: &[(String, String)], needle_lower: &str) -> bool {
    for (k, v) in headers {
        if contains_ignore_case(k, needle_lower) || contains_ignore_case(v, needle_lower) {
            return true;
        }
        // Also support searching "key: value" patterns like "authorization: bearer"
        if needle_lower.contains(':') {
            let combined = format!("{k}: {v}");
            if contains_ignore_case(&combined, needle_lower) {
                return true;
            }
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use std::io::Write;

    #[test]
    fn large_json_preview_keeps_complete_utf8_for_plain_and_compressed_bodies() {
        let prefix = format!("[\"{}", "a".repeat(MAX_BODY_BYTES - 3));
        let json = format!("{prefix}猫\"]");
        // Stored gzip blocks make the wire representation larger than the raw capture limit.
        let mut gz = GzEncoder::new(Vec::new(), Compression::none());
        gz.write_all(json.as_bytes()).unwrap();
        let compressed = gz.finish().unwrap();
        assert!(compressed.len() > MAX_BODY_BYTES);
        for body in [
            decode_body(
                json.as_bytes(),
                None,
                "application/octet-stream",
                MAX_BODY_BYTES,
            ),
            decode_body(
                &compressed,
                Some("gzip"),
                "application/json",
                MAX_BODY_BYTES,
            ),
        ] {
            assert_eq!(body.text, prefix);
            assert!(!body.binary);
            assert!(body.truncated);
        }
        let exact = decode_body(prefix.as_bytes(), None, "application/json", prefix.len());
        assert!(!exact.truncated);
        assert!(decode_body(b"[\x22\xff\x22]", None, "application/json", 4).binary);
        assert!(
            decode_body(
                b"PK\x03\x04",
                None,
                "application/octet-stream",
                MAX_BODY_BYTES
            )
            .binary
        );
    }

    #[test]
    fn test_flow_store_ring_filter_and_har() {
        let store = FlowStore::new(3);

        let mut gz = GzEncoder::new(Vec::new(), Compression::default());
        gz.write_all(b"{\"hello\":\"world\"}").unwrap();
        let gz_bytes = gz.finish().unwrap();

        let id1 = store.insert(NewFlow {
            uid: Some(10234),
            method: "POST".into(),
            scheme: "https".into(),
            host: "api.example.com".into(),
            port: 443,
            path: "/v1/items?foo=bar".into(),
            url: "https://api.example.com/v1/items?foo=bar".into(),
            protocol: "HTTP/1.1".into(),
            status: 200,
            remote_addr: "93.184.216.34:443".into(),
            req_headers: vec![("content-type".into(), "application/json".into())],
            res_headers: vec![
                ("content-type".into(), "application/json; charset=utf-8".into()),
                ("content-encoding".into(), "gzip".into()),
            ],
            req_body: b"{\"name\":\"test\"}".to_vec(),
            res_body: gz_bytes,
            req_size: 15,
            res_size: 38,
            duration_ms: 42,
            timestamp_ms: 1733754800000,
            error: None,
            rewritten: false,
            matched_rule: None,
        });

        let detail = store.get(id1).unwrap();
        assert_eq!(detail.res_body_text, "{\"hello\":\"world\"}");
        assert!(!detail.res_is_binary);
        assert_eq!(detail.content_type, "application/json");

        // Insert 3 more to trigger ring buffer eviction (max 3)
        for i in 0..3 {
            store.insert(NewFlow {
                uid: Some(10000 + i),
                method: "GET".into(),
                scheme: "http".into(),
                host: "test.local".into(),
                port: 80,
                path: format!("/p/{i}"),
                url: format!("http://test.local/p/{i}"),
                protocol: "HTTP/1.1".into(),
                status: if i == 2 { 500 } else { 200 },
                remote_addr: "127.0.0.1:80".into(),
                req_headers: vec![],
                res_headers: vec![],
                req_body: vec![],
                res_body: b"ok".to_vec(),
                req_size: 0,
                res_size: 2,
                duration_ms: 5,
                timestamp_ms: 1733754801000 + i as i64,
                error: None,
                rewritten: false,
                matched_rule: None,
            });
        }

        assert_eq!(store.len(), 3);
        assert!(store.get(id1).is_none());

        let (list_5xx, total) = store.query(&FlowFilter {
            status_group: Some("5xx".into()),
            ..Default::default()
        });
        assert_eq!(total, 1);
        assert_eq!(list_5xx[0].status, 500);

        let har = store.export_har();
        assert_eq!(har["log"]["version"], "1.2");
        assert_eq!(har["log"]["creator"]["name"], "SkyNet");
        assert_eq!(har["log"]["entries"].as_array().unwrap().len(), 3);

        assert_eq!(store.clear(), 3);
        assert_eq!(store.len(), 0);
    }

    #[test]
    fn test_body_and_header_search() {
        let store = FlowStore::new(10);

        store.insert(NewFlow {
            uid: Some(10001),
            method: "POST".into(),
            scheme: "https".into(),
            host: "api.shop.com".into(),
            port: 443,
            path: "/v1/order".into(),
            url: "https://api.shop.com/v1/order".into(),
            protocol: "HTTP/1.1".into(),
            status: 200,
            remote_addr: "1.1.1.1:443".into(),
            req_headers: vec![
                ("Authorization".into(), "Bearer SecretToken123".into()),
                ("Content-Type".into(), "application/json".into()),
            ],
            res_headers: vec![("X-Trace-Id".into(), "trace-abc-999".into())],
            req_body: r#"{"sku":"IPHONE16","remark":"加急发货"}"#.as_bytes().to_vec(),
            res_body: r#"{"code":0,"orderId":"ORD_8888","msg":"创建订单成功"}"#
                .as_bytes()
                .to_vec(),
            req_size: 40,
            res_size: 55,
            duration_ms: 88,
            timestamp_ms: 1733754800000,
            error: None,
            rewritten: false,
            matched_rule: None,
        });

        let ws_id = store.insert(NewFlow {
            uid: Some(10002),
            method: "GET".into(),
            scheme: "wss".into(),
            host: "ws.chat.com".into(),
            port: 443,
            path: "/socket".into(),
            url: "wss://ws.chat.com/socket".into(),
            protocol: "WSS".into(),
            status: 101,
            remote_addr: "2.2.2.2:443".into(),
            req_headers: vec![],
            res_headers: vec![],
            req_body: vec![],
            res_body: vec![],
            req_size: 0,
            res_size: 0,
            duration_ms: 10,
            timestamp_ms: 1733754801000,
            error: None,
            rewritten: false,
            matched_rule: None,
        });
        store.append_ws_frame(
            ws_id,
            WsFrame {
                id: 0,
                direction: "recv".into(),
                opcode: "text".into(),
                payload_text: r#"{"event":"ping_pong"}"#.into(),
                size: 21,
                timestamp_ms: 1733754801100,
            },
        );

        let terms = serde_json::from_str(r#"[
            {"field":"body","pattern":"iphone"},
            {"field":"body","pattern":"PING_PONG"},
            {"field":"response_header","pattern":"trace-abc"},
            {"field":"request_body","pattern":"ping_pong"},
            {"field":"response_body","pattern":"ping_pong"}
        ]"#).unwrap();
        let rows = store.view(terms).unwrap();
        assert_eq!(rows[0].matches, vec![1, 4]);
        assert_eq!(rows[1].matches, vec![0, 2]);
        assert_eq!(store.view(vec![]).unwrap().len(), 2);

        let regex_terms = serde_json::from_str(r#"[
            {"field":"body","pattern":"ipho.*16","regex":true},
            {"field":"body","pattern":"ipho.*16"},
            {"field":"response_header","pattern":"^x-trace-id: trace-[a-z]+","regex":true}
        ]"#).unwrap();
        let results = store.view(regex_terms).unwrap();
        assert_eq!(results[1].matches, vec![0, 2]);
        assert_eq!(results[1].request_type.as_deref(), Some("application/json"));
        let invalid = serde_json::from_str(r#"[{"field":"header","pattern":"[","regex":true}]"#).unwrap();
        assert!(store.view(invalid).is_err());

        let full = FlowStore::new(MAX_FLOWS);
        let mut sample = store.get(ws_id).unwrap();
        for id in 1..=MAX_FLOWS as u64 {
            sample.id = id;
            full.flows.write().unwrap().push_back(sample.clone());
        }
        let rows = full.view(vec![]).unwrap();
        assert_eq!(rows.len(), MAX_FLOWS);
        assert_eq!(rows.last().unwrap().id, 1);
        assert_eq!(rows.first().unwrap().id, MAX_FLOWS as u64);

        let selected = FlowRef::from(&store.get(ws_id).unwrap());
        let stale = FlowRef { timestamp_ms: 0, ..selected };
        assert!(store.remove_selected(vec![]).is_err());
        assert!(store.remove_selected(vec![selected, stale]).is_err());
        assert!(store.export_selected(vec![stale], true).is_err());
        let subset = store.export_selected(vec![selected], true).unwrap();
        assert_eq!(subset["log"]["entries"].as_array().unwrap().len(), 1);
        assert_eq!(subset["log"]["entries"][0]["request"]["url"], "wss://ws.chat.com/socket");
        assert_eq!(store.len(), 2);

        // Request body search (ASCII case-insensitive + CJK)
        let (res, total) = store.query(&FlowFilter {
            req_body_q: Some("iphone16".into()),
            ..Default::default()
        });
        assert_eq!(total, 1);
        assert_eq!(res[0].host, "api.shop.com");

        let (_, total_cjk) = store.query(&FlowFilter {
            req_body_q: Some("加急发货".into()),
            ..Default::default()
        });
        assert_eq!(total_cjk, 1);

        // Response body search
        let (_, total_res) = store.query(&FlowFilter {
            res_body_q: Some("ord_8888".into()),
            ..Default::default()
        });
        assert_eq!(total_res, 1);

        // Unified body search matches req, res, and WS frames
        let (ws_matches, total_ws) = store.query(&FlowFilter {
            body_q: Some("PING_PONG".into()),
            ..Default::default()
        });
        assert_eq!(total_ws, 1);
        assert_eq!(ws_matches[0].id, ws_id);

        // Header search
        let (_, total_hdr) = store.query(&FlowFilter {
            req_header_q: Some("authorization: bearer".into()),
            ..Default::default()
        });
        assert_eq!(total_hdr, 1);

        let (_, total_res_hdr) = store.query(&FlowFilter {
            res_header_q: Some("trace-abc".into()),
            ..Default::default()
        });
        assert_eq!(total_res_hdr, 1);
        assert_eq!(store.remove_selected(vec![selected, selected]), Ok(1));
        assert_eq!(store.len(), 1);
        assert!(store.get(ws_id).is_none());
    }

    #[test]
    fn test_zstd_body_decompression() {
        // Valid RFC 8878 zstd frame with Single_Segment_Flag=1, FCS=13, Raw_Block(13 bytes, last=1)
        let payload = br#"{"zstd":true}"#;
        let mut frame = vec![0x28, 0xB5, 0x2F, 0xFD, 0x20, payload.len() as u8];
        let block_hdr: u32 = ((payload.len() as u32) << 3) | 1;
        frame.extend_from_slice(&block_hdr.to_le_bytes()[..3]);
        frame.extend_from_slice(payload);

        let (text, is_binary) = decode_body_for_display(&frame, Some("zstd"), "application/json");
        assert!(!is_binary);
        assert_eq!(text, r#"{"zstd":true}"#);
    }

    #[test]
    fn test_export_har_redacts_sensitive_fields() {
        let store = FlowStore::new(10);
        store.insert(NewFlow {
            uid: Some(10001),
            method: "GET".into(),
            scheme: "https".into(),
            host: "api.example.com".into(),
            port: 443,
            path: "/v1/me?token=secret123&page=1".into(),
            url: "https://api.example.com/v1/me?token=secret123&page=1".into(),
            protocol: "HTTP/1.1".into(),
            status: 200,
            remote_addr: "1.2.3.4:443".into(),
            req_headers: vec![
                ("Authorization".into(), "Bearer supersecret".into()),
                ("Cookie".into(), "sid=abc".into()),
                ("User-Agent".into(), "SkyNetTest".into()),
            ],
            res_headers: vec![("Set-Cookie".into(), "sid=xyz; HttpOnly".into())],
            req_body: vec![],
            res_body: b"{}".to_vec(),
            req_size: 0,
            res_size: 2,
            duration_ms: 5,
            timestamp_ms: 1733754800000,
            error: None,
            rewritten: false,
            matched_rule: None,
        });

        let har = store.export_har_with_options(true);
        let entry = &har["log"]["entries"][0];
        assert_eq!(
            entry["request"]["url"],
            "https://api.example.com/v1/me?token=[REDACTED]&page=1"
        );
        let req_hdrs = entry["request"]["headers"].as_array().unwrap();
        assert_eq!(req_hdrs[0]["value"], "[REDACTED]");
        assert_eq!(req_hdrs[1]["value"], "[REDACTED]");
        assert_eq!(req_hdrs[2]["value"], "SkyNetTest");
        assert_eq!(entry["response"]["headers"][0]["value"], "[REDACTED]");
    }

    #[test]
    fn test_import_har_roundtrip_and_base64() {
        let store = FlowStore::new(20);
        store.insert(NewFlow {
            uid: Some(10234),
            method: "POST".into(),
            scheme: "https".into(),
            host: "api.example.com".into(),
            port: 8443,
            path: "/v1/orders?page=2".into(),
            url: "https://api.example.com:8443/v1/orders?page=2".into(),
            protocol: "HTTP/2.0".into(),
            status: 201,
            remote_addr: "10.0.0.1:8443".into(),
            req_headers: vec![("content-type".into(), "application/json".into())],
            res_headers: vec![("content-type".into(), "application/json".into())],
            req_body: b"{\"item\":1}".to_vec(),
            res_body: b"{\"order_id\":99}".to_vec(),
            req_size: 10,
            res_size: 15,
            duration_ms: 42,
            timestamp_ms: 1733754800123,
            error: None,
            rewritten: false,
            matched_rule: None,
        });

        let har = store.export_har_with_options(false);
        let target = FlowStore::new(20);
        let imported = target.import_har(&har.to_string(), true).unwrap();
        assert_eq!(imported, 1);
        let (rows, total) = target.query(&FlowFilter::default());
        assert_eq!(total, 1);
        assert_eq!(rows[0].method, "POST");
        assert_eq!(rows[0].host, "api.example.com");
        assert_eq!(rows[0].port, 8443);
        assert_eq!(rows[0].status, 201);
        let detail = target.get(rows[0].id).unwrap();
        assert_eq!(detail.req_body_text, "{\"item\":1}");
        assert_eq!(detail.res_body_text, "{\"order_id\":99}");
    }
}
