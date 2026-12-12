use std::net::SocketAddr;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context as TaskContext, Poll};
use std::time::{Duration, Instant};

use anyhow::{anyhow, Context, Result};
use bytes::Bytes;
use http::{HeaderMap, HeaderName, HeaderValue, Method, Request, Response, StatusCode, Uri};
use http_body_util::combinators::BoxBody;
use http_body_util::{BodyExt, Full};
use hyper::body::{Body, Frame, Incoming};
use hyper::service::service_fn;
use hyper_util::rt::TokioIo;
use rustls::pki_types::ServerName;
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc;
use tokio_rustls::{TlsAcceptor, TlsConnector};

use crate::breakpoint::DEFAULT_BREAKPOINT_TIMEOUT;
use crate::config::host_matches_bypass;
use crate::proc_uid;
use crate::rules::{apply_header_overrides, apply_header_removals, resolve_map_remote};
use crate::state::AppState;
use crate::store::{
    decode_body_for_display, find_header, now_timestamp_ms, NewFlow, WsFrame, MAX_BODY_BYTES,
    MAX_WS_FRAME_PREVIEW_BYTES,
};

type ProxyBody = BoxBody<Bytes, hyper::Error>;

struct ChannelBody {
    rx: mpsc::Receiver<Result<Frame<Bytes>, hyper::Error>>,
}

impl Body for ChannelBody {
    type Data = Bytes;
    type Error = hyper::Error;

    fn poll_frame(
        mut self: Pin<&mut Self>,
        cx: &mut TaskContext<'_>,
    ) -> Poll<Option<Result<Frame<Self::Data>, Self::Error>>> {
        self.rx.poll_recv(cx)
    }
}

fn full_proxy_body(bytes: Bytes) -> ProxyBody {
    Full::new(bytes).map_err(|never| match never {}).boxed()
}

pub struct UpstreamStream {
    pub status: StatusCode,
    pub headers: Vec<(String, String)>,
    pub body: Incoming,
    pub remote_addr: String,
    pub started: Instant,
}

const UPSTREAM_TIMEOUT: Duration = Duration::from_secs(30);

fn is_cert_rejection_error(err: &std::io::Error) -> bool {
    let msg = err.to_string();
    msg.contains("CertificateUnknown")
        || msg.contains("UnknownCA")
        || msg.contains("BadCertificate")
        || msg.contains("AccessDenied")
}

pub struct UpstreamResponse {
    pub status: StatusCode,
    pub headers: Vec<(String, String)>,
    pub body: Bytes,
    #[allow(dead_code)]
    pub remote_addr: String,
    pub duration_ms: u64,
}

/// Start the local proxy listener on dual-stack `[::]:<proxy_port>` (falling back to `0.0.0.0`)
/// so both `iptables` (IPv4) and `ip6tables` (IPv6) REDIRECT work across all interfaces.
pub async fn run_proxy_server(state: Arc<AppState>) -> Result<()> {
    let (listener, bound_addr) = bind_dual_stack_proxy(state.proxy_port).await?;

    tracing::info!(
        "Proxy server listening on http://{bound_addr} (dual-stack transparent + explicit HTTP/CONNECT)"
    );

    loop {
        let (stream, peer_addr) = match listener.accept().await {
            Ok(pair) => pair,
            Err(err) => {
                tracing::warn!("Proxy accept error: {err}");
                continue;
            }
        };

        let st = Arc::clone(&state);
        tokio::spawn(async move {
            if let Err(err) = handle_client_connection(stream, peer_addr, st).await {
                tracing::warn!("Proxy connection from {peer_addr} ended: {err:#}");
            }
        });
    }
}

async fn handle_client_connection(
    stream: TcpStream,
    peer_addr: SocketAddr,
    state: Arc<AppState>,
) -> Result<()> {
    let _ = stream.set_nodelay(true);
    let uid = proc_uid::lookup_uid_by_peer(peer_addr);

    // Detect whether this is a transparent iptables REDIRECT connection or an explicit proxy connection.
    let original_dst = get_original_dst(&stream).filter(|orig| {
        !(orig.ip().is_loopback() && orig.port() == state.proxy_port)
    });

    if let Some(orig) = original_dst {
        handle_transparent_connection(stream, orig, uid, state).await
    } else {
        handle_explicit_connection(stream, uid, state).await
    }
}

async fn handle_transparent_connection(
    stream: TcpStream,
    orig_dst: SocketAddr,
    uid: Option<u32>,
    state: Arc<AppState>,
) -> Result<()> {
    let mut peek_buf = [0u8; 4096];
    let n = tokio::time::timeout(Duration::from_secs(10), stream.peek(&mut peek_buf))
        .await
        .context("timed out peeking transparent client bytes")??;

    if n == 0 {
        return Ok(());
    }

    let (capturing, bypass_hosts) = {
        let cfg = state.capture.read().unwrap();
        (cfg.capturing, cfg.bypass_hosts.clone())
    };

    // TLS ClientHello starts with ContentType=0x16 (Handshake), Version=0x03 0x0x
    if n >= 5 && peek_buf[0] == 0x16 && peek_buf[1] == 0x03 {
        let sni = extract_sni(&peek_buf[..n]);
        let target_host = sni.unwrap_or_else(|| orig_dst.ip().to_string());
        let host_key = target_host.to_ascii_lowercase();
        let port = orig_dst.port();

        if !capturing
            || host_matches_bypass(&target_host, &bypass_hosts)
            || state.auto_bypass_hosts.contains(&host_key)
        {
            tracing::debug!("Transparent TLS passthrough -> {target_host}:{port} ({orig_dst})");
            return tcp_passthrough(stream, orig_dst).await;
        }

        let mut server_cfg = (*state.ca.server_config_for_host(&target_host)?).clone();
        server_cfg.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
        let acceptor = TlsAcceptor::from(Arc::new(server_cfg));
        let tls_stream = match acceptor.accept(stream).await {
            Ok(s) => s,
            Err(err) => {
                let auto_bypassed = is_cert_rejection_error(&err);
                if auto_bypassed {
                    state.auto_bypass_hosts.insert(host_key);
                }
                let err_msg = if auto_bypassed {
                    format!("TLS MITM handshake failed for {target_host}: {err} (已自动放行该域名后续连接)")
                } else {
                    format!("TLS MITM handshake failed for {target_host}: {err}")
                };
                tracing::warn!("{err_msg}");
                state.store.insert(NewFlow {
                    uid,
                    method: "TLS".to_string(),
                    scheme: "https".to_string(),
                    host: target_host.clone(),
                    port,
                    path: "/".to_string(),
                    url: format!("https://{target_host}/"),
                    protocol: "TLS".to_string(),
                    status: 0,
                    req_size: 0,
                    res_size: 0,
                    remote_addr: orig_dst.to_string(),
                    req_headers: vec![],
                    res_headers: vec![],
                    req_body: vec![],
                    res_body: vec![],
                    duration_ms: 0,
                    timestamp_ms: now_timestamp_ms(),
                    error: Some(err_msg.clone()),
                    rewritten: false,
                    matched_rule: None,
                });
                return Err(anyhow!(err_msg));
            }
        };

        return serve_mitm_http(
            tls_stream,
            "https".to_string(),
            target_host,
            port,
            Some(orig_dst),
            uid,
            state,
        )
        .await;
    }

    // Plain HTTP/1.1 detection
    if capturing && looks_like_http(&peek_buf[..n]) {
        return serve_mitm_http(
            stream,
            "http".to_string(),
            orig_dst.ip().to_string(),
            orig_dst.port(),
            Some(orig_dst),
            uid,
            state,
        )
        .await;
    }

    // Non-HTTP or capture paused: transparent TCP passthrough
    tcp_passthrough(stream, orig_dst).await
}

async fn handle_explicit_connection(
    stream: TcpStream,
    uid: Option<u32>,
    state: Arc<AppState>,
) -> Result<()> {
    let mut peek_buf = [0u8; 64];
    let n = tokio::time::timeout(Duration::from_secs(10), stream.peek(&mut peek_buf))
        .await
        .context("timed out peeking explicit proxy bytes")??;
    if n == 0 {
        return Ok(());
    }

    let head = String::from_utf8_lossy(&peek_buf[..n]);
    if head.len() >= 8 && head[..8].eq_ignore_ascii_case("CONNECT ") {
        handle_explicit_connect(stream, uid, state).await
    } else {
        // Plain explicit HTTP proxy (e.g., GET http://example.com/path HTTP/1.1)
        serve_explicit_plain_http1(stream, uid, state).await
    }
}

