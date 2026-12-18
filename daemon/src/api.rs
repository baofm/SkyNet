use std::net::SocketAddr;
use std::sync::Arc;

use anyhow::{Context, Result};
use axum::extract::{DefaultBodyLimit, Path, Query, State};
use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post};
use axum::{Json, Router};
use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine;
use bytes::Bytes;
use http::{Method, Uri};
use serde::{Deserialize, Serialize};
use serde_json::json;
use tokio::net::TcpListener;

use crate::breakpoint::{
    BreakpointResolution, BreakpointRule, PendingBreakpoint, UpsertBreakpointRuleRequest,
};
use crate::config::{
    default_custom_ports, CaptureConfig, CaptureMode, HostMapping, PortMode, UpstreamProxyConfig,
    DAEMON_VERSION,
};
use crate::proxy::send_upstream_request;
use crate::rules::{RewriteRule, UpsertRewriteRuleRequest};
use crate::state::AppState;
use crate::store::{decode_body_for_display, find_header, FlowFilter, FlowSummary, MAX_BODY_BYTES};

pub fn build_router(state: Arc<AppState>) -> Router {
    Router::new()
        .route("/api/health", get(health))
        .route("/api/capture/start", post(capture_start))
        .route("/api/capture/stop", post(capture_stop))
        .route("/api/network", get(get_network_config).put(update_network_config))
        .route("/api/bypass/auto", get(list_auto_bypass).delete(clear_auto_bypass))
        .route("/api/flows", get(list_flows).delete(clear_flows))
        .route("/api/flows/view", post(flow_view))
        .route("/api/flows/remove", post(remove_selected))
        .route("/api/flows/export/har", get(export_har).post(export_selected))
        .route("/api/flows/import/har", post(import_har).layer(DefaultBodyLimit::max(32 * 1024 * 1024)))
        .route("/api/flows/{id}", get(get_flow_detail))
        .route("/api/sessions", get(list_sessions))
        .route("/api/sessions/save", post(save_session))
        .route("/api/sessions/{id}", axum::routing::put(update_session).delete(delete_session))
        .route("/api/sessions/{id}/load", post(load_session))
        .route("/api/ca/info", get(ca_info))
        .route("/api/ca/regenerate", post(ca_regenerate))
        .route("/api/replay", post(replay_request))
        .route(
            "/api/rules/rewrite",
            get(list_rewrite_rules).post(upsert_rewrite_rule),
        )
        .route("/api/rules/rewrite/{id}/toggle", post(toggle_rewrite_rule))
        .route("/api/rules/rewrite/{id}", delete(delete_rewrite_rule))
        .route(
            "/api/breakpoints/rules",
            get(list_breakpoint_rules).post(upsert_breakpoint_rule),
        )
        .route(
            "/api/breakpoints/rules/{id}/toggle",
            post(toggle_breakpoint_rule),
        )
        .route(
            "/api/breakpoints/rules/{id}",
            delete(delete_breakpoint_rule),
        )
        .route("/api/breakpoints/pending", get(list_pending_breakpoints))
        .route(
            "/api/breakpoints/pending/{id}/resolve",
            post(resolve_breakpoint),
        )
        .with_state(state)
}

pub async fn run_api_server(state: Arc<AppState>) -> Result<()> {
    let addr = SocketAddr::from(([127, 0, 0, 1], state.api_port));
    let listener = TcpListener::bind(addr)
        .await
        .with_context(|| format!("failed to bind API server on {addr}"))?;

    tracing::info!("Control API listening on http://{addr}");
    axum::serve(listener, build_router(state))
        .await
        .context("Control API server exited with error")
}

#[derive(Serialize)]
struct HealthResponse {
    status: &'static str,
    version: &'static str,
    capturing: bool,
    proxy_port: u16,
    api_port: u16,
    flow_count: usize,
    mode: CaptureMode,
    target_uids: Vec<u32>,
    port_mode: PortMode,
    custom_ports: Vec<u16>,
    pending_breakpoints: usize,
    upstream_proxy_enabled: bool,
    host_mappings_count: usize,
    ignore_upstream_tls_errors: bool,
    auto_bypass_count: usize,
}

async fn health(State(state): State<Arc<AppState>>) -> Json<HealthResponse> {
    let cfg = state.capture.read().unwrap().clone();
    Json(HealthResponse {
        status: "ok",
        version: DAEMON_VERSION,
        capturing: cfg.capturing,
        proxy_port: state.proxy_port,
        api_port: state.api_port,
        flow_count: state.store.len(),
        mode: cfg.mode,
        target_uids: cfg.target_uids,
        port_mode: cfg.port_mode,
        custom_ports: cfg.custom_ports,
        pending_breakpoints: state.breakpoints.pending_count(),
        upstream_proxy_enabled: cfg
            .upstream_proxy
            .as_ref()
            .map(UpstreamProxyConfig::is_active)
            .unwrap_or(false),
        host_mappings_count: cfg.host_mappings.len(),
        ignore_upstream_tls_errors: cfg.ignore_upstream_tls_errors,
        auto_bypass_count: state.auto_bypass_hosts.len(),
    })
}

#[derive(Debug, Clone, Serialize, Deserialize)]
struct NetworkConfigPayload {
    #[serde(default)]
    upstream_proxy: Option<UpstreamProxyConfig>,
    #[serde(default)]
    host_mappings: Vec<HostMapping>,
    #[serde(default)]
    ignore_upstream_tls_errors: bool,
}

async fn get_network_config(State(state): State<Arc<AppState>>) -> Json<NetworkConfigPayload> {
    let cfg = state.capture.read().unwrap();
    Json(NetworkConfigPayload {
        upstream_proxy: cfg.upstream_proxy.clone(),
        host_mappings: cfg.host_mappings.clone(),
        ignore_upstream_tls_errors: cfg.ignore_upstream_tls_errors,
    })
}

async fn update_network_config(
    State(state): State<Arc<AppState>>,
    Json(req): Json<NetworkConfigPayload>,
) -> Json<NetworkConfigPayload> {
    let normalized_proxy = req.upstream_proxy.map(UpstreamProxyConfig::normalized);
    let cleaned_mappings: Vec<HostMapping> = req
        .host_mappings
        .into_iter()
        .filter_map(|m| {
            let host = m.host.trim().to_string();
            let target = m.target.trim().to_string();
            if host.is_empty() || target.is_empty() {
                None
            } else {
                Some(HostMapping {
                    host,
                    target,
                    port: m.port.filter(|&p| p > 0),
                })
            }
        })
        .collect();
    {
        let mut guard = state.capture.write().unwrap();
        guard.upstream_proxy = normalized_proxy.clone();
        guard.host_mappings = cleaned_mappings.clone();
        guard.ignore_upstream_tls_errors = req.ignore_upstream_tls_errors;
    }
    Json(NetworkConfigPayload {
        upstream_proxy: normalized_proxy,
        host_mappings: cleaned_mappings,
        ignore_upstream_tls_errors: req.ignore_upstream_tls_errors,
    })
}

