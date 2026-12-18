package com.skynet.capture.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
data class HealthResponse(
    val status: String = "unknown",
    val version: String = "",
    val capturing: Boolean = false,
    @SerialName("proxy_port") val proxyPort: Int = 18080,
    @SerialName("api_port") val apiPort: Int = 18081,
    @SerialName("flow_count") val flowCount: Int = 0,
    val mode: String = "whitelist",
    @SerialName("target_uids") val targetUids: List<Int> = emptyList(),
    @SerialName("port_mode") val portMode: String = "standard",
    @SerialName("custom_ports") val customPorts: List<Int> = listOf(80, 443, 8080, 8443),
    @SerialName("pending_breakpoints") val pendingBreakpoints: Int = 0,
    @SerialName("upstream_proxy_enabled") val upstreamProxyEnabled: Boolean = false,
    @SerialName("host_mappings_count") val hostMappingsCount: Int = 0,
    @SerialName("ignore_upstream_tls_errors") val ignoreUpstreamTlsErrors: Boolean = false,
    @SerialName("auto_bypass_count") val autoBypassCount: Int = 0
)

@Serializable
data class UpstreamProxyConfig(
    val enabled: Boolean = false,
    val scheme: String = "http",
    val host: String = "",
    val port: Int = 7890,
    val username: String = "",
    val password: String = ""
)

@Serializable
data class HostMapping(
    val host: String = "",
    val target: String = "",
    val port: Int? = null
)

@Serializable
data class NetworkConfig(
    @SerialName("upstream_proxy") val upstreamProxy: UpstreamProxyConfig? = null,
    @SerialName("host_mappings") val hostMappings: List<HostMapping> = emptyList(),
    @SerialName("ignore_upstream_tls_errors") val ignoreUpstreamTlsErrors: Boolean = false
)

@Serializable
data class AutoBypassResponse(
    val hosts: List<String> = emptyList()
)

@Serializable
data class CaptureStartRequest(
    val mode: String = "whitelist",
    @SerialName("target_uids") val targetUids: List<Int> = emptyList(),
    @SerialName("bypass_hosts") val bypassHosts: List<String> = emptyList(),
    @SerialName("block_quic") val blockQuic: Boolean = true,
    @SerialName("port_mode") val portMode: String = "standard",
    @SerialName("custom_ports") val customPorts: List<Int> = listOf(80, 443, 8080, 8443),
    @SerialName("upstream_proxy") val upstreamProxy: UpstreamProxyConfig? = null,
    @SerialName("host_mappings") val hostMappings: List<HostMapping>? = null,
    @SerialName("ignore_upstream_tls_errors") val ignoreUpstreamTlsErrors: Boolean? = null
)

@Serializable
data class CaptureStartResponse(
    val ok: Boolean = false,
    val capturing: Boolean = false,
    @SerialName("iptables_applied") val iptablesApplied: Boolean = false,
    val message: String = ""
)

@Serializable
data class CaptureStopResponse(
    val ok: Boolean = false,
    val capturing: Boolean = false,
    @SerialName("iptables_cleaned") val iptablesCleaned: Boolean = false,
    val message: String = ""
)

@Serializable
data class FlowSummary(
    val id: Long = 0L,
    val uid: Int = -1,
    val method: String = "",
    val scheme: String = "https",
    val host: String = "",
    val port: Int = 443,
    val path: String = "/",
    val url: String = "",
    val protocol: String = "HTTP/1.1",
    val status: Int = 0,
    @SerialName("content_type") val contentType: String = "",
    @SerialName("req_size") val reqSize: Long = 0L,
    @SerialName("res_size") val resSize: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("timestamp_ms") val timestampMs: Long = 0L,
    val error: String? = null,
    val rewritten: Boolean = false,
    @SerialName("matched_rule") val matchedRule: String? = null,
    @SerialName("ws_frame_count") val wsFrameCount: Int = 0,
    val matches: Set<Int> = emptySet(),
    @SerialName("request_type") val requestType: String? = null,
    @SerialName("response_type") val responseType: String? = null,
    @Transient val marker: String = "",
    @Transient val comment: String = ""
)

@Serializable
data class ContentTerm(val field: String, val pattern: String, val regex: Boolean = false)