async fn handle_explicit_connect(
    stream: TcpStream,
    uid: Option<u32>,
    state: Arc<AppState>,
) -> Result<()> {
    let mut reader = BufReader::new(stream);
    let mut request_line = String::new();
    reader.read_line(&mut request_line).await?;

    // Drain remaining request headers until empty line
    loop {
        let mut line = String::new();
        let bytes_read = reader.read_line(&mut line).await?;
        if bytes_read == 0 || line == "\r\n" || line == "\n" {
            break;
        }
    }

    let authority = request_line
        .split_whitespace()
        .nth(1)
        .ok_or_else(|| anyhow!("malformed CONNECT request line: {request_line}"))?;
    let (connect_host, connect_port) = split_host_port(authority, 443);

    let mut stream = reader.into_inner();
    stream
        .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
        .await?;
    stream.flush().await?;

    let mut peek_buf = [0u8; 4096];
    let n = tokio::time::timeout(Duration::from_secs(10), stream.peek(&mut peek_buf))
        .await
        .context("timed out peeking CONNECT tunnel bytes")??;
    if n == 0 {
        return Ok(());
    }

    let (capturing, bypass_hosts) = {
        let cfg = state.capture.read().unwrap();
        (cfg.capturing, cfg.bypass_hosts.clone())
    };

    if n >= 5 && peek_buf[0] == 0x16 && peek_buf[1] == 0x03 {
        let sni = extract_sni(&peek_buf[..n]);
        let target_host = sni.unwrap_or_else(|| connect_host.clone());
        let host_key = target_host.to_ascii_lowercase();

        if !capturing
            || host_matches_bypass(&target_host, &bypass_hosts)
            || state.auto_bypass_hosts.contains(&host_key)
        {
            tracing::debug!("Explicit CONNECT TLS passthrough -> {target_host}:{connect_port}");
            let upstream = TcpStream::connect((connect_host.as_str(), connect_port)).await?;
            let _ = upstream.set_nodelay(true);
            let mut client = stream;
            let mut upstream = upstream;
            let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
            return Ok(());
        }

        let mut server_cfg = (*state.ca.server_config_for_host(&target_host)?).clone();
        server_cfg.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
        let acceptor = TlsAcceptor::from(Arc::new(server_cfg));
        let tls_stream = match acceptor.accept(stream).await {
            Ok(s) => s,
            Err(err) => {
                if is_cert_rejection_error(&err) {
                    state.auto_bypass_hosts.insert(host_key);
                }
                return Err(err)
                    .with_context(|| format!("CONNECT MITM handshake failed for {target_host}"));
            }
        };

        return serve_mitm_http(
            tls_stream,
            "https".to_string(),
            target_host,
            connect_port,
            None,
            uid,
            state,
        )
        .await;
    }

    // Non-TLS over CONNECT: direct TCP tunnel
    let mut upstream = TcpStream::connect((connect_host.as_str(), connect_port)).await?;
    let _ = upstream.set_nodelay(true);
    let mut client = stream;
    let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
    Ok(())
}

async fn serve_mitm_http<S>(
    io: S,
    scheme: String,
    default_host: String,
    default_port: u16,
    fallback_addr: Option<SocketAddr>,
    uid: Option<u32>,
    state: Arc<AppState>,
) -> Result<()>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let service = service_fn(move |req: Request<Incoming>| {
        let state = Arc::clone(&state);
        let scheme = scheme.clone();
        let default_host = default_host.clone();
        async move {
            let resp = forward_and_record(
                req,
                &scheme,
                &default_host,
                default_port,
                fallback_addr,
                uid,
                &state,
            )
            .await;
            Ok::<_, std::convert::Infallible>(resp)
        }
    });

    let mut builder =
        hyper_util::server::conn::auto::Builder::new(hyper_util::rt::TokioExecutor::new());
    builder.http1().preserve_header_case(true);
    builder
        .serve_connection_with_upgrades(TokioIo::new(io), service)
        .await
        .map_err(|e| anyhow!("HTTP MITM connection error: {e}"))
}

async fn serve_explicit_plain_http1(
    stream: TcpStream,
    uid: Option<u32>,
    state: Arc<AppState>,
) -> Result<()> {
    let service = service_fn(move |req: Request<Incoming>| {
        let state = Arc::clone(&state);
        async move {
            let uri_host = req.uri().host().map(str::to_string);
            let uri_port = req.uri().port_u16();
            let header_host = req
                .headers()
                .get(http::header::HOST)
                .and_then(|v| v.to_str().ok())
                .map(str::to_string);

            let (host, port) = if let Some(h) = uri_host {
                (h, uri_port.unwrap_or(80))
            } else if let Some(hh) = header_host {
                split_host_port(&hh, 80)
            } else {
                return Ok::<_, std::convert::Infallible>(error_response(
                    StatusCode::BAD_REQUEST,
                    "Missing Host header or absolute URI",
                ));
            };

            let resp = forward_and_record(req, "http", &host, port, None, uid, &state).await;
            Ok::<_, std::convert::Infallible>(resp)
        }
    });

    hyper::server::conn::http1::Builder::new()
        .preserve_header_case(true)
        .serve_connection(TokioIo::new(stream), service)
        .with_upgrades()
        .await
        .map_err(|e| anyhow!("explicit HTTP/1.1 proxy error: {e}"))
}