#[derive(Serialize)]
struct AutoBypassResponse {
    hosts: Vec<String>,
}

async fn list_auto_bypass(State(state): State<Arc<AppState>>) -> Json<AutoBypassResponse> {
    let mut hosts: Vec<String> = state.auto_bypass_hosts.iter().map(|s| s.clone()).collect();
    hosts.sort();
    Json(AutoBypassResponse { hosts })
}

async fn clear_auto_bypass(State(state): State<Arc<AppState>>) -> Json<serde_json::Value> {
    let cleared = state.auto_bypass_hosts.len();
    state.auto_bypass_hosts.clear();
    Json(json!({ "ok": true, "cleared": cleared }))
}

#[derive(Debug, Deserialize)]
struct ImportHarQuery {
    #[serde(default)]
    replace: bool,
    #[serde(default)]
    save_as: Option<String>,
}

async fn import_har(
    State(state): State<Arc<AppState>>,
    Query(q): Query<ImportHarQuery>,
    body: String,
) -> Response {
    let replace = q.replace;
    let st = Arc::clone(&state);
    let res = tokio::task::spawn_blocking(move || st.store.import_har(&body, replace)).await;
    match res {
        Ok(Ok(imported)) => {
            let saved_session = if let Some(name) = q.save_as.filter(|s| !s.trim().is_empty()) {
                let snapshot = state.store.snapshot_all();
                state
                    .sessions
                    .save_snapshot(Some(name), Some("HAR 导入".to_string()), "har", &snapshot)
                    .ok()
            } else {
                None
            };
            Json(json!({
                "ok": true,
                "imported": imported,
                "total": state.store.len(),
                "session": saved_session,
            }))
            .into_response()
        }
        Ok(Err(msg)) => (StatusCode::BAD_REQUEST, Json(json!({ "error": msg }))).into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("HAR 导入失败: {err}") })),
        )
            .into_response(),
    }
}

#[derive(Debug, Deserialize, Default)]
struct SaveSessionRequest {
    #[serde(default)]
    name: Option<String>,
    #[serde(default)]
    note: Option<String>,
}

#[derive(Debug, Deserialize, Default)]
struct LoadSessionRequest {
    #[serde(default = "default_true")]
    replace: bool,
}

async fn list_sessions(State(state): State<Arc<AppState>>) -> Json<serde_json::Value> {
    Json(json!({ "sessions": state.sessions.list() }))
}

async fn save_session(
    State(state): State<Arc<AppState>>,
    Json(req): Json<SaveSessionRequest>,
) -> Response {
    let snapshot = state.store.snapshot_all();
    if snapshot.is_empty() {
        return (
            StatusCode::BAD_REQUEST,
            Json(json!({ "error": "当前没有可保存的抓包记录" })),
        )
            .into_response();
    }
    match state
        .sessions
        .save_snapshot(req.name, req.note, "capture", &snapshot)
    {
        Ok(meta) => Json(meta).into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("保存会话失败: {err:#}") })),
        )
            .into_response(),
    }
}

async fn update_session(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    Json(req): Json<SaveSessionRequest>,
) -> Response {
    match state.sessions.update_meta(&id, req.name, req.note) {
        Ok(Some(meta)) => Json(meta).into_response(),
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": format!("会话不存在: {id}") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("更新会话失败: {err:#}") })),
        )
            .into_response(),
    }
}

async fn load_session(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
    Json(req): Json<LoadSessionRequest>,
) -> Response {
    let st = Arc::clone(&state);
    let replace = req.replace;
    let res = tokio::task::spawn_blocking(move || {
        let (meta, flows) = st.sessions.load_flows(&id)?;
        let loaded = st.store.load_details(flows, replace);
        Ok::<_, anyhow::Error>((meta, loaded))
    })
    .await;
    match res {
        Ok(Ok((meta, loaded))) => Json(json!({
            "ok": true,
            "loaded": loaded,
            "total": state.store.len(),
            "session": meta,
        }))
        .into_response(),
        Ok(Err(err)) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": format!("{err:#}") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("加载会话失败: {err}") })),
        )
            .into_response(),
    }
}

async fn delete_session(
    State(state): State<Arc<AppState>>,
    Path(id): Path<String>,
) -> Response {
    match state.sessions.delete(&id) {
        Ok(true) => Json(json!({ "ok": true })).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": format!("会话不存在: {id}") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("删除会话失败: {err:#}") })),
        )
            .into_response(),
    }
}

#[derive(Debug, Deserialize)]
struct CaptureStartRequest {
    #[serde(default)]
    mode: CaptureMode,
    #[serde(default)]
    target_uids: Vec<u32>,
    #[serde(default)]
    bypass_hosts: Vec<String>,
    #[serde(default = "default_true")]
    block_quic: bool,
    #[serde(default)]
    port_mode: PortMode,
    #[serde(default = "default_custom_ports")]
    custom_ports: Vec<u16>,
    #[serde(default)]
    upstream_proxy: Option<UpstreamProxyConfig>,
    #[serde(default)]
    host_mappings: Option<Vec<HostMapping>>,
    #[serde(default)]
    ignore_upstream_tls_errors: Option<bool>,
}

fn default_true() -> bool {
    true
}

#[derive(Serialize)]
struct CaptureStartResponse {
    ok: bool,
    capturing: bool,
    iptables_applied: bool,
    message: String,
}

async fn capture_start(
    State(state): State<Arc<AppState>>,
    Json(req): Json<CaptureStartRequest>,
) -> Json<CaptureStartResponse> {
    let prev = state.capture.read().unwrap().clone();
    let new_cfg = CaptureConfig {
        capturing: true,
        mode: req.mode,
        target_uids: req.target_uids,
        bypass_hosts: req.bypass_hosts,
        block_quic: req.block_quic,
        port_mode: req.port_mode,
        custom_ports: req.custom_ports,
        upstream_proxy: match req.upstream_proxy {
            Some(p) => Some(p.normalized()),
            None => prev.upstream_proxy,
        },
        host_mappings: match req.host_mappings {
            Some(list) => list
                .into_iter()
                .filter_map(|m| {
                    let host = m.host.trim().to_string();
                    let target = m.target.trim().to_string();
                    if host.is_empty() || target.is_empty() {
                        None
                    } else {
                        Some(HostMapping {
                            host,
                            target,
                            port: m.port.filter(|&p| p > 0),
                        })
                    }
                })
                .collect(),
            None => prev.host_mappings,
        },
        ignore_upstream_tls_errors: req
            .ignore_upstream_tls_errors
            .unwrap_or(prev.ignore_upstream_tls_errors),
    };

    let (iptables_applied, ok, message) = match state.iptables.apply(&new_cfg) {
        Ok(applied) => (applied, true, "Capture started".to_string()),
        Err(err) => {
            tracing::error!("Failed to apply iptables rules: {err:#}");
            (
                false,
                false,
                format!("Capture enabled, but iptables setup failed: {err}"),
            )
        }
    };

    {
        let mut guard = state.capture.write().unwrap();
        *guard = new_cfg;
    }

    Json(CaptureStartResponse {
        ok,
        capturing: true,
        iptables_applied,
        message,
    })
}