@Serializable
data class FlowsResponse(
    val flows: List<FlowSummary> = emptyList(),
    val total: Int = 0
)

@Serializable
data class FlowDetail(
    val id: Long = 0L,
    val uid: Int = -1,
    val method: String = "",
    val scheme: String = "https",
    val host: String = "",
    val port: Int = 443,
    val path: String = "/",
    val url: String = "",
    val protocol: String = "HTTP/1.1",
    val status: Int = 0,
    @SerialName("content_type") val contentType: String = "",
    @SerialName("req_size") val reqSize: Long = 0L,
    @SerialName("res_size") val resSize: Long = 0L,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("timestamp_ms") val timestampMs: Long = 0L,
    @SerialName("remote_addr") val remoteAddr: String = "",
    @SerialName("req_headers") val reqHeaders: List<List<String>> = emptyList(),
    @SerialName("res_headers") val resHeaders: List<List<String>> = emptyList(),
    @SerialName("req_body_base64") val reqBodyBase64: String = "",
    @SerialName("res_body_base64") val resBodyBase64: String = "",
    @SerialName("req_body_text") val reqBodyText: String = "",
    @SerialName("res_body_text") val resBodyText: String = "",
    @SerialName("req_is_binary") val reqIsBinary: Boolean = false,
    @SerialName("res_is_binary") val resIsBinary: Boolean = false,
    @SerialName("req_text_truncated") val reqTextTruncated: Boolean? = null,
    @SerialName("res_text_truncated") val resTextTruncated: Boolean? = null,
    val error: String? = null,
    val rewritten: Boolean = false,
    @SerialName("matched_rule") val matchedRule: String? = null,
    @SerialName("ws_frames") val wsFrames: List<WsFrame> = emptyList()
)

@Serializable
data class WsFrame(
    val id: Long = 0L,
    val direction: String = "send",
    val opcode: String = "text",
    @SerialName("payload_text") val payloadText: String = "",
    val size: Long = 0L,
    @SerialName("timestamp_ms") val timestampMs: Long = 0L
)

@Serializable
data class FlowRef(val id: Long, @SerialName("timestamp_ms") val timestamp: Long) {
    constructor(flow: FlowSummary) : this(flow.id, flow.timestampMs)
}

@Serializable
data class ClearFlowsResponse(
    val ok: Boolean = false,
    val cleared: Int = 0
)

@Serializable
data class CaInfo(
    val exists: Boolean = false,
    @SerialName("cert_path") val certPath: String = "",
    @SerialName("subject_hash_name") val subjectHashName: String = "",
    @SerialName("sha256_fingerprint") val sha256Fingerprint: String = "",
    val subject: String = "",
    @SerialName("not_before") val notBefore: String = "",
    @SerialName("not_after") val notAfter: String = ""
)

@Serializable
data class ReplayRequest(
    val method: String,
    val url: String,
    val headers: List<List<String>> = emptyList(),
    @SerialName("body_base64") val bodyBase64: String = ""
)

@Serializable
data class ReplayResponse(
    val ok: Boolean = false,
    val status: Int = 0,
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("res_headers") val resHeaders: List<List<String>> = emptyList(),
    @SerialName("res_body_text") val resBodyText: String = "",
    @SerialName("res_body_base64") val resBodyBase64: String = "",
    val error: String? = null
)

@Serializable
data class OkResponse(
    val ok: Boolean = false
)

// ---- v1.1 Rewrite / Map Local Rules ----

@Serializable
data class RewriteRule(
    val id: Long = 0L,
    val name: String = "",
    val enabled: Boolean = true,
    @SerialName("url_pattern") val urlPattern: String = "",
    val method: String = "",
    @SerialName("action_type") val actionType: String = "map_local",
    @SerialName("add_req_headers") val addReqHeaders: List<List<String>> = emptyList(),
    @SerialName("add_res_headers") val addResHeaders: List<List<String>> = emptyList(),
    @SerialName("remove_req_headers") val removeReqHeaders: List<String> = emptyList(),
    @SerialName("remove_res_headers") val removeResHeaders: List<String> = emptyList(),
    @SerialName("mock_status") val mockStatus: Int = 200,
    @SerialName("mock_content_type") val mockContentType: String = "application/json",
    @SerialName("mock_body") val mockBody: String = "",
    @SerialName("map_remote_url") val mapRemoteUrl: String = "",
    @SerialName("res_body_replace_from") val resBodyReplaceFrom: String = "",
    @SerialName("res_body_replace_to") val resBodyReplaceTo: String = "",
    @SerialName("delay_ms") val delayMs: Long = 0L
)