async fn forward_and_record(
    req: Request<Incoming>,
    scheme: &str,
    default_host: &str,
    default_port: u16,
    fallback_addr: Option<SocketAddr>,
    uid: Option<u32>,
    state: &Arc<AppState>,
) -> Response<ProxyBody> {
    let timestamp_ms = now_timestamp_ms();
    let started = Instant::now();

    let method = req.method().clone();
    let uri = req.uri().clone();
    let version_str = format!("{:?}", req.version());

    let mut req_headers: Vec<(String, String)> = req
        .headers()
        .iter()
        .map(|(k, v)| (k.as_str().to_string(), v.to_str().unwrap_or("").to_string()))
        .collect();

    // Determine effective host & port (prefer Host header for plain HTTP when default_host is an IP,
    // or URI authority for HTTP/2 requests where :authority replaces Host).
    let (host, port) = if let Some(hh) = req
        .headers()
        .get(http::header::HOST)
        .and_then(|v| v.to_str().ok())
    {
        let (h, p) = split_host_port(hh, default_port);
        if scheme == "http" && !h.is_empty() {
            (h, p)
        } else {
            (default_host.to_string(), default_port)
        }
    } else if let Some(uri_host) = uri.host() {
        if !uri_host.is_empty() && (scheme == "http" || default_host.is_empty()) {
            (uri_host.to_string(), uri.port_u16().unwrap_or(default_port))
        } else {
            (default_host.to_string(), default_port)
        }
    } else {
        (default_host.to_string(), default_port)
    };

    let path_and_query = uri
        .path_and_query()
        .map(|pq| pq.as_str().to_string())
        .unwrap_or_else(|| "/".to_string());

    let full_url = build_full_url(scheme, &host, port, &path_and_query);

    let (capturing, bypass_hosts) = {
        let cfg = state.capture.read().unwrap();
        (cfg.capturing, cfg.bypass_hosts.clone())
    };
    let should_record = capturing && !host_matches_bypass(&host, &bypass_hosts);

    // Handle WebSocket upgrades over raw stream + RFC 6455 frame capture
    if is_websocket_upgrade(req.headers()) {
        return handle_websocket_upgrade(
            req,
            scheme,
            &host,
            port,
            &path_and_query,
            &full_url,
            fallback_addr,
            uid,
            should_record,
            timestamp_ms,
            started,
            state,
        )
        .await;
    }

    let mut req_body_bytes = match req.into_body().collect().await {
        Ok(collected) => collected.to_bytes(),
        Err(err) => {
            return error_response(
                StatusCode::BAD_REQUEST,
                &format!("Failed to read request body: {err}"),
            );
        }
    };
    let mut req_size = req_body_bytes.len();

    // 1. Check Rewrite / Map Local rules
    let matched_rewrite = if should_record {
        state.rules.find_match(method.as_str(), &full_url)
    } else {
        None
    };

    let mut rewritten = false;
    let mut matched_rule_name: Option<String> = None;
    let mut upstream_scheme = scheme.to_string();
    let mut upstream_host = host.clone();
    let mut upstream_port = port;
    let mut upstream_path_and_query = path_and_query.clone();
    let mut upstream_fallback_addr = fallback_addr;

    if let Some(ref rule) = matched_rewrite {
        if rule.delay_ms > 0 {
            tokio::time::sleep(Duration::from_millis(rule.delay_ms.min(60_000))).await;
        }
        if rule.action_type.eq_ignore_ascii_case("map_local") {
            let status = StatusCode::from_u16(rule.mock_status).unwrap_or(StatusCode::OK);
            let mut res_headers = Vec::new();
            if !rule.mock_content_type.trim().is_empty() {
                res_headers.push((
                    "content-type".to_string(),
                    rule.mock_content_type.trim().to_string(),
                ));
            }
            apply_header_overrides(&mut res_headers, &rule.add_res_headers);
            apply_header_removals(&mut res_headers, &rule.remove_res_headers);
            let res_body = Bytes::from(rule.mock_body.clone());
            let duration_ms = started.elapsed().as_millis() as u64;

            state.store.insert(NewFlow {
                uid,
                method: method.to_string(),
                scheme: scheme.to_string(),
                host: host.clone(),
                port,
                path: path_and_query,
                url: full_url,
                protocol: version_str,
                status: status.as_u16(),
                remote_addr: "local:map_local".to_string(),
                req_headers,
                res_headers: res_headers.clone(),
                req_body: req_body_bytes.to_vec(),
                res_body: res_body.to_vec(),
                req_size,
                res_size: res_body.len(),
                duration_ms,
                timestamp_ms,
                error: None,
                rewritten: true,
                matched_rule: Some(rule.name.clone()),
            });

            return build_http_response(status, &res_headers, res_body);
        } else {
            if rule.action_type.eq_ignore_ascii_case("map_remote") {
                if let Some((r_scheme, r_host, r_port, r_pq)) =
                    resolve_map_remote(&rule.map_remote_url, &path_and_query)
                {
                    upstream_scheme = r_scheme;
                    upstream_host = r_host.clone();
                    upstream_port = r_port;
                    upstream_path_and_query = r_pq;
                    upstream_fallback_addr = None;
                    let host_hdr = if (upstream_scheme == "http" && r_port == 80)
                        || (upstream_scheme == "https" && r_port == 443)
                    {
                        r_host
                    } else {
                        format!("{r_host}:{r_port}")
                    };
                    apply_header_overrides(&mut req_headers, &[("host".to_string(), host_hdr)]);
                }
            }
            apply_header_removals(&mut req_headers, &rule.remove_req_headers);
            apply_header_overrides(&mut req_headers, &rule.add_req_headers);
            rewritten = true;
            matched_rule_name = Some(rule.name.clone());
        }
    }

    // 2. Breakpoint (request phase)
    if should_record
        && state
            .breakpoints
            .matches_phase(method.as_str(), &full_url, "request")
            .is_some()
    {
        let orig_req_body_text = String::from_utf8_lossy(&req_body_bytes).into_owned();
        if let Some(res) = state
            .breakpoints
            .pause(
                "request",
                method.as_str(),
                &full_url,
                0,
                req_headers.clone(),
                orig_req_body_text.clone(),
                DEFAULT_BREAKPOINT_TIMEOUT,
            )
            .await
        {
            if res.action.eq_ignore_ascii_case("abort") {
                let duration_ms = started.elapsed().as_millis() as u64;
                state.store.insert(NewFlow {
                    uid,
                    method: method.to_string(),
                    scheme: scheme.to_string(),
                    host,
                    port,
                    path: path_and_query,
                    url: full_url,
                    protocol: version_str,
                    status: StatusCode::BAD_GATEWAY.as_u16(),
                    remote_addr: fallback_addr.map(|a| a.to_string()).unwrap_or_default(),
                    req_headers,
                    res_headers: Vec::new(),
                    req_body: req_body_bytes.to_vec(),
                    res_body: Vec::new(),
                    req_size,
                    res_size: 0,
                    duration_ms,
                    timestamp_ms,
                    error: Some("Aborted by SkyNet breakpoint".to_string()),
                    rewritten,
                    matched_rule: matched_rule_name,
                });
                return error_response(StatusCode::BAD_GATEWAY, "Aborted by SkyNet breakpoint");
            }
            if let Some(new_headers) = res.headers {
                req_headers = new_headers;
            }
            if let Some(new_body) = res.body_text {
                if new_body != orig_req_body_text {
                    req_body_bytes = Bytes::from(new_body.into_bytes());
                    req_size = req_body_bytes.len();
                }
            }
        }
    }

    let has_response_breakpoint = should_record
        && state
            .breakpoints
            .matches_phase(method.as_str(), &full_url, "response")
            .is_some();
    let has_res_body_replace = matched_rewrite
        .as_ref()
        .map(|r| !r.action_type.eq_ignore_ascii_case("map_local") && !r.res_body_replace_from.is_empty())
        .unwrap_or(false);

    match send_upstream_streaming(
        Arc::clone(&state.upstream_tls),
        &upstream_scheme,
        &upstream_host,
        upstream_port,
        upstream_fallback_addr,
        method.clone(),
        &upstream_path_and_query,
        &req_headers,
        req_body_bytes.clone(),
    )
    .await
    {
        Ok(mut up) => {
            if let Some(ref rule) = matched_rewrite {
                if !rule.action_type.eq_ignore_ascii_case("map_local") {
                    apply_header_removals(&mut up.headers, &rule.remove_res_headers);
                    apply_header_overrides(&mut up.headers, &rule.add_res_headers);
                }
            }

            // 3. Breakpoint (response phase) or response body rewrite requires buffering full body.
            if has_response_breakpoint || has_res_body_replace {
                let mut res_body = match tokio::time::timeout(UPSTREAM_TIMEOUT, up.body.collect())
                    .await
                {
                    Ok(Ok(collected)) => collected.to_bytes(),
                    Ok(Err(err)) => {
                        return error_response(
                            StatusCode::BAD_GATEWAY,
                            &format!("Failed to read upstream response body: {err}"),
                        );
                    }
                    Err(_) => {
                        return error_response(
                            StatusCode::GATEWAY_TIMEOUT,
                            "Timed out reading upstream response body",
                        );
                    }
                };

                if has_res_body_replace {
                    if let Some(ref rule) = matched_rewrite {
                        let ct = find_header(&up.headers, "content-type").unwrap_or_default();
                        let ce = find_header(&up.headers, "content-encoding");
                        let (decoded, is_binary) = decode_body_for_display(&res_body, ce, ct);
                        if !is_binary && decoded.contains(&rule.res_body_replace_from) {
                            let replaced = decoded
                                .replace(&rule.res_body_replace_from, &rule.res_body_replace_to);
                            res_body = Bytes::from(replaced.into_bytes());
                            up.headers
                                .retain(|(k, _)| !k.eq_ignore_ascii_case("content-encoding"));
                        }
                    }
                }

                if has_response_breakpoint {
                    let ct = find_header(&up.headers, "content-type").unwrap_or_default();
                    let ce = find_header(&up.headers, "content-encoding");
                    let (orig_res_body_text, _) = decode_body_for_display(&res_body, ce, ct);
                    if let Some(res) = state
                        .breakpoints
                        .pause(
                            "response",
                            method.as_str(),
                            &full_url,
                            up.status.as_u16(),
                            up.headers.clone(),
                            orig_res_body_text.clone(),
                            DEFAULT_BREAKPOINT_TIMEOUT,
                        )
                        .await
                    {
                        if res.action.eq_ignore_ascii_case("abort") {
                            let duration_ms = started.elapsed().as_millis() as u64;
                            state.store.insert(NewFlow {
                                uid,
                                method: method.to_string(),
                                scheme: scheme.to_string(),
                                host,
                                port,
                                path: path_and_query,
                                url: full_url,
                                protocol: version_str,
                                status: StatusCode::BAD_GATEWAY.as_u16(),
                                remote_addr: up.remote_addr,
                                req_headers,
                                res_headers: up.headers,
                                req_body: req_body_bytes.to_vec(),
                                res_body: Vec::new(),
                                req_size,
                                res_size: 0,
                                duration_ms,
                                timestamp_ms,
                                error: Some("Aborted by SkyNet breakpoint".to_string()),
                                rewritten,
                                matched_rule: matched_rule_name,
                            });
                            return error_response(
                                StatusCode::BAD_GATEWAY,
                                "Aborted by SkyNet breakpoint",
                            );
                        }
                        if let Some(st) = res.status {
                            if (100..600).contains(&st) {
                                up.status = StatusCode::from_u16(st).unwrap_or(up.status);
                            }
                        }
                        if let Some(new_headers) = res.headers {
                            up.headers = new_headers;
                        }
                        if let Some(new_body) = res.body_text {
                            if new_body != orig_res_body_text {
                                res_body = Bytes::from(new_body.into_bytes());
                                up.headers
                                    .retain(|(k, _)| !k.eq_ignore_ascii_case("content-encoding"));
                            }
                        }
                    }
                }

                if should_record {
                    state.store.insert(NewFlow {
                        uid,
                        method: method.to_string(),
                        scheme: scheme.to_string(),
                        host: host.clone(),
                        port,
                        path: path_and_query,
                        url: full_url,
                        protocol: version_str,
                        status: up.status.as_u16(),
                        remote_addr: up.remote_addr,
                        req_headers,
                        res_headers: up.headers.clone(),
                        req_body: req_body_bytes.to_vec(),
                        res_body: res_body.to_vec(),
                        req_size,
                        res_size: res_body.len(),
                        duration_ms: up.started.elapsed().as_millis() as u64,
                        timestamp_ms,
                        error: None,
                        rewritten,
                        matched_rule: matched_rule_name,
                    });
                }

                return build_http_response(up.status, &up.headers, res_body);
            }

            // Streaming forwarding: immediately relay frames to client without waiting for EOF.
            let is_sse = find_header(&up.headers, "content-type")
                .map(|ct| ct.to_ascii_lowercase().contains("text/event-stream"))
                .unwrap_or(false);
            let effective_protocol = if is_sse {
                "SSE".to_string()
            } else {
                version_str
            };

            let sse_flow_id = if should_record && is_sse {
                Some(state.store.insert(NewFlow {
                    uid,
                    method: method.to_string(),
                    scheme: scheme.to_string(),
                    host: host.clone(),
                    port,
                    path: path_and_query.clone(),
                    url: full_url.clone(),
                    protocol: effective_protocol.clone(),
                    status: up.status.as_u16(),
                    remote_addr: up.remote_addr.clone(),
                    req_headers: req_headers.clone(),
                    res_headers: up.headers.clone(),
                    req_body: req_body_bytes.to_vec(),
                    res_body: Vec::new(),
                    req_size,
                    res_size: 0,
                    duration_ms: up.started.elapsed().as_millis() as u64,
                    timestamp_ms,
                    error: None,
                    rewritten,
                    matched_rule: matched_rule_name.clone(),
                }))
            } else {
                None
            };

            let (tx, rx) = mpsc::channel::<Result<Frame<Bytes>, hyper::Error>>(32);
            let status = up.status;
            let res_headers_for_client = up.headers.clone();
            let state_bg = Arc::clone(state);
            let scheme_bg = scheme.to_string();

            tokio::spawn(async move {
                let mut captured = Vec::new();
                let mut total_res_size = 0usize;
                let mut incoming = up.body;

                while let Some(frame_res) = incoming.frame().await {
                    match frame_res {
                        Ok(frame) => {
                            if let Some(data) = frame.data_ref() {
                                total_res_size += data.len();
                                if captured.len() < MAX_BODY_BYTES {
                                    let remain = MAX_BODY_BYTES - captured.len();
                                    let take = data.len().min(remain);
                                    captured.extend_from_slice(&data[..take]);
                                }
                                if let Some(fid) = sse_flow_id {
                                    state_bg.store.update_response_body(
                                        fid,
                                        &captured,
                                        total_res_size,
                                        up.started.elapsed().as_millis() as u64,
                                    );
                                }
                            }
                            if tx.send(Ok(frame)).await.is_err() {
                                break;
                            }
                        }
                        Err(err) => {
                            let _ = tx.send(Err(err)).await;
                            break;
                        }
                    }
                }

                let duration_ms = up.started.elapsed().as_millis() as u64;
                if let Some(fid) = sse_flow_id {
                    state_bg
                        .store
                        .update_response_body(fid, &captured, total_res_size, duration_ms);
                } else if should_record {
                    state_bg.store.insert(NewFlow {
                        uid,
                        method: method.to_string(),
                        scheme: scheme_bg,
                        host,
                        port,
                        path: path_and_query,
                        url: full_url,
                        protocol: effective_protocol,
                        status: status.as_u16(),
                        remote_addr: up.remote_addr,
                        req_headers,
                        res_headers: up.headers,
                        req_body: req_body_bytes.to_vec(),
                        res_body: captured,
                        req_size,
                        res_size: total_res_size,
                        duration_ms,
                        timestamp_ms,
                        error: None,
                        rewritten,
                        matched_rule: matched_rule_name,
                    });
                }
            });

            build_streaming_http_response(status, &res_headers_for_client, ChannelBody { rx })
        }
        Err(err) => {
            let err_msg = format!("{err:#}");
            let duration_ms = started.elapsed().as_millis() as u64;
            if should_record {
                state.store.insert(NewFlow {
                    uid,
                    method: method.to_string(),
                    scheme: scheme.to_string(),
                    host,
                    port,
                    path: path_and_query,
                    url: full_url,
                    protocol: version_str,
                    status: 0,
                    remote_addr: fallback_addr.map(|a| a.to_string()).unwrap_or_default(),
                    req_headers,
                    res_headers: Vec::new(),
                    req_body: req_body_bytes.to_vec(),
                    res_body: Vec::new(),
                    req_size,
                    res_size: 0,
                    duration_ms,
                    timestamp_ms,
                    error: Some(err_msg.clone()),
                    rewritten,
                    matched_rule: matched_rule_name,
                });
            }
            error_response(StatusCode::BAD_GATEWAY, &format!("Upstream error: {err_msg}"))
        }
    }
}