#[derive(Serialize)]
struct CaptureStopResponse {
    ok: bool,
    capturing: bool,
    iptables_cleaned: bool,
    message: String,
}

async fn capture_stop(State(state): State<Arc<AppState>>) -> Json<CaptureStopResponse> {
    {
        let mut guard = state.capture.write().unwrap();
        guard.capturing = false;
    }

    let (iptables_cleaned, ok, message) = match state.iptables.cleanup() {
        Ok(cleaned) => (cleaned, true, "Capture stopped".to_string()),
        Err(err) => {
            tracing::error!("Failed to clean iptables rules: {err:#}");
            (false, false, format!("Capture stopped, iptables cleanup error: {err}"))
        }
    };

    Json(CaptureStopResponse {
        ok,
        capturing: false,
        iptables_cleaned,
        message,
    })
}

#[derive(Debug, Deserialize, Default)]
struct FlowsQuery {
    since_id: Option<String>,
    limit: Option<String>,
    q: Option<String>,
    method: Option<String>,
    status_group: Option<String>,
    uid: Option<String>,
    body_q: Option<String>,
    req_body_q: Option<String>,
    res_body_q: Option<String>,
    header_q: Option<String>,
    req_header_q: Option<String>,
    res_header_q: Option<String>,
}

#[derive(Serialize)]
struct FlowsListResponse {
    flows: Vec<FlowSummary>,
    total: usize,
}

async fn list_flows(
    State(state): State<Arc<AppState>>,
    Query(q): Query<FlowsQuery>,
) -> Json<FlowsListResponse> {
    let filter = FlowFilter {
        since_id: q
            .since_id
            .as_deref()
            .and_then(|s| s.trim().parse::<u64>().ok())
            .unwrap_or(0),
        limit: q
            .limit
            .as_deref()
            .and_then(|s| s.trim().parse::<usize>().ok())
            .unwrap_or(200),
        q: q.q,
        method: q.method,
        status_group: q.status_group,
        uid: q
            .uid
            .as_deref()
            .and_then(|s| s.trim().parse::<u32>().ok()),
        body_q: q.body_q,
        req_body_q: q.req_body_q,
        res_body_q: q.res_body_q,
        header_q: q.header_q,
        req_header_q: q.req_header_q,
        res_header_q: q.res_header_q,
    };

    let (flows, total) = state.store.query(&filter);
    Json(FlowsListResponse { flows, total })
}

async fn flow_view(
    State(state): State<Arc<AppState>>,
    Json(terms): Json<Vec<crate::store::ContentTerm>>,
) -> Response {
    match tokio::task::spawn_blocking(move || state.store.view(terms)).await {
        Ok(Ok(flows)) => Json(FlowsListResponse { total: flows.len(), flows }).into_response(),
        Ok(Err(message)) => (StatusCode::BAD_REQUEST, message).into_response(),
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    }
}

async fn get_flow_detail(
    State(state): State<Arc<AppState>>,
    Path(id): Path<u64>,
) -> Response {
    match state.store.get(id) {
        Some(detail) => Json(detail).into_response(),
        None => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": format!("Flow {id} not found") })),
        )
            .into_response(),
    }
}

async fn clear_flows(State(state): State<Arc<AppState>>) -> Json<serde_json::Value> {
    let cleared = state.store.clear();
    Json(json!({ "ok": true, "cleared": cleared }))
}

#[derive(Debug, Deserialize, Default)]
struct ExportHarQuery {
    #[serde(default)]
    redact: bool,
}

async fn remove_selected(
    State(state): State<Arc<AppState>>,
    Json(refs): Json<Vec<crate::store::FlowRef>>,
) -> Response {
    match state.store.remove_selected(refs) {
        Ok(count) => Json(json!({ "ok": true, "cleared": count })).into_response(),
        Err(message) => (StatusCode::CONFLICT, message).into_response(),
    }
}

async fn export_selected(
    State(state): State<Arc<AppState>>,
    Query(q): Query<ExportHarQuery>,
    Json(refs): Json<Vec<crate::store::FlowRef>>,
) -> Response {
    match tokio::task::spawn_blocking(move || state.store.export_selected(refs, q.redact)).await {
        Ok(Ok(doc)) => Json(doc).into_response(),
        Ok(Err(message)) => (StatusCode::CONFLICT, message).into_response(),
        Err(_) => StatusCode::INTERNAL_SERVER_ERROR.into_response(),
    }
}

async fn export_har(
    State(state): State<Arc<AppState>>,
    Query(q): Query<ExportHarQuery>,
) -> Json<serde_json::Value> {
    Json(state.store.export_har_with_options(q.redact))
}

async fn ca_info(State(state): State<Arc<AppState>>) -> Json<crate::ca::CaInfo> {
    Json(state.ca.info())
}

async fn ca_regenerate(State(state): State<Arc<AppState>>) -> Response {
    match state.ca.regenerate() {
        Ok(info) => Json(info).into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("Failed to regenerate CA: {err:#}") })),
        )
            .into_response(),
    }
}

#[derive(Debug, Deserialize)]
struct ReplayRequest {
    method: String,
    url: String,
    #[serde(default)]
    headers: Vec<(String, String)>,
    #[serde(default)]
    body_base64: String,
}

#[derive(Serialize)]
struct ReplayResponse {
    ok: bool,
    status: u16,
    duration_ms: u64,
    res_headers: Vec<(String, String)>,
    res_body_text: String,
    res_body_base64: String,
    error: Option<String>,
}