@Serializable
data class RewriteRulesResponse(
    val rules: List<RewriteRule> = emptyList()
)

@Serializable
data class CreateRewriteRuleRequest(
    val id: Long? = null,
    val name: String,
    val enabled: Boolean = true,
    @SerialName("url_pattern") val urlPattern: String,
    val method: String = "",
    @SerialName("action_type") val actionType: String = "map_local",
    @SerialName("add_req_headers") val addReqHeaders: List<List<String>> = emptyList(),
    @SerialName("add_res_headers") val addResHeaders: List<List<String>> = emptyList(),
    @SerialName("remove_req_headers") val removeReqHeaders: List<String> = emptyList(),
    @SerialName("remove_res_headers") val removeResHeaders: List<String> = emptyList(),
    @SerialName("mock_status") val mockStatus: Int = 200,
    @SerialName("mock_content_type") val mockContentType: String = "application/json",
    @SerialName("mock_body") val mockBody: String = "",
    @SerialName("map_remote_url") val mapRemoteUrl: String = "",
    @SerialName("res_body_replace_from") val resBodyReplaceFrom: String = "",
    @SerialName("res_body_replace_to") val resBodyReplaceTo: String = "",
    @SerialName("delay_ms") val delayMs: Long = 0L
)

// ---- v1.1 Breakpoint Rules & Pending Breakpoints ----

@Serializable
data class BreakpointRule(
    val id: Long = 0L,
    val name: String = "",
    val enabled: Boolean = true,
    @SerialName("url_pattern") val urlPattern: String = "",
    val method: String = "",
    val phase: String = "request"
)

@Serializable
data class BreakpointRulesResponse(
    val rules: List<BreakpointRule> = emptyList()
)

@Serializable
data class CreateBreakpointRuleRequest(
    val id: Long? = null,
    val name: String,
    val enabled: Boolean = true,
    @SerialName("url_pattern") val urlPattern: String,
    val method: String = "",
    val phase: String = "request"
)

@Serializable
data class PendingBreakpoint(
    val id: Long = 0L,
    val phase: String = "request",
    val method: String = "",
    val url: String = "",
    val status: Int = 0,
    val headers: List<List<String>> = emptyList(),
    @SerialName("body_text") val bodyText: String = "",
    @SerialName("created_at_ms") val createdAtMs: Long = 0L
)

@Serializable
data class PendingBreakpointsResponse(
    val pending: List<PendingBreakpoint> = emptyList()
)

@Serializable
data class ResolveBreakpointRequest(
    val action: String = "continue",
    val status: Int = 200,
    val headers: List<List<String>> = emptyList(),
    @SerialName("body_text") val bodyText: String = ""
)

// ---- v1.2 Sessions & HAR Import ----

@Serializable
data class SessionMeta(
    val id: String = "",
    val name: String = "",
    val note: String = "",
    @SerialName("created_at_ms") val createdAtMs: Long = 0L,
    @SerialName("updated_at_ms") val updatedAtMs: Long = 0L,
    @SerialName("flow_count") val flowCount: Int = 0,
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    val source: String = "capture"
)

@Serializable
data class SessionsResponse(
    val sessions: List<SessionMeta> = emptyList()
)

@Serializable
data class SaveSessionRequest(
    val name: String? = null,
    val note: String? = null
)

@Serializable
data class LoadSessionRequest(
    val replace: Boolean = true
)

@Serializable
data class LoadSessionResponse(
    val ok: Boolean = false,
    val loaded: Int = 0,
    val total: Int = 0,
    val session: SessionMeta? = null
)

@Serializable
data class ImportHarResponse(
    val ok: Boolean = false,
    val imported: Int = 0,
    val total: Int = 0,
    val session: SessionMeta? = null
)