fn build_http_response(
    status: StatusCode,
    headers: &[(String, String)],
    body: Bytes,
) -> Response<ProxyBody> {
    let mut builder = Response::builder().status(status);
    for (k, v) in headers {
        if is_hop_by_hop(k) || k.eq_ignore_ascii_case("content-length") {
            continue;
        }
        if let (Ok(name), Ok(val)) = (
            HeaderName::from_bytes(k.as_bytes()),
            HeaderValue::from_str(v),
        ) {
            builder = builder.header(name, val);
        }
    }
    builder = builder.header(http::header::CONTENT_LENGTH, body.len().to_string());
    builder
        .body(full_proxy_body(body))
        .unwrap_or_else(|_| error_response(StatusCode::INTERNAL_SERVER_ERROR, "Response build error"))
}

fn build_streaming_http_response(
    status: StatusCode,
    headers: &[(String, String)],
    body: ChannelBody,
) -> Response<ProxyBody> {
    let mut builder = Response::builder().status(status);
    for (k, v) in headers {
        if is_hop_by_hop(k) {
            continue;
        }
        if let (Ok(name), Ok(val)) = (
            HeaderName::from_bytes(k.as_bytes()),
            HeaderValue::from_str(v),
        ) {
            builder = builder.header(name, val);
        }
    }
    builder
        .body(body.boxed())
        .unwrap_or_else(|_| error_response(StatusCode::INTERNAL_SERVER_ERROR, "Response build error"))
}

fn is_websocket_upgrade(headers: &HeaderMap) -> bool {
    headers
        .get(http::header::UPGRADE)
        .and_then(|v| v.to_str().ok())
        .map(|v| v.to_ascii_lowercase().contains("websocket"))
        .unwrap_or(false)
}

#[allow(clippy::too_many_arguments)]
async fn handle_websocket_upgrade(
    req: Request<Incoming>,
    scheme: &str,
    host: &str,
    port: u16,
    path_and_query: &str,
    full_url: &str,
    fallback_addr: Option<SocketAddr>,
    uid: Option<u32>,
    should_record: bool,
    timestamp_ms: i64,
    started: Instant,
    state: &Arc<AppState>,
) -> Response<ProxyBody> {
    let method = req.method().clone();
    let req_headers: Vec<(String, String)> = req
        .headers()
        .iter()
        .map(|(k, v)| (k.as_str().to_string(), v.to_str().unwrap_or("").to_string()))
        .collect();

    let is_tls = scheme.eq_ignore_ascii_case("https");
    let ws_protocol = if is_tls { "WSS" } else { "WS" };

    // Connect to upstream TCP
    let tcp = match if let Some(addr) = fallback_addr {
        tokio::time::timeout(UPSTREAM_TIMEOUT, TcpStream::connect(addr)).await
    } else {
        tokio::time::timeout(UPSTREAM_TIMEOUT, TcpStream::connect((host, port))).await
    } {
        Ok(Ok(s)) => s,
        Ok(Err(err)) => {
            return error_response(
                StatusCode::BAD_GATEWAY,
                &format!("WebSocket upstream connect failed: {err}"),
            );
        }
        Err(_) => {
            return error_response(
                StatusCode::GATEWAY_TIMEOUT,
                "WebSocket upstream connect timed out",
            );
        }
    };
    let _ = tcp.set_nodelay(true);
    let remote_addr = tcp
        .peer_addr()
        .map(|a| a.to_string())
        .unwrap_or_else(|_| format!("{host}:{port}"));

    if is_tls {
        let server_name = match ServerName::try_from(host.to_string()) {
            Ok(sn) => sn,
            Err(_) => {
                return error_response(
                    StatusCode::BAD_GATEWAY,
                    &format!("Invalid TLS ServerName: {host}"),
                );
            }
        };
        let connector = TlsConnector::from(Arc::clone(&state.upstream_tls));
        let tls_stream = match tokio::time::timeout(UPSTREAM_TIMEOUT, connector.connect(server_name, tcp)).await {
            Ok(Ok(s)) => s,
            Ok(Err(err)) => {
                return error_response(
                    StatusCode::BAD_GATEWAY,
                    &format!("WebSocket upstream TLS handshake failed: {err}"),
                );
            }
            Err(_) => {
                return error_response(
                    StatusCode::GATEWAY_TIMEOUT,
                    "WebSocket upstream TLS handshake timed out",
                );
            }
        };
        complete_websocket_handshake(
            req,
            tls_stream,
            scheme,
            ws_protocol,
            method,
            host,
            port,
            path_and_query,
            full_url,
            remote_addr,
            req_headers,
            uid,
            should_record,
            timestamp_ms,
            started,
            state,
        )
        .await
    } else {
        complete_websocket_handshake(
            req,
            tcp,
            scheme,
            ws_protocol,
            method,
            host,
            port,
            path_and_query,
            full_url,
            remote_addr,
            req_headers,
            uid,
            should_record,
            timestamp_ms,
            started,
            state,
        )
        .await
    }
}