async fn replay_request(
    State(state): State<Arc<AppState>>,
    Json(req): Json<ReplayRequest>,
) -> Json<ReplayResponse> {
    let method = match req.method.trim().to_ascii_uppercase().parse::<Method>() {
        Ok(m) => m,
        Err(err) => {
            return Json(ReplayResponse {
                ok: false,
                status: 0,
                duration_ms: 0,
                res_headers: vec![],
                res_body_text: String::new(),
                res_body_base64: String::new(),
                error: Some(format!("Invalid HTTP method: {err}")),
            });
        }
    };

    let uri = match req.url.trim().parse::<Uri>() {
        Ok(u) => u,
        Err(err) => {
            return Json(ReplayResponse {
                ok: false,
                status: 0,
                duration_ms: 0,
                res_headers: vec![],
                res_body_text: String::new(),
                res_body_base64: String::new(),
                error: Some(format!("Invalid URL: {err}")),
            });
        }
    };

    let scheme = uri.scheme_str().unwrap_or("http");
    let Some(host) = uri.host() else {
        return Json(ReplayResponse {
            ok: false,
            status: 0,
            duration_ms: 0,
            res_headers: vec![],
            res_body_text: String::new(),
            res_body_base64: String::new(),
            error: Some("URL is missing host".to_string()),
        });
    };
    let port = uri
        .port_u16()
        .unwrap_or_else(|| if scheme.eq_ignore_ascii_case("https") { 443 } else { 80 });
    let path_and_query = uri
        .path_and_query()
        .map(|pq| pq.as_str())
        .unwrap_or("/");

    let body_bytes = if req.body_base64.trim().is_empty() {
        Bytes::new()
    } else {
        match BASE64_STANDARD.decode(req.body_base64.trim()) {
            Ok(b) => Bytes::from(b),
            Err(err) => {
                return Json(ReplayResponse {
                    ok: false,
                    status: 0,
                    duration_ms: 0,
                    res_headers: vec![],
                    res_body_text: String::new(),
                    res_body_base64: String::new(),
                    error: Some(format!("Invalid body_base64: {err}")),
                });
            }
        }
    };

    let dial_opts = state.dial_options();
    let tls_cfg = dial_opts.tls_config(&state.upstream_tls, &state.upstream_tls_insecure);
    match send_upstream_request(
        tls_cfg,
        &dial_opts,
        scheme,
        host,
        port,
        None,
        method,
        path_and_query,
        &req.headers,
        body_bytes,
    )
    .await
    {
        Ok(up) => {
            let capped = if up.body.len() > MAX_BODY_BYTES {
                &up.body[..MAX_BODY_BYTES]
            } else {
                &up.body[..]
            };
            let ct = find_header(&up.headers, "content-type").unwrap_or_default();
            let ce = find_header(&up.headers, "content-encoding");
            let (res_body_text, _) = decode_body_for_display(capped, ce, ct);
            let res_body_base64 = BASE64_STANDARD.encode(capped);

            Json(ReplayResponse {
                ok: true,
                status: up.status.as_u16(),
                duration_ms: up.duration_ms,
                res_headers: up.headers,
                res_body_text,
                res_body_base64,
                error: None,
            })
        }
        Err(err) => Json(ReplayResponse {
            ok: false,
            status: 0,
            duration_ms: 0,
            res_headers: vec![],
            res_body_text: String::new(),
            res_body_base64: String::new(),
            error: Some(format!("{err:#}")),
        }),
    }
}

#[derive(Serialize)]
struct RewriteRulesListResponse {
    rules: Vec<RewriteRule>,
}

async fn list_rewrite_rules(State(state): State<Arc<AppState>>) -> Json<RewriteRulesListResponse> {
    Json(RewriteRulesListResponse {
        rules: state.rules.list(),
    })
}

async fn upsert_rewrite_rule(
    State(state): State<Arc<AppState>>,
    Json(req): Json<UpsertRewriteRuleRequest>,
) -> Response {
    match state.rules.upsert(req) {
        Ok(rule) => Json(rule).into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("Failed to save rewrite rule: {err:#}") })),
        )
            .into_response(),
    }
}

async fn toggle_rewrite_rule(
    State(state): State<Arc<AppState>>,
    Path(id): Path<u64>,
) -> Response {
    match state.rules.toggle(id) {
        Ok(Some(rule)) => Json(rule).into_response(),
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": format!("Rewrite rule {id} not found") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("Failed to toggle rewrite rule: {err:#}") })),
        )
            .into_response(),
    }
}

async fn delete_rewrite_rule(
    State(state): State<Arc<AppState>>,
    Path(id): Path<u64>,
) -> Response {
    match state.rules.delete(id) {
        Ok(true) => Json(json!({ "ok": true })).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": format!("Rewrite rule {id} not found") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("Failed to delete rewrite rule: {err:#}") })),
        )
            .into_response(),
    }
}

#[derive(Serialize)]
struct BreakpointRulesListResponse {
    rules: Vec<BreakpointRule>,
}

async fn list_breakpoint_rules(
    State(state): State<Arc<AppState>>,
) -> Json<BreakpointRulesListResponse> {
    Json(BreakpointRulesListResponse {
        rules: state.breakpoints.list_rules(),
    })
}

async fn upsert_breakpoint_rule(
    State(state): State<Arc<AppState>>,
    Json(req): Json<UpsertBreakpointRuleRequest>,
) -> Response {
    match state.breakpoints.upsert_rule(req) {
        Ok(rule) => Json(rule).into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("Failed to save breakpoint rule: {err:#}") })),
        )
            .into_response(),
    }
}

async fn toggle_breakpoint_rule(
    State(state): State<Arc<AppState>>,
    Path(id): Path<u64>,
) -> Response {
    match state.breakpoints.toggle_rule(id) {
        Ok(Some(rule)) => Json(rule).into_response(),
        Ok(None) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "error": format!("Breakpoint rule {id} not found") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "error": format!("Failed to toggle breakpoint rule: {err:#}") })),
        )
            .into_response(),
    }
}

async fn delete_breakpoint_rule(
    State(state): State<Arc<AppState>>,
    Path(id): Path<u64>,
) -> Response {
    match state.breakpoints.delete_rule(id) {
        Ok(true) => Json(json!({ "ok": true })).into_response(),
        Ok(false) => (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": format!("Breakpoint rule {id} not found") })),
        )
            .into_response(),
        Err(err) => (
            StatusCode::INTERNAL_SERVER_ERROR,
            Json(json!({ "ok": false, "error": format!("Failed to delete breakpoint rule: {err:#}") })),
        )
            .into_response(),
    }
}

#[derive(Serialize)]
struct PendingBreakpointsResponse {
    pending: Vec<PendingBreakpoint>,
}

async fn list_pending_breakpoints(
    State(state): State<Arc<AppState>>,
) -> Json<PendingBreakpointsResponse> {
    Json(PendingBreakpointsResponse {
        pending: state.breakpoints.list_pending(),
    })
}