#[allow(clippy::too_many_arguments)]
async fn complete_websocket_handshake<U>(
    req: Request<Incoming>,
    mut upstream: U,
    scheme: &str,
    ws_protocol: &str,
    method: Method,
    host: &str,
    port: u16,
    path_and_query: &str,
    full_url: &str,
    remote_addr: String,
    req_headers: Vec<(String, String)>,
    uid: Option<u32>,
    should_record: bool,
    timestamp_ms: i64,
    started: Instant,
    state: &Arc<AppState>,
) -> Response<ProxyBody>
where
    U: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    // Build raw HTTP/1.1 WebSocket upgrade request
    let mut raw_req = format!("{} {} HTTP/1.1\r\n", method.as_str(), path_and_query);
    let has_host = req_headers
        .iter()
        .any(|(k, _)| k.eq_ignore_ascii_case("host"));
    if !has_host {
        let host_hdr = if (scheme == "http" && port == 80) || (scheme == "https" && port == 443) {
            host.to_string()
        } else {
            format!("{host}:{port}")
        };
        raw_req.push_str(&format!("Host: {host_hdr}\r\n"));
    }
    for (k, v) in &req_headers {
        raw_req.push_str(&format!("{k}: {v}\r\n"));
    }
    raw_req.push_str("\r\n");

    if let Err(err) = upstream.write_all(raw_req.as_bytes()).await {
        return error_response(
            StatusCode::BAD_GATEWAY,
            &format!("WebSocket upstream write failed: {err}"),
        );
    }
    let _ = upstream.flush().await;

    // Read HTTP/1.1 response header block up to \r\n\r\n
    let mut header_buf = Vec::with_capacity(1024);
    let mut chunk = [0u8; 1024];
    let header_end = loop {
        if let Some(pos) = find_header_end(&header_buf) {
            break pos;
        }
        if header_buf.len() > 64 * 1024 {
            return error_response(StatusCode::BAD_GATEWAY, "WebSocket upstream response header too large");
        }
        match tokio::time::timeout(UPSTREAM_TIMEOUT, upstream.read(&mut chunk)).await {
            Ok(Ok(0)) => {
                return error_response(StatusCode::BAD_GATEWAY, "WebSocket upstream closed before handshake response");
            }
            Ok(Ok(n)) => header_buf.extend_from_slice(&chunk[..n]),
            Ok(Err(err)) => {
                return error_response(
                    StatusCode::BAD_GATEWAY,
                    &format!("WebSocket upstream read failed: {err}"),
                );
            }
            Err(_) => {
                return error_response(
                    StatusCode::GATEWAY_TIMEOUT,
                    "WebSocket upstream handshake timed out",
                );
            }
        }
    };

    let leftover = header_buf[header_end..].to_vec();
    let header_str = String::from_utf8_lossy(&header_buf[..header_end]);
    let mut lines = header_str.split("\r\n");
    let status_line = lines.next().unwrap_or("");
    let status_code = status_line
        .split_whitespace()
        .nth(1)
        .and_then(|s| s.parse::<u16>().ok())
        .unwrap_or(502);
    let status = StatusCode::from_u16(status_code).unwrap_or(StatusCode::BAD_GATEWAY);

    let mut res_headers = Vec::new();
    for line in lines {
        if line.is_empty() {
            continue;
        }
        if let Some((k, v)) = line.split_once(':') {
            res_headers.push((k.trim().to_string(), v.trim().to_string()));
        }
    }

    let duration_ms = started.elapsed().as_millis() as u64;

    if status == StatusCode::SWITCHING_PROTOCOLS {
        let flow_id = if should_record {
            Some(state.store.insert(NewFlow {
                uid,
                method: method.to_string(),
                scheme: scheme.to_string(),
                host: host.to_string(),
                port,
                path: path_and_query.to_string(),
                url: full_url.to_string(),
                protocol: ws_protocol.to_string(),
                status: 101,
                remote_addr,
                req_headers,
                res_headers: res_headers.clone(),
                req_body: Vec::new(),
                res_body: Vec::new(),
                req_size: 0,
                res_size: 0,
                duration_ms,
                timestamp_ms,
                error: None,
                rewritten: false,
                matched_rule: None,
            }))
        } else {
            None
        };

        let on_upgrade = hyper::upgrade::on(req);
        let state_clone = Arc::clone(state);
        tokio::spawn(async move {
            match on_upgrade.await {
                Ok(upgraded) => {
                    let client_io = TokioIo::new(upgraded);
                    relay_websocket_frames(client_io, upstream, leftover, flow_id, state_clone)
                        .await;
                }
                Err(err) => {
                    tracing::warn!("WebSocket client upgrade failed: {err}");
                }
            }
        });

        let mut builder = Response::builder().status(StatusCode::SWITCHING_PROTOCOLS);
        for (k, v) in &res_headers {
            if let (Ok(name), Ok(val)) = (
                HeaderName::from_bytes(k.as_bytes()),
                HeaderValue::from_str(v),
            ) {
                builder = builder.header(name, val);
            }
        }
        builder
            .body(full_proxy_body(Bytes::new()))
            .unwrap_or_else(|_| error_response(StatusCode::INTERNAL_SERVER_ERROR, "WS 101 build error"))
    } else {
        if should_record {
            state.store.insert(NewFlow {
                uid,
                method: method.to_string(),
                scheme: scheme.to_string(),
                host: host.to_string(),
                port,
                path: path_and_query.to_string(),
                url: full_url.to_string(),
                protocol: ws_protocol.to_string(),
                status: status.as_u16(),
                remote_addr,
                req_headers,
                res_headers: res_headers.clone(),
                req_body: Vec::new(),
                res_body: leftover.clone(),
                req_size: 0,
                res_size: leftover.len(),
                duration_ms,
                timestamp_ms,
                error: None,
                rewritten: false,
                matched_rule: None,
            });
        }
        build_http_response(status, &res_headers, Bytes::from(leftover))
    }
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4)
        .position(|w| w == b"\r\n\r\n")
        .map(|pos| pos + 4)
}

async fn relay_websocket_frames<C, U>(
    client: C,
    upstream: U,
    leftover_from_upstream: Vec<u8>,
    flow_id: Option<u64>,
    state: Arc<AppState>,
) where
    C: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    U: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let (mut client_rx, mut client_tx) = tokio::io::split(client);
    let (mut upstream_rx, mut upstream_tx) = tokio::io::split(upstream);

    let state_c2s = Arc::clone(&state);
    let c2s = async move {
        let mut parser = WsFrameParser::new("send");
        let mut buf = [0u8; 8192];
        loop {
            match client_rx.read(&mut buf).await {
                Ok(0) => {
                    let _ = upstream_tx.shutdown().await;
                    break;
                }
                Ok(n) => {
                    if upstream_tx.write_all(&buf[..n]).await.is_err() {
                        break;
                    }
                    if let Some(fid) = flow_id {
                        for frame in parser.feed(&buf[..n]) {
                            state_c2s.store.append_ws_frame(fid, frame);
                        }
                    }
                }
                Err(_) => break,
            }
        }
    };

    let state_s2c = Arc::clone(&state);
    let s2c = async move {
        let mut parser = WsFrameParser::new("recv");
        if !leftover_from_upstream.is_empty() {
            if client_tx.write_all(&leftover_from_upstream).await.is_err() {
                return;
            }
            if let Some(fid) = flow_id {
                for frame in parser.feed(&leftover_from_upstream) {
                    state_s2c.store.append_ws_frame(fid, frame);
                }
            }
        }
        let mut buf = [0u8; 8192];
        loop {
            match upstream_rx.read(&mut buf).await {
                Ok(0) => {
                    let _ = client_tx.shutdown().await;
                    break;
                }
                Ok(n) => {
                    if client_tx.write_all(&buf[..n]).await.is_err() {
                        break;
                    }
                    if let Some(fid) = flow_id {
                        for frame in parser.feed(&buf[..n]) {
                            state_s2c.store.append_ws_frame(fid, frame);
                        }
                    }
                }
                Err(_) => break,
            }
        }
    };

    tokio::join!(c2s, s2c);
}

/// Incremental RFC 6455 WebSocket frame parser that handles masked & unmasked frames
/// and caps per-frame preview memory to `MAX_WS_FRAME_PREVIEW_BYTES`.
pub struct WsFrameParser {
    direction: &'static str,
    buf: Vec<u8>,
    skip_remaining: usize,
}

impl WsFrameParser {
    pub fn new(direction: &'static str) -> Self {
        Self {
            direction,
            buf: Vec::new(),
            skip_remaining: 0,
        }
    }

    pub fn feed(&mut self, mut data: &[u8]) -> Vec<WsFrame> {
        let mut out = Vec::new();
        if self.skip_remaining > 0 {
            let to_skip = self.skip_remaining.min(data.len());
            self.skip_remaining -= to_skip;
            data = &data[to_skip..];
        }
        if !data.is_empty() {
            self.buf.extend_from_slice(data);
        }

        loop {
            if self.buf.len() < 2 {
                break;
            }
            let b0 = self.buf[0];
            let b1 = self.buf[1];
            let opcode_num = b0 & 0x0F;
            let masked = (b1 & 0x80) != 0;
            let len7 = b1 & 0x7F;

            let mut header_len = 2usize;
            let payload_len: usize = if len7 < 126 {
                len7 as usize
            } else if len7 == 126 {
                if self.buf.len() < 4 {
                    break;
                }
                header_len += 2;
                u16::from_be_bytes([self.buf[2], self.buf[3]]) as usize
            } else {
                if self.buf.len() < 10 {
                    break;
                }
                header_len += 8;
                u64::from_be_bytes([
                    self.buf[2],
                    self.buf[3],
                    self.buf[4],
                    self.buf[5],
                    self.buf[6],
                    self.buf[7],
                    self.buf[8],
                    self.buf[9],
                ]) as usize
            };

            let mask_key: Option<[u8; 4]> = if masked {
                if self.buf.len() < header_len + 4 {
                    break;
                }
                let key = [
                    self.buf[header_len],
                    self.buf[header_len + 1],
                    self.buf[header_len + 2],
                    self.buf[header_len + 3],
                ];
                header_len += 4;
                Some(key)
            } else {
                None
            };

            // If payload exceeds our preview cap, emit once we have MAX_WS_FRAME_PREVIEW_BYTES
            // and skip the remaining bytes of this oversized frame without buffering them.
            let capture_len = payload_len.min(MAX_WS_FRAME_PREVIEW_BYTES);
            if self.buf.len() < header_len + capture_len {
                break;
            }

            let mut payload = self.buf[header_len..header_len + capture_len].to_vec();
            if let Some(mask) = mask_key {
                for (i, byte) in payload.iter_mut().enumerate() {
                    *byte ^= mask[i % 4];
                }
            }

            let opcode = match opcode_num {
                0x0 => "continuation".to_string(),
                0x1 => "text".to_string(),
                0x2 => "binary".to_string(),
                0x8 => "close".to_string(),
                0x9 => "ping".to_string(),
                0xA => "pong".to_string(),
                other => format!("opcode_{other}"),
            };

            let payload_text = format_ws_payload(opcode_num, &payload, payload_len);
            out.push(WsFrame {
                id: 0,
                direction: self.direction.to_string(),
                opcode,
                payload_text,
                size: payload_len,
                timestamp_ms: now_timestamp_ms(),
            });

            let total_frame_bytes = header_len.saturating_add(payload_len);
            if self.buf.len() >= total_frame_bytes {
                self.buf.drain(..total_frame_bytes);
            } else {
                let already_have = self.buf.len();
                self.buf.clear();
                self.skip_remaining = total_frame_bytes - already_have;
                break;
            }
        }

        out
    }
}

fn format_ws_payload(opcode_num: u8, payload: &[u8], total_len: usize) -> String {
    match opcode_num {
        0x1 | 0x0 | 0x9 | 0xA => {
            let mut s = String::from_utf8_lossy(payload).into_owned();
            if total_len > payload.len() {
                s.push_str(&format!(" ... [truncated, total {total_len} bytes]"));
            }
            s
        }
        0x8 => {
            if payload.len() >= 2 {
                let code = u16::from_be_bytes([payload[0], payload[1]]);
                let reason = String::from_utf8_lossy(&payload[2..]);
                if reason.is_empty() {
                    format!("close({code})")
                } else {
                    format!("close({code}): {reason}")
                }
            } else {
                "close".to_string()
            }
        }
        _ => {
            let preview_hex: String = payload
                .iter()
                .take(64)
                .map(|b| format!("{b:02x}"))
                .collect::<Vec<_>>()
                .join(" ");
            if total_len > 64 {
                format!("[binary {total_len} bytes] {preview_hex} ...")
            } else {
                format!("[binary {total_len} bytes] {preview_hex}")
            }
        }
    }
}

/// Shared outbound HTTP/1.1 & HTTP/2 streaming client: returns immediately once response headers arrive.
#[allow(clippy::too_many_arguments)]
pub async fn send_upstream_streaming(
    tls_cfg: Arc<rustls::ClientConfig>,
    scheme: &str,
    host: &str,
    port: u16,
    fallback_addr: Option<SocketAddr>,
    method: Method,
    path_and_query: &str,
    headers: &[(String, String)],
    body: Bytes,
) -> Result<UpstreamStream> {
    let started = Instant::now();

    let tcp = if let Some(addr) = fallback_addr {
        tokio::time::timeout(UPSTREAM_TIMEOUT, TcpStream::connect(addr))
            .await
            .context("upstream TCP connect timed out")??
    } else {
        tokio::time::timeout(UPSTREAM_TIMEOUT, TcpStream::connect((host, port)))
            .await
            .context("upstream TCP connect timed out")??
    };
    let _ = tcp.set_nodelay(true);
    let remote_addr = tcp
        .peer_addr()
        .map(|a| a.to_string())
        .unwrap_or_else(|_| format!("{host}:{port}"));

    let resp = if scheme.eq_ignore_ascii_case("https") {
        let server_name = ServerName::try_from(host.to_string())
            .map_err(|_| anyhow!("invalid TLS ServerName: {host}"))?;
        let connector = TlsConnector::from(tls_cfg);
        let tls_stream = tokio::time::timeout(UPSTREAM_TIMEOUT, connector.connect(server_name, tcp))
            .await
            .context("upstream TLS handshake timed out")??;
        let is_h2 = tls_stream.get_ref().1.alpn_protocol() == Some(b"h2");
        if is_h2 {
            let h2_req = build_upstream_request(
                scheme,
                host,
                port,
                method,
                path_and_query,
                headers,
                body,
                true,
            )?;
            execute_http2_exchange(tls_stream, h2_req).await?
        } else {
            let h1_req = build_upstream_request(
                scheme,
                host,
                port,
                method,
                path_and_query,
                headers,
                body,
                false,
            )?;
            execute_http1_exchange(tls_stream, h1_req).await?
        }
    } else {
        let h1_req = build_upstream_request(
            scheme,
            host,
            port,
            method,
            path_and_query,
            headers,
            body,
            false,
        )?;
        execute_http1_exchange(tcp, h1_req).await?
    };

    let status = resp.status();
    let res_headers = headers_to_vec(resp.headers());

    Ok(UpstreamStream {
        status,
        headers: res_headers,
        body: resp.into_body(),
        remote_addr,
        started,
    })
}

/// Shared outbound buffered HTTP/1.1 & HTTP/2 client used by `/api/replay`.
#[allow(clippy::too_many_arguments)]
pub async fn send_upstream_request(
    tls_cfg: Arc<rustls::ClientConfig>,
    scheme: &str,
    host: &str,
    port: u16,
    fallback_addr: Option<SocketAddr>,
    method: Method,
    path_and_query: &str,
    headers: &[(String, String)],
    body: Bytes,
) -> Result<UpstreamResponse> {
    let up = send_upstream_streaming(
        tls_cfg,
        scheme,
        host,
        port,
        fallback_addr,
        method,
        path_and_query,
        headers,
        body,
    )
    .await?;

    let res_body = tokio::time::timeout(UPSTREAM_TIMEOUT, up.body.collect())
        .await
        .context("timed out reading upstream response body")??
        .to_bytes();

    Ok(UpstreamResponse {
        status: up.status,
        headers: up.headers,
        body: res_body,
        remote_addr: up.remote_addr,
        duration_ms: up.started.elapsed().as_millis() as u64,
    })
}

#[allow(clippy::too_many_arguments)]
fn build_upstream_request(
    scheme: &str,
    host: &str,
    port: u16,
    method: Method,
    path_and_query: &str,
    headers: &[(String, String)],
    body: Bytes,
    is_h2: bool,
) -> Result<Request<Full<Bytes>>> {
    let uri: Uri = if is_h2 {
        build_full_url(scheme, host, port, path_and_query)
            .parse()
            .with_context(|| format!("invalid HTTP/2 upstream URI for {host}:{port}{path_and_query}"))?
    } else {
        path_and_query
            .parse()
            .with_context(|| format!("invalid request path: {path_and_query}"))?
    };

    let mut req_builder = Request::builder().method(method).uri(uri);
    if is_h2 {
        req_builder = req_builder.version(http::Version::HTTP_2);
    }

    let mut has_host = false;
    for (k, v) in headers {
        if is_hop_by_hop(k) || k.eq_ignore_ascii_case("content-length") {
            continue;
        }
        if is_h2 && k.eq_ignore_ascii_case("host") {
            // HTTP/2 uses :authority from URI instead of Host header
            continue;
        }
        if k.eq_ignore_ascii_case("host") {
            has_host = true;
        }
        if let (Ok(name), Ok(val)) = (
            HeaderName::from_bytes(k.as_bytes()),
            HeaderValue::from_str(v),
        ) {
            req_builder = req_builder.header(name, val);
        }
    }

    if !is_h2 && !has_host {
        let host_header = if (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
        {
            host.to_string()
        } else {
            format!("{host}:{port}")
        };
        req_builder = req_builder.header(http::header::HOST, host_header);
    }

    if !body.is_empty() {
        req_builder = req_builder.header(http::header::CONTENT_LENGTH, body.len().to_string());
    }
    if !is_h2 {
        req_builder = req_builder.header(http::header::CONNECTION, "close");
    }

    req_builder
        .body(Full::new(body))
        .context("failed to build upstream HTTP request")
}

async fn execute_http2_exchange<S>(
    io: S,
    req: Request<Full<Bytes>>,
) -> Result<Response<Incoming>>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let (mut sender, conn) =
        hyper::client::conn::http2::handshake(hyper_util::rt::TokioExecutor::new(), TokioIo::new(io))
            .await
            .context("upstream HTTP/2 handshake failed")?;

    tokio::spawn(async move {
        if let Err(err) = conn.await {
            tracing::debug!("upstream HTTP/2 connection driver closed: {err}");
        }
    });

    let resp = tokio::time::timeout(UPSTREAM_TIMEOUT, sender.send_request(req))
        .await
        .context("upstream HTTP/2 request timed out")??;
    Ok(resp)
}

async fn execute_http1_exchange<S>(
    io: S,
    req: Request<Full<Bytes>>,
) -> Result<Response<Incoming>>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let (mut sender, conn) = hyper::client::conn::http1::handshake(TokioIo::new(io))
        .await
        .context("upstream HTTP/1.1 handshake failed")?;

    tokio::spawn(async move {
        if let Err(err) = conn.await {
            tracing::debug!("upstream HTTP/1.1 connection driver closed: {err}");
        }
    });

    let resp = tokio::time::timeout(UPSTREAM_TIMEOUT, sender.send_request(req))
        .await
        .context("upstream HTTP request timed out")??;
    Ok(resp)
}

async fn tcp_passthrough(mut client: TcpStream, orig_dst: SocketAddr) -> Result<()> {
    let mut upstream = TcpStream::connect(orig_dst).await?;
    let _ = upstream.set_nodelay(true);
    let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
    Ok(())
}

fn headers_to_vec(map: &HeaderMap) -> Vec<(String, String)> {
    map.iter()
        .map(|(k, v)| (k.as_str().to_string(), v.to_str().unwrap_or("").to_string()))
        .collect()
}

fn is_hop_by_hop(name: &str) -> bool {
    name.eq_ignore_ascii_case("connection")
        || name.eq_ignore_ascii_case("proxy-connection")
        || name.eq_ignore_ascii_case("keep-alive")
        || name.eq_ignore_ascii_case("transfer-encoding")
        || name.eq_ignore_ascii_case("upgrade")
        || name.eq_ignore_ascii_case("te")
        || name.eq_ignore_ascii_case("trailer")
        || name.eq_ignore_ascii_case("proxy-authenticate")
        || name.eq_ignore_ascii_case("proxy-authorization")
}