async fn resolve_breakpoint(
    State(state): State<Arc<AppState>>,
    Path(id): Path<u64>,
    Json(res): Json<BreakpointResolution>,
) -> Response {
    if state.breakpoints.resolve(id, res) {
        Json(json!({ "ok": true })).into_response()
    } else {
        (
            StatusCode::NOT_FOUND,
            Json(json!({ "ok": false, "error": format!("Pending breakpoint {id} not found") })),
        )
            .into_response()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::body::Body;
    use http::Request;
    use http_body_util::BodyExt;
    use tower::ServiceExt;

    use crate::ca::CaManager;
    use crate::iptables::IptablesManager;
    use crate::store::NewFlow;

    fn test_state() -> (tempfile::TempDir, Arc<AppState>) {
        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 18080, 18081);
        let state = AppState::new(18080, 18081, dir.path(), ca, ipt);
        (dir, state)
    }

    async fn json_body(resp: Response) -> serde_json::Value {
        let bytes = resp.into_body().collect().await.unwrap().to_bytes();
        serde_json::from_slice(&bytes).unwrap()
    }

    #[tokio::test]
    async fn test_api_endpoints_contract() {
        let (_dir, state) = test_state();
        let app = build_router(Arc::clone(&state));

        // 1. GET /api/health
        let resp = app
            .clone()
            .oneshot(Request::get("/api/health").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let v = json_body(resp).await;
        assert_eq!(v["status"], "ok");
        assert_eq!(v["capturing"], false);
        assert_eq!(v["proxy_port"], 18080);
        assert_eq!(v["api_port"], 18081);

        // 2. POST /api/capture/start
        let resp = app
            .clone()
            .oneshot(
                Request::post("/api/capture/start")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        r#"{"mode":"whitelist","target_uids":[10234],"bypass_hosts":["*.icbc.com.cn"],"block_quic":true}"#,
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let v = json_body(resp).await;
        assert_eq!(v["ok"], true);
        assert_eq!(v["capturing"], true);

        // 3. Insert a flow and query /api/flows, /api/flows/{id}, /api/flows/export/har
        let id = state.store.insert(NewFlow {
            uid: Some(10234),
            method: "GET".into(),
            scheme: "https".into(),
            host: "api.example.com".into(),
            port: 443,
            path: "/v1/ping".into(),
            url: "https://api.example.com/v1/ping".into(),
            protocol: "HTTP/1.1".into(),
            status: 200,
            remote_addr: "93.184.216.34:443".into(),
            req_headers: vec![],
            res_headers: vec![("content-type".into(), "application/json".into())],
            req_body: vec![],
            res_body: b"{\"pong\":true}".to_vec(),
            req_size: 0,
            res_size: 13,
            duration_ms: 12,
            timestamp_ms: 1733754800000,
            error: None,
            rewritten: false,
            matched_rule: None,
        });

        let resp = app
            .clone()
            .oneshot(
                Request::get("/api/flows?since_id=0&limit=50&q=ping&method=GET&status_group=2xx&uid=10234")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let v = json_body(resp).await;
        assert_eq!(v["total"], 1);
        assert_eq!(v["flows"][0]["id"], id);

        let resp = app.clone().oneshot(
            Request::post("/api/flows/view")
                .header("content-type", "application/json")
                .body(Body::from(r#"[{"field":"body","pattern":"pear"},{"field":"body","pattern":"pong"}]"#))
                .unwrap()
        ).await.unwrap();
        let v = json_body(resp).await;
        assert_eq!(v["total"], 1);
        assert_eq!(v["flows"][0]["matches"], json!([1]));
        assert!(v["flows"][0].get("res_body_text").is_none());

        let resp = app
            .clone()
            .oneshot(
                Request::get(format!("/api/flows/{id}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let v = json_body(resp).await;
        assert_eq!(v["res_body_text"], "{\"pong\":true}");

        let resp = app
            .clone()
            .oneshot(
                Request::get("/api/flows/export/har")
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        let v = json_body(resp).await;
        assert_eq!(v["log"]["version"], "1.2");
        assert_eq!(v["log"]["entries"].as_array().unwrap().len(), 1);

        let selected = json!([{"id":id,"timestamp_ms":1733754800000_i64}]);
        for (path, payload, expected) in [
            ("/api/flows/remove", json!([]), StatusCode::CONFLICT),
            ("/api/flows/export/har?redact=true", selected, StatusCode::OK),
        ] {
            let resp = app.clone().oneshot(
                Request::post(path)
                    .header("content-type", "application/json")
                    .body(Body::from(payload.to_string())).unwrap()
            ).await.unwrap();
            assert_eq!(resp.status(), expected);
        }

        // 4. GET /api/ca/info & POST /api/ca/regenerate
        let resp = app
            .clone()
            .oneshot(Request::get("/api/ca/info").body(Body::empty()).unwrap())
            .await
            .unwrap();
        let ca1 = json_body(resp).await;
        assert_eq!(ca1["exists"], true);

        let resp = app
            .clone()
            .oneshot(Request::post("/api/ca/regenerate").body(Body::empty()).unwrap())
            .await
            .unwrap();
        let ca2 = json_body(resp).await;
        assert_ne!(ca1["sha256_fingerprint"], ca2["sha256_fingerprint"]);

        // 5. DELETE /api/flows & POST /api/capture/stop
        let resp = app
            .clone()
            .oneshot(Request::delete("/api/flows").body(Body::empty()).unwrap())
            .await
            .unwrap();
        let v = json_body(resp).await;
        assert_eq!(v["ok"], true);
        assert_eq!(v["cleared"], 1);

        let resp = app
            .clone()
            .oneshot(Request::post("/api/capture/stop").body(Body::empty()).unwrap())
            .await
            .unwrap();
        let v = json_body(resp).await;
        assert_eq!(v["ok"], true);
        assert_eq!(v["capturing"], false);
    }

    #[tokio::test]
    async fn test_replay_and_explicit_http_proxy_e2e() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        // Start a tiny local mock HTTP upstream server
        let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_addr = mock_listener.local_addr().unwrap();
        let mock_task = tokio::spawn(async move {
            for _ in 0..2 {
                let (mut sock, _) = mock_listener.accept().await.unwrap();
                let mut buf = [0u8; 2048];
                let _ = sock.read(&mut buf).await;
                let body = r#"{"echo":"ok"}"#;
                let resp = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                    body.len(),
                    body
                );
                let _ = sock.write_all(resp.as_bytes()).await;
            }
        });

        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 0, 18081);
        // Find a free port for proxy
        let probe = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy_port = probe.local_addr().unwrap().port();
        drop(probe);

        let state = AppState::new(proxy_port, 18081, dir.path(), ca, ipt);
        state.capture.write().unwrap().capturing = true;

        let proxy_state = Arc::clone(&state);
        let proxy_task = tokio::spawn(async move {
            let _ = crate::proxy::run_proxy_server(proxy_state).await;
        });
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;

        // 1. Test POST /api/replay against local mock server
        let app = build_router(Arc::clone(&state));
        let replay_payload = serde_json::json!({
            "method": "POST",
            "url": format!("http://127.0.0.1:{}/test", mock_addr.port()),
            "headers": [["x-test", "1"]],
            "body_base64": BASE64_STANDARD.encode("hello")
        });
        let resp = app
            .oneshot(
                Request::post("/api/replay")
                    .header("content-type", "application/json")
                    .body(Body::from(replay_payload.to_string()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let v = json_body(resp).await;
        assert_eq!(v["ok"], true);
        assert_eq!(v["status"], 200);
        assert_eq!(v["res_body_text"], r#"{"echo":"ok"}"#);

        // 2. Test explicit HTTP proxy forwarding & flow capture
        let mut client = tokio::net::TcpStream::connect(("127.0.0.1", proxy_port))
            .await
            .unwrap();
        let req_str = format!(
            "GET http://127.0.0.1:{}/via-proxy HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
            mock_addr.port(),
            mock_addr.port()
        );
        client.write_all(req_str.as_bytes()).await.unwrap();
        let mut resp_buf = Vec::new();
        client.read_to_end(&mut resp_buf).await.unwrap();
        let resp_str = String::from_utf8_lossy(&resp_buf);
        assert!(resp_str.contains("200 OK"));
        assert!(resp_str.contains(r#"{"echo":"ok"}"#));

        // Verify flow was recorded in store
        let (flows, total) = state.store.query(&FlowFilter::default());
        assert_eq!(total, 1);
        assert_eq!(flows[0].path, "/via-proxy");
        assert_eq!(flows[0].status, 200);

        proxy_task.abort();
        mock_task.abort();
    }

    #[tokio::test]
    async fn test_rewrite_map_local_and_headers_e2e() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        // Mock upstream that echoes back X-Injected-Req header
        let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_addr = mock_listener.local_addr().unwrap();
        let mock_task = tokio::spawn(async move {
            let (mut sock, _) = mock_listener.accept().await.unwrap();
            let mut buf = [0u8; 4096];
            let n = sock.read(&mut buf).await.unwrap();
            let req_text = String::from_utf8_lossy(&buf[..n]).to_string();
            let has_injected = req_text.to_ascii_lowercase().contains("x-injected-req: skynet-v11");
            let body = if has_injected {
                r#"{"upstream":"saw-injected-header"}"#
            } else {
                r#"{"upstream":"missing-header"}"#
            };
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                body.len(),
                body
            );
            let _ = sock.write_all(resp.as_bytes()).await;
        });

        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 0, 18081);
        let probe = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy_port = probe.local_addr().unwrap().port();
        drop(probe);

        let state = AppState::new(proxy_port, 18081, dir.path(), ca, ipt);
        state.capture.write().unwrap().capturing = true;

        let app = build_router(Arc::clone(&state));

        // Create map_local rule via API
        let resp = app
            .clone()
            .oneshot(
                Request::post("/api/rules/rewrite")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "name": "Mock Local Rule",
                            "enabled": true,
                            "url_pattern": "/mock-endpoint",
                            "method": "GET",
                            "action_type": "map_local",
                            "add_req_headers": [],
                            "add_res_headers": [["X-SkyNet-Mock", "yes"]],
                            "mock_status": 201,
                            "mock_content_type": "application/json",
                            "mock_body": "{\"mock\":true}"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let rule1 = json_body(resp).await;
        let rule1_id = rule1["id"].as_u64().unwrap();

        // Create rewrite_headers rule via API
        let resp = app
            .clone()
            .oneshot(
                Request::post("/api/rules/rewrite")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "name": "Header Rewrite Rule",
                            "enabled": true,
                            "url_pattern": "/rewrite-endpoint",
                            "method": "",
                            "action_type": "rewrite_headers",
                            "add_req_headers": [["X-Injected-Req", "skynet-v11"]],
                            "add_res_headers": [["X-Injected-Res", "ok"]]
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        // Verify persistence on disk
        let reloaded = crate::rules::RuleManager::load_or_create(dir.path());
        assert_eq!(reloaded.list().len(), 2);

        let proxy_state = Arc::clone(&state);
        let proxy_task = tokio::spawn(async move {
            let _ = crate::proxy::run_proxy_server(proxy_state).await;
        });
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;

        // 1. Request hitting map_local (never touches upstream!)
        let mut c1 = tokio::net::TcpStream::connect(("127.0.0.1", proxy_port))
            .await
            .unwrap();
        let req1 = format!(
            "GET http://127.0.0.1:{}/mock-endpoint HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
            mock_addr.port(),
            mock_addr.port()
        );
        c1.write_all(req1.as_bytes()).await.unwrap();
        let mut buf1 = Vec::new();
        c1.read_to_end(&mut buf1).await.unwrap();
        let resp1 = String::from_utf8_lossy(&buf1);
        assert!(resp1.contains("201 Created"), "resp1={resp1}");
        assert!(resp1.to_ascii_lowercase().contains("x-skynet-mock: yes"), "resp1={resp1}");
        assert!(resp1.contains("{\"mock\":true}"), "resp1={resp1}");

        // 2. Request hitting rewrite_headers (reaches upstream with injected req header and returns injected res header)
        let mut c2 = tokio::net::TcpStream::connect(("127.0.0.1", proxy_port))
            .await
            .unwrap();
        let req2 = format!(
            "GET http://127.0.0.1:{}/rewrite-endpoint HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nConnection: close\r\n\r\n",
            mock_addr.port(),
            mock_addr.port()
        );
        c2.write_all(req2.as_bytes()).await.unwrap();
        let mut buf2 = Vec::new();
        c2.read_to_end(&mut buf2).await.unwrap();
        let resp2 = String::from_utf8_lossy(&buf2);
        assert!(resp2.contains("200 OK"), "resp2={resp2}");
        assert!(resp2.contains("saw-injected-header"), "resp2={resp2}");
        assert!(resp2.to_ascii_lowercase().contains("x-injected-res: ok"), "resp2={resp2}");

        // Verify flows recorded with rewritten=true and matched_rule
        let (flows, total) = state.store.query(&FlowFilter::default());
        assert_eq!(total, 2);
        assert!(flows.iter().all(|f| f.rewritten));
        assert!(flows.iter().any(|f| f.matched_rule.as_deref() == Some("Mock Local Rule")));
        assert!(flows.iter().any(|f| f.matched_rule.as_deref() == Some("Header Rewrite Rule")));

        // Toggle & Delete rule1 via API
        let resp = app
            .clone()
            .oneshot(
                Request::post(format!("/api/rules/rewrite/{rule1_id}/toggle"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(json_body(resp).await["enabled"], false);

        let resp = app
            .oneshot(
                Request::delete(format!("/api/rules/rewrite/{rule1_id}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(json_body(resp).await["ok"], true);

        proxy_task.abort();
        mock_task.abort();
    }

    #[tokio::test]
    async fn test_breakpoint_live_pause_modify_and_timeout_e2e() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        // Mock upstream that echoes request body
        let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_addr = mock_listener.local_addr().unwrap();
        let mock_task = tokio::spawn(async move {
            let (mut sock, _) = mock_listener.accept().await.unwrap();
            let mut buf = [0u8; 4096];
            let n = sock.read(&mut buf).await.unwrap();
            let req_text = String::from_utf8_lossy(&buf[..n]).to_string();
            let body = if req_text.contains("edited-req-body") {
                "upstream-orig-res"
            } else {
                "upstream-unexpected"
            };
            let resp = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                body.len(),
                body
            );
            let _ = sock.write_all(resp.as_bytes()).await;
        });

        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 0, 18081);
        let probe = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy_port = probe.local_addr().unwrap().port();
        drop(probe);

        let state = AppState::new(proxy_port, 18081, dir.path(), ca, ipt);
        state.capture.write().unwrap().capturing = true;

        // Verify timeout fail-safe returns None quickly when unresolved
        let timed_out = state
            .breakpoints
            .pause(
                "request",
                "GET",
                "http://example.com/timeout",
                0,
                vec![],
                String::new(),
                std::time::Duration::from_millis(30),
            )
            .await;
        assert!(timed_out.is_none());
        assert_eq!(state.breakpoints.pending_count(), 0);

        let app = build_router(Arc::clone(&state));

        // Add a "both" phase breakpoint rule for /bp-test
        let resp = app
            .clone()
            .oneshot(
                Request::post("/api/breakpoints/rules")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "name": "Pause BP Test",
                            "enabled": true,
                            "url_pattern": "/bp-test",
                            "method": "POST",
                            "phase": "both"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        let proxy_state = Arc::clone(&state);
        let proxy_task = tokio::spawn(async move {
            let _ = crate::proxy::run_proxy_server(proxy_state).await;
        });
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;

        // Spawn client request in background (it will pause at request phase, then response phase)
        let client_task = tokio::spawn(async move {
            let mut client = tokio::net::TcpStream::connect(("127.0.0.1", proxy_port))
                .await
                .unwrap();
            let body = "original-req-body";
            let req_str = format!(
                "POST http://127.0.0.1:{}/bp-test HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                mock_addr.port(),
                mock_addr.port(),
                body.len(),
                body
            );
            client.write_all(req_str.as_bytes()).await.unwrap();
            let mut resp_buf = Vec::new();
            client.read_to_end(&mut resp_buf).await.unwrap();
            String::from_utf8_lossy(&resp_buf).to_string()
        });

        // Wait for request-phase pending breakpoint
        let req_bp_id = loop {
            let pending = state.breakpoints.list_pending();
            if let Some(p) = pending.first() {
                assert_eq!(p.phase, "request");
                assert_eq!(p.body_text, "original-req-body");
                break p.id;
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        };

        // Health endpoint reports pending_breakpoints == 1
        let health_resp = app
            .clone()
            .oneshot(Request::get("/api/health").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(json_body(health_resp).await["pending_breakpoints"], 1);

        // Resolve request breakpoint with modified body
        let resolve_resp = app
            .clone()
            .oneshot(
                Request::post(format!("/api/breakpoints/pending/{req_bp_id}/resolve"))
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "action": "continue",
                            "body_text": "edited-req-body"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(json_body(resolve_resp).await["ok"], true);

        // Wait for response-phase pending breakpoint
        let res_bp_id = loop {
            let pending = state.breakpoints.list_pending();
            if let Some(p) = pending.first() {
                assert_eq!(p.phase, "response");
                assert_eq!(p.status, 200);
                assert_eq!(p.body_text, "upstream-orig-res");
                break p.id;
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        };

        // Resolve response breakpoint with modified status & body
        let resolve_resp2 = app
            .clone()
            .oneshot(
                Request::post(format!("/api/breakpoints/pending/{res_bp_id}/resolve"))
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "action": "continue",
                            "status": 202,
                            "body_text": "edited-res-body"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(json_body(resolve_resp2).await["ok"], true);

        let client_resp = client_task.await.unwrap();
        assert!(client_resp.contains("202 Accepted"), "client_resp={client_resp}");
        assert!(client_resp.contains("edited-res-body"), "client_resp={client_resp}");

        proxy_task.abort();
        mock_task.abort();
    }

    #[tokio::test]
    async fn test_websocket_upgrade_and_frame_capture_e2e() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        // Mock WebSocket echo server
        let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_addr = mock_listener.local_addr().unwrap();
        let mock_task = tokio::spawn(async move {
            let (mut sock, _) = mock_listener.accept().await.unwrap();
            let mut buf = [0u8; 2048];
            let _ = sock.read(&mut buf).await.unwrap();
            let resp = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: dummy-accept\r\n\r\n";
            sock.write_all(resp.as_bytes()).await.unwrap();

            // Read masked client frame and send back an unmasked server text frame
            let mut frame_buf = [0u8; 256];
            let _ = sock.read(&mut frame_buf).await.unwrap();
            // Unmasked server text frame: "pong!"
            let server_frame: &[u8] = &[0x81, 0x05, b'p', b'o', b'n', b'g', b'!'];
            sock.write_all(server_frame).await.unwrap();
            let _ = sock.shutdown().await;
        });

        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 0, 18081);
        let probe = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy_port = probe.local_addr().unwrap().port();
        drop(probe);

        let state = AppState::new(proxy_port, 18081, dir.path(), ca, ipt);
        state.capture.write().unwrap().capturing = true;

        let proxy_state = Arc::clone(&state);
        let proxy_task = tokio::spawn(async move {
            let _ = crate::proxy::run_proxy_server(proxy_state).await;
        });
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;

        let mut client = tokio::net::TcpStream::connect(("127.0.0.1", proxy_port))
            .await
            .unwrap();
        let upgrade_req = format!(
            "GET http://127.0.0.1:{}/ws HTTP/1.1\r\nHost: 127.0.0.1:{}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n",
            mock_addr.port(),
            mock_addr.port()
        );
        client.write_all(upgrade_req.as_bytes()).await.unwrap();

        // Read 101 response
        let mut resp_buf = [0u8; 512];
        let n = client.read(&mut resp_buf).await.unwrap();
        let resp_str = String::from_utf8_lossy(&resp_buf[..n]);
        assert!(resp_str.contains("101 Switching Protocols"), "resp_str={resp_str}");

        // Send masked client text frame: "ping!" with mask [0x11, 0x22, 0x33, 0x44]
        let mask = [0x11u8, 0x22, 0x33, 0x44];
        let payload = b"ping!";
        let mut client_frame = vec![0x81, 0x80 | (payload.len() as u8)];
        client_frame.extend_from_slice(&mask);
        for (i, &b) in payload.iter().enumerate() {
            client_frame.push(b ^ mask[i % 4]);
        }
        client.write_all(&client_frame).await.unwrap();

        // Read server's unmasked frame
        let mut srv_buf = [0u8; 64];
        let sn = client.read(&mut srv_buf).await.unwrap();
        assert_eq!(&srv_buf[..sn], &[0x81, 0x05, b'p', b'o', b'n', b'g', b'!']);
        drop(client);

        // Give relay task a moment to record both frames
        tokio::time::sleep(std::time::Duration::from_millis(50)).await;

        let (flows, total) = state.store.query(&FlowFilter::default());
        assert_eq!(total, 1);
        assert_eq!(flows[0].protocol, "WS");
        assert_eq!(flows[0].status, 101);
        assert_eq!(flows[0].ws_frame_count, 2);

        let detail = state.store.get(flows[0].id).unwrap();
        assert_eq!(detail.ws_frames.len(), 2);
        assert!(detail.ws_frames.iter().any(|f| f.direction == "send" && f.payload_text == "ping!"));
        assert!(detail.ws_frames.iter().any(|f| f.direction == "recv" && f.payload_text == "pong!"));

        proxy_task.abort();
        mock_task.abort();
    }

    #[tokio::test]
    async fn test_network_config_custom_hosts_and_ignore_self_signed_tls_e2e() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio_rustls::TlsAcceptor;

        #[allow(deprecated)]
        let _ = rustls::crypto::ring::default_provider().install_default();

        // 1. Start a mock HTTPS server using a self-signed cert (not in WebPKI roots).
        let cert_dir = tempfile::tempdir().unwrap();
        let mock_ca = CaManager::load_or_create(cert_dir.path()).unwrap();
        let server_cfg = mock_ca.server_config_for_host("selfsigned.dev.local").unwrap();
        let acceptor = TlsAcceptor::from(server_cfg);
        let tls_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let tls_addr = tls_listener.local_addr().unwrap();

        let mock_task = tokio::spawn(async move {
            loop {
                let Ok((sock, _)) = tls_listener.accept().await else {
                    break;
                };
                let acc = acceptor.clone();
                tokio::spawn(async move {
                    if let Ok(mut tls) = acc.accept(sock).await {
                        let mut buf = [0u8; 1024];
                        let _ = tls.read(&mut buf).await;
                        let body = r#"{"tls":"self-signed-ok"}"#;
                        let resp = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                            body.len(),
                            body
                        );
                        let _ = tls.write_all(resp.as_bytes()).await;
                    }
                });
            }
        });

        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 18080, 18081);
        let state = AppState::new(18080, 18081, dir.path(), ca, ipt);
        let app = build_router(Arc::clone(&state));

        // 2. Map selfsigned.dev.local -> 127.0.0.1:<tls_addr.port()>, strict TLS first.
        let put_strict = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/api/network")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "host_mappings": [{ "host": "*.dev.local", "target": "127.0.0.1", "port": tls_addr.port() }],
                            "ignore_upstream_tls_errors": false
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(put_strict.status(), StatusCode::OK);

        // Replay to selfsigned.dev.local should fail with strict TLS verification.
        let fail_resp = app
            .clone()
            .oneshot(
                Request::post("/api/replay")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "method": "GET",
                            "url": "https://selfsigned.dev.local/ping"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        let fail_json = json_body(fail_resp).await;
        assert_eq!(fail_json["ok"], false);

        // 3. Enable ignore_upstream_tls_errors and retry.
        let put_insecure = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri("/api/network")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "host_mappings": [{ "host": "*.dev.local", "target": "127.0.0.1", "port": tls_addr.port() }],
                            "ignore_upstream_tls_errors": true
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(put_insecure.status(), StatusCode::OK);

        let ok_resp = app
            .clone()
            .oneshot(
                Request::post("/api/replay")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        serde_json::json!({
                            "method": "GET",
                            "url": "https://selfsigned.dev.local/ping"
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        let ok_json = json_body(ok_resp).await;
        assert_eq!(ok_json["ok"], true, "replay failed: {ok_json}");
        assert_eq!(ok_json["status"], 200);
        assert_eq!(ok_json["res_body_text"], r#"{"tls":"self-signed-ok"}"#);

        // 4. Verify auto-bypass endpoints.
        state.auto_bypass_hosts.insert("pinned.example.com".to_string());
        let list_ab = app
            .clone()
            .oneshot(Request::get("/api/bypass/auto").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(json_body(list_ab).await["hosts"], serde_json::json!(["pinned.example.com"]));

        let clear_ab = app
            .clone()
            .oneshot(Request::delete("/api/bypass/auto").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(json_body(clear_ab).await["cleared"], 1);
        assert!(state.auto_bypass_hosts.is_empty());

        mock_task.abort();
    }

    #[tokio::test]
    async fn test_sessions_and_har_import_api_e2e() {
        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 18080, 18081);
        let state = AppState::new(18080, 18081, dir.path(), ca, ipt);
        let app = build_router(Arc::clone(&state));

        let har_payload = serde_json::json!({
            "log": {
                "version": "1.2",
                "entries": [
                    {
                        "startedDateTime": "2026-12-18T10:00:00.000Z",
                        "time": 66,
                        "request": {
                            "method": "GET",
                            "url": "https://api.har.test/v1/hello",
                            "httpVersion": "HTTP/1.1",
                            "headers": [{"name": "Accept", "value": "application/json"}]
                        },
                        "response": {
                            "status": 200,
                            "httpVersion": "HTTP/1.1",
                            "headers": [{"name": "Content-Type", "value": "application/json"}],
                            "content": {
                                "mimeType": "application/json",
                                "text": "{\"from\":\"har\"}"
                            }
                        }
                    }
                ]
            }
        })
        .to_string();

        // 1. Import HAR and auto-save as session.
        let imp = app
            .clone()
            .oneshot(
                Request::post("/api/flows/import/har?replace=true&save_as=HAR%20Demo")
                    .header("content-type", "application/json")
                    .body(Body::from(har_payload))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(imp.status(), StatusCode::OK);
        let imp_json = json_body(imp).await;
        assert_eq!(imp_json["imported"], 1);
        let sess_id = imp_json["session"]["id"].as_str().unwrap().to_string();

        // 2. Clear flows, then load the saved session back.
        let _ = app
            .clone()
            .oneshot(Request::delete("/api/flows").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(state.store.len(), 0);

        let loaded = app
            .clone()
            .oneshot(
                Request::post(format!("/api/sessions/{sess_id}/load"))
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"replace":true}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(loaded.status(), StatusCode::OK);
        assert_eq!(json_body(loaded).await["loaded"], 1);
        assert_eq!(state.store.len(), 1);

        // 3. Rename & delete session.
        let upd = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("PUT")
                    .uri(format!("/api/sessions/{sess_id}"))
                    .header("content-type", "application/json")
                    .body(Body::from(r#"{"name":"Renamed HAR","note":"ok"}"#))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(json_body(upd).await["name"], "Renamed HAR");

        let del = app
            .clone()
            .oneshot(
                Request::delete(format!("/api/sessions/{sess_id}"))
                    .body(Body::empty())
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(json_body(del).await["ok"], true);
    }
}