fn error_response(status: StatusCode, msg: &str) -> Response<ProxyBody> {
    Response::builder()
        .status(status)
        .header(http::header::CONTENT_TYPE, "text/plain; charset=utf-8")
        .body(full_proxy_body(Bytes::from(msg.to_string())))
        .unwrap()
}

fn build_full_url(scheme: &str, host: &str, port: u16, path_and_query: &str) -> String {
    let formatted_host = if host.contains(':') && !host.starts_with('[') {
        format!("[{host}]")
    } else {
        host.to_string()
    };
    let is_default = (scheme == "http" && port == 80) || (scheme == "https" && port == 443);
    if is_default {
        format!("{scheme}://{formatted_host}{path_and_query}")
    } else {
        format!("{scheme}://{formatted_host}:{port}{path_and_query}")
    }
}

async fn bind_dual_stack_proxy(port: u16) -> Result<(TcpListener, SocketAddr)> {
    #[cfg(unix)]
    {
        use std::os::unix::io::AsRawFd;
        if let Ok(socket) = tokio::net::TcpSocket::new_v6() {
            let _ = socket.set_reuseaddr(true);
            let v6only: libc::c_int = 0;
            unsafe {
                libc::setsockopt(
                    socket.as_raw_fd(),
                    libc::IPPROTO_IPV6,
                    libc::IPV6_V6ONLY,
                    (&v6only as *const libc::c_int).cast(),
                    std::mem::size_of::<libc::c_int>() as libc::socklen_t,
                );
            }
            let v6_addr = SocketAddr::from(([0u16; 8], port));
            if socket.bind(v6_addr).is_ok() {
                if let Ok(listener) = socket.listen(1024) {
                    let local = listener.local_addr().unwrap_or(v6_addr);
                    return Ok((listener, local));
                }
            }
        }
    }

    let v4_addr = SocketAddr::from(([0, 0, 0, 0], port));
    let listener = TcpListener::bind(v4_addr)
        .await
        .with_context(|| format!("failed to bind proxy listener on {v4_addr}"))?;
    let local = listener.local_addr().unwrap_or(v4_addr);
    Ok((listener, local))
}

pub fn split_host_port(authority: &str, default_port: u16) -> (String, u16) {
    let trimmed = authority.trim();
    if let Some(rest) = trimmed.strip_prefix('[') {
        if let Some((ip, after)) = rest.split_once(']') {
            let port = after
                .strip_prefix(':')
                .and_then(|p| p.parse::<u16>().ok())
                .unwrap_or(default_port);
            return (ip.to_string(), port);
        }
    }
    match trimmed.rsplit_once(':') {
        Some((h, p)) if !h.contains(':') => (h.to_string(), p.parse().unwrap_or(default_port)),
        _ => (trimmed.to_string(), default_port),
    }
}

fn looks_like_http(buf: &[u8]) -> bool {
    const METHODS: &[&[u8]] = &[
        b"GET ",
        b"POST ",
        b"PUT ",
        b"DELETE ",
        b"HEAD ",
        b"OPTIONS ",
        b"PATCH ",
        b"CONNECT ",
        b"TRACE ",
    ];
    METHODS.iter().any(|m| buf.starts_with(m))
}

/// Extract the TLS Server Name Indication (SNI) hostname from a raw TLS ClientHello record.
pub fn extract_sni(data: &[u8]) -> Option<String> {
    // TLS record header: 5 bytes [0x16, 0x03, minor, len_hi, len_lo]
    if data.len() < 5 || data[0] != 0x16 || data[1] != 0x03 {
        return None;
    }
    let record_len = u16::from_be_bytes([data[3], data[4]]) as usize;
    let payload_end = (5 + record_len).min(data.len());
    let mut pos = 5;

    // Handshake header: type=0x01 (ClientHello), 3-byte length
    if pos + 4 > payload_end || data[pos] != 0x01 {
        return None;
    }
    pos += 4;

    // Client version (2) + Random (32)
    if pos + 34 > payload_end {
        return None;
    }
    pos += 34;

    // Session ID
    if pos + 1 > payload_end {
        return None;
    }
    let session_id_len = data[pos] as usize;
    pos += 1 + session_id_len;

    // Cipher Suites
    if pos + 2 > payload_end {
        return None;
    }
    let cipher_suites_len = u16::from_be_bytes([data[pos], data[pos + 1]]) as usize;
    pos += 2 + cipher_suites_len;

    // Compression Methods
    if pos + 1 > payload_end {
        return None;
    }
    let comp_len = data[pos] as usize;
    pos += 1 + comp_len;

    // Extensions length
    if pos + 2 > payload_end {
        return None;
    }
    let ext_total_len = u16::from_be_bytes([data[pos], data[pos + 1]]) as usize;
    pos += 2;
    let ext_end = (pos + ext_total_len).min(payload_end);

    while pos + 4 <= ext_end {
        let ext_type = u16::from_be_bytes([data[pos], data[pos + 1]]);
        let ext_len = u16::from_be_bytes([data[pos + 2], data[pos + 3]]) as usize;
        pos += 4;
        if pos + ext_len > ext_end {
            break;
        }
        if ext_type == 0x0000 {
            // server_name extension
            if ext_len < 5 {
                return None;
            }
            let mut sp = pos + 2; // skip server_name_list length
            let sni_end = pos + ext_len;
            while sp + 3 <= sni_end {
                let name_type = data[sp];
                let name_len = u16::from_be_bytes([data[sp + 1], data[sp + 2]]) as usize;
                sp += 3;
                if sp + name_len > sni_end {
                    break;
                }
                if name_type == 0x00 {
                    return std::str::from_utf8(&data[sp..sp + name_len])
                        .ok()
                        .map(str::to_string);
                }
                sp += name_len;
            }
        }
        pos += ext_len;
    }
    None
}

/// Extract the original destination address of an iptables REDIRECTed socket on Linux/Android.
#[cfg(any(target_os = "linux", target_os = "android"))]
fn get_original_dst(stream: &TcpStream) -> Option<SocketAddr> {
    use std::net::{Ipv4Addr, Ipv6Addr, SocketAddrV4, SocketAddrV6};
    use std::os::unix::io::AsRawFd;

    const SO_ORIGINAL_DST: libc::c_int = 80;
    const IP6T_SO_ORIGINAL_DST: libc::c_int = 80;

    let fd = stream.as_raw_fd();

    // Try IPv4 SO_ORIGINAL_DST first
    unsafe {
        let mut addr: libc::sockaddr_in = std::mem::zeroed();
        let mut len: libc::socklen_t = std::mem::size_of::<libc::sockaddr_in>() as libc::socklen_t;
        let ret = libc::getsockopt(
            fd,
            libc::SOL_IP,
            SO_ORIGINAL_DST,
            (&mut addr as *mut libc::sockaddr_in).cast(),
            &mut len,
        );
        if ret == 0 && addr.sin_family as i32 == libc::AF_INET {
            let ip = Ipv4Addr::from(u32::from_be(addr.sin_addr.s_addr));
            let port = u16::from_be(addr.sin_port);
            return Some(SocketAddr::V4(SocketAddrV4::new(ip, port)));
        }
    }

    // Fallback to IPv6 IP6T_SO_ORIGINAL_DST
    unsafe {
        let mut addr6: libc::sockaddr_in6 = std::mem::zeroed();
        let mut len: libc::socklen_t =
            std::mem::size_of::<libc::sockaddr_in6>() as libc::socklen_t;
        let ret = libc::getsockopt(
            fd,
            libc::IPPROTO_IPV6,
            IP6T_SO_ORIGINAL_DST,
            (&mut addr6 as *mut libc::sockaddr_in6).cast(),
            &mut len,
        );
        if ret == 0 && addr6.sin6_family as i32 == libc::AF_INET6 {
            let ip = Ipv6Addr::from(addr6.sin6_addr.s6_addr);
            let port = u16::from_be(addr6.sin6_port);
            return Some(SocketAddr::V6(SocketAddrV6::new(ip, port, 0, 0)));
        }
    }

    None
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn get_original_dst(_stream: &TcpStream) -> Option<SocketAddr> {
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_extract_sni_from_client_hello() {
        let host = b"api.example.com";
        let mut sni_ext = Vec::new();
        // server_name_list length = 3 + host.len()
        sni_ext.extend_from_slice(&((3 + host.len()) as u16).to_be_bytes());
        sni_ext.push(0x00); // host_name
        sni_ext.extend_from_slice(&(host.len() as u16).to_be_bytes());
        sni_ext.extend_from_slice(host);

        let mut extensions = Vec::new();
        extensions.extend_from_slice(&0x0000u16.to_be_bytes()); // SNI ext type
        extensions.extend_from_slice(&(sni_ext.len() as u16).to_be_bytes());
        extensions.extend_from_slice(&sni_ext);

        let mut body = Vec::new();
        body.extend_from_slice(&[0x03, 0x03]); // TLS 1.2
        body.extend_from_slice(&[0u8; 32]); // random
        body.push(0x00); // session_id len
        body.extend_from_slice(&[0x00, 0x02, 0x13, 0x01]); // 1 cipher suite
        body.extend_from_slice(&[0x01, 0x00]); // 1 compression method
        body.extend_from_slice(&(extensions.len() as u16).to_be_bytes());
        body.extend_from_slice(&extensions);

        let mut handshake = Vec::new();
        handshake.push(0x01); // ClientHello
        let hs_len = body.len();
        handshake.push(((hs_len >> 16) & 0xFF) as u8);
        handshake.push(((hs_len >> 8) & 0xFF) as u8);
        handshake.push((hs_len & 0xFF) as u8);
        handshake.extend_from_slice(&body);

        let mut record = Vec::new();
        record.extend_from_slice(&[0x16, 0x03, 0x01]);
        record.extend_from_slice(&(handshake.len() as u16).to_be_bytes());
        record.extend_from_slice(&handshake);

        assert_eq!(extract_sni(&record), Some("api.example.com".to_string()));
    }

    fn build_ws_frame(opcode: u8, mask: Option<[u8; 4]>, payload: &[u8]) -> Vec<u8> {
        let mut frame = Vec::new();
        frame.push(0x80 | (opcode & 0x0F));
        let mask_bit = if mask.is_some() { 0x80 } else { 0x00 };
        if payload.len() < 126 {
            frame.push(mask_bit | (payload.len() as u8));
        } else if payload.len() <= u16::MAX as usize {
            frame.push(mask_bit | 126);
            frame.extend_from_slice(&(payload.len() as u16).to_be_bytes());
        } else {
            frame.push(mask_bit | 127);
            frame.extend_from_slice(&(payload.len() as u64).to_be_bytes());
        }
        if let Some(m) = mask {
            frame.extend_from_slice(&m);
            for (i, &b) in payload.iter().enumerate() {
                frame.push(b ^ m[i % 4]);
            }
        } else {
            frame.extend_from_slice(payload);
        }
        frame
    }

    #[test]
    fn test_ws_frame_parser_masked_unmasked_and_binary() {
        // 1. Masked client-to-server text frame, split across two feeds
        let masked_text = build_ws_frame(0x1, Some([0x37, 0xfa, 0x21, 0x3d]), b"{\"type\":\"ping\"}");
        let mut c2s = WsFrameParser::new("send");
        let part1 = c2s.feed(&masked_text[..5]);
        assert!(part1.is_empty());
        let part2 = c2s.feed(&masked_text[5..]);
        assert_eq!(part2.len(), 1);
        assert_eq!(part2[0].direction, "send");
        assert_eq!(part2[0].opcode, "text");
        assert_eq!(part2[0].payload_text, "{\"type\":\"ping\"}");
        assert_eq!(part2[0].size, 15);

        // 2. Unmasked server-to-client extended-length text + binary frames coalesced
        let long_msg = "A".repeat(200);
        let mut combined = build_ws_frame(0x1, None, long_msg.as_bytes());
        combined.extend_from_slice(&build_ws_frame(0x2, None, &[0xDE, 0xAD, 0xBE, 0xEF]));
        combined.extend_from_slice(&build_ws_frame(0x8, None, &[0x03, 0xE8, b'b', b'y', b'e']));

        let mut s2c = WsFrameParser::new("recv");
        let frames = s2c.feed(&combined);
        assert_eq!(frames.len(), 3);
        assert_eq!(frames[0].opcode, "text");
        assert_eq!(frames[0].size, 200);
        assert_eq!(frames[0].payload_text, long_msg);

        assert_eq!(frames[1].opcode, "binary");
        assert_eq!(frames[1].size, 4);
        assert!(frames[1].payload_text.contains("de ad be ef"));

        assert_eq!(frames[2].opcode, "close");
        assert_eq!(frames[2].payload_text, "close(1000): bye");
    }

    #[tokio::test]
    async fn test_http2_mitm_server_records_h2_flow() {
        use crate::ca::CaManager;
        use crate::iptables::IptablesManager;
        use crate::store::FlowFilter;

        // Start a tiny local HTTP upstream
        let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_addr = mock_listener.local_addr().unwrap();
        tokio::spawn(async move {
            if let Ok((mut sock, _)) = mock_listener.accept().await {
                let mut buf = [0u8; 2048];
                let _ = sock.read(&mut buf).await;
                let body = r#"{"h2":"ok"}"#;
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
        let ipt = IptablesManager::new(false, 18080, 18081);
        let state = AppState::new(18080, 18081, dir.path(), ca, ipt);
        state.capture.write().unwrap().capturing = true;

        let (client_io, server_io) = tokio::io::duplex(64 * 1024);
        let srv_state = Arc::clone(&state);
        tokio::spawn(async move {
            let _ = serve_mitm_http(
                server_io,
                "http".to_string(),
                "127.0.0.1".to_string(),
                mock_addr.port(),
                Some(mock_addr),
                Some(10234),
                srv_state,
            )
            .await;
        });

        let (mut sender, conn) = hyper::client::conn::http2::handshake(
            hyper_util::rt::TokioExecutor::new(),
            TokioIo::new(client_io),
        )
        .await
        .unwrap();
        tokio::spawn(async move {
            let _ = conn.await;
        });

        let req = Request::builder()
            .method(Method::GET)
            .uri(format!("http://127.0.0.1:{}/h2-test", mock_addr.port()))
            .version(http::Version::HTTP_2)
            .body(Full::new(Bytes::new()))
            .unwrap();

        let resp = sender.send_request(req).await.unwrap();
        assert_eq!(resp.status(), StatusCode::OK);
        let body = resp.into_body().collect().await.unwrap().to_bytes();
        assert_eq!(&body[..], br#"{"h2":"ok"}"#);

        let (flows, total) = state.store.query(&FlowFilter {
            limit: 10,
            ..Default::default()
        });
        assert_eq!(total, 1);
        assert_eq!(flows[0].protocol, "HTTP/2.0");
        assert_eq!(flows[0].path, "/h2-test");
    }

    #[tokio::test]
    async fn test_sse_streaming_forwards_chunks_before_eof() {
        use crate::ca::CaManager;
        use crate::iptables::IptablesManager;
        use crate::store::FlowFilter;

        let (release_tx, release_rx) = tokio::sync::oneshot::channel::<()>();
        let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_addr = mock_listener.local_addr().unwrap();

        tokio::spawn(async move {
            if let Ok((mut sock, _)) = mock_listener.accept().await {
                let mut buf = [0u8; 2048];
                let _ = sock.read(&mut buf).await;
                let head = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n";
                let _ = sock.write_all(head.as_bytes()).await;
                let ev1 = "data: hello\n\n";
                let _ = sock
                    .write_all(format!("{:x}\r\n{}\r\n", ev1.len(), ev1).as_bytes())
                    .await;
                let _ = sock.flush().await;
                // Wait until test confirms client received chunk 1 before sending chunk 2 & EOF
                let _ = release_rx.await;
                let ev2 = "data: world\n\n";
                let _ = sock
                    .write_all(format!("{:x}\r\n{}\r\n0\r\n\r\n", ev2.len(), ev2).as_bytes())
                    .await;
                let _ = sock.flush().await;
            }
        });

        let dir = tempfile::tempdir().unwrap();
        let ca = CaManager::load_or_create(dir.path()).unwrap();
        let ipt = IptablesManager::new(false, 18080, 18081);
        let state = AppState::new(18080, 18081, dir.path(), ca, ipt);
        state.capture.write().unwrap().capturing = true;

        let (client_io, server_io) = tokio::io::duplex(64 * 1024);
        let srv_state = Arc::clone(&state);
        tokio::spawn(async move {
            let _ = serve_mitm_http(
                server_io,
                "http".to_string(),
                "127.0.0.1".to_string(),
                mock_addr.port(),
                Some(mock_addr),
                Some(10234),
                srv_state,
            )
            .await;
        });

        let (mut sender, conn) =
            hyper::client::conn::http1::handshake(TokioIo::new(client_io))
                .await
                .unwrap();
        tokio::spawn(async move {
            let _ = conn.await;
        });

        let req = Request::builder()
            .method(Method::GET)
            .uri("/events")
            .header("host", format!("127.0.0.1:{}", mock_addr.port()))
            .body(Full::new(Bytes::new()))
            .unwrap();

        let resp = tokio::time::timeout(Duration::from_secs(3), sender.send_request(req))
            .await
            .expect("headers must arrive before SSE EOF")
            .unwrap();
        assert_eq!(resp.status(), StatusCode::OK);

        let mut body = resp.into_body();
        let first_frame = tokio::time::timeout(Duration::from_secs(3), body.frame())
            .await
            .expect("first SSE chunk must arrive before upstream EOF")
            .unwrap()
            .unwrap();
        let first_bytes = first_frame.into_data().unwrap();
        assert_eq!(&first_bytes[..], b"data: hello\n\n");

        // Verify flow is already visible in store as SSE while stream is open
        let (flows, total) = state.store.query(&FlowFilter {
            limit: 10,
            ..Default::default()
        });
        assert_eq!(total, 1);
        assert_eq!(flows[0].protocol, "SSE");

        // Now release upstream to send second event & close
        let _ = release_tx.send(());
        let rest = body.collect().await.unwrap().to_bytes();
        assert_eq!(&rest[..], b"data: world\n\n");

        // Wait briefly for background capture task to flush final update
        tokio::time::sleep(Duration::from_millis(50)).await;
        let detail = state.store.get(flows[0].id).unwrap();
        assert_eq!(detail.res_body_text, "data: hello\n\ndata: world\n\n");
    }
}
