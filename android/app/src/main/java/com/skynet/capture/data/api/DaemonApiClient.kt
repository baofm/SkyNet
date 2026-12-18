package com.skynet.capture.data.api

import com.skynet.capture.data.model.AutoBypassResponse
import com.skynet.capture.data.model.BreakpointRule
import com.skynet.capture.data.model.BreakpointRulesResponse
import com.skynet.capture.data.model.CaInfo
import com.skynet.capture.data.model.CaptureStartRequest
import com.skynet.capture.data.model.CaptureStartResponse
import com.skynet.capture.data.model.CaptureStopResponse
import com.skynet.capture.data.model.ClearFlowsResponse
import com.skynet.capture.data.model.ContentTerm
import com.skynet.capture.data.model.CreateBreakpointRuleRequest
import com.skynet.capture.data.model.CreateRewriteRuleRequest
import com.skynet.capture.data.model.FlowDetail
import com.skynet.capture.data.model.FlowRef
import com.skynet.capture.data.model.FlowsResponse
import com.skynet.capture.data.model.HealthResponse
import com.skynet.capture.data.model.ImportHarResponse
import com.skynet.capture.data.model.LoadSessionRequest
import com.skynet.capture.data.model.LoadSessionResponse
import com.skynet.capture.data.model.NetworkConfig
import com.skynet.capture.data.model.OkResponse
import com.skynet.capture.data.model.PendingBreakpointsResponse
import com.skynet.capture.data.model.ReplayRequest
import com.skynet.capture.data.model.ReplayResponse
import com.skynet.capture.data.model.ResolveBreakpointRequest
import com.skynet.capture.data.model.RewriteRule
import com.skynet.capture.data.model.RewriteRulesResponse
import com.skynet.capture.data.model.SaveSessionRequest
import com.skynet.capture.data.model.SessionMeta
import com.skynet.capture.data.model.SessionsResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class DaemonApiClient(
    private val baseUrl: String = DEFAULT_BASE_URL
) {
    companion object {
        const val DEFAULT_BASE_URL = "http://127.0.0.1:18081"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private val json: Json by lazy {
        Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            encodeDefaults = true
        }
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .proxy(java.net.Proxy.NO_PROXY)
            .build()
    }

    suspend fun getHealth(): Result<HealthResponse> = executeGet("/api/health")

    suspend fun getNetworkConfig(): Result<NetworkConfig> = executeGet("/api/network")

    suspend fun updateNetworkConfig(config: NetworkConfig): Result<NetworkConfig> =
        executePut("/api/network", json.encodeToString(config))

    suspend fun getAutoBypassHosts(): Result<AutoBypassResponse> = executeGet("/api/bypass/auto")

    suspend fun clearAutoBypassHosts(): Result<ClearFlowsResponse> = executeDelete("/api/bypass/auto")

    suspend fun startCapture(request: CaptureStartRequest): Result<CaptureStartResponse> =
        executePost("/api/capture/start", json.encodeToString(request))

    suspend fun stopCapture(): Result<CaptureStopResponse> =
        executePost("/api/capture/stop", "{}")

    suspend fun getFlows(
        sinceId: Long = 0L,
        limit: Int = 200,
        query: String = "",
        method: String = "",
        statusGroup: String = "",
        uid: Int? = null,
        bodyQuery: String = "",
        reqBodyQuery: String = "",
        resBodyQuery: String = "",
        headerQuery: String = "",
        reqHeaderQuery: String = "",
        resHeaderQuery: String = ""
    ): Result<FlowsResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val urlBuilder = "$baseUrl/api/flows".toHttpUrl().newBuilder()
                .addQueryParameter("since_id", sinceId.toString())
                .addQueryParameter("limit", limit.toString())
            if (query.isNotBlank()) urlBuilder.addQueryParameter("q", query)
            if (method.isNotBlank()) urlBuilder.addQueryParameter("method", method)
            if (statusGroup.isNotBlank()) urlBuilder.addQueryParameter("status_group", statusGroup)
            if (uid != null && uid >= 0) urlBuilder.addQueryParameter("uid", uid.toString())
            if (bodyQuery.isNotBlank()) urlBuilder.addQueryParameter("body_q", bodyQuery)
            if (reqBodyQuery.isNotBlank()) urlBuilder.addQueryParameter("req_body_q", reqBodyQuery)
            if (resBodyQuery.isNotBlank()) urlBuilder.addQueryParameter("res_body_q", resBodyQuery)
            if (headerQuery.isNotBlank()) urlBuilder.addQueryParameter("header_q", headerQuery)
            if (reqHeaderQuery.isNotBlank()) urlBuilder.addQueryParameter("req_header_q", reqHeaderQuery)
            if (resHeaderQuery.isNotBlank()) urlBuilder.addQueryParameter("res_header_q", resHeaderQuery)

            val req = Request.Builder()
                .url(urlBuilder.build())
                .get()
                .build()
            executeAndDecode<FlowsResponse>(req)
        }
    }

    suspend fun getFlowView(terms: List<ContentTerm>): Result<FlowsResponse> =
        executePost("/api/flows/view", json.encodeToString(terms))

    suspend fun getFlowDetail(id: Long): Result<FlowDetail> =
        executeGet("/api/flows/$id")

    suspend fun clearFlows(): Result<ClearFlowsResponse> =
        executeDelete("/api/flows")

    suspend fun removeFlows(rows: List<FlowRef>): Result<ClearFlowsResponse> =
        executePost("/api/flows/remove", json.encodeToString(rows))

    suspend fun exportHar(rows: List<FlowRef>, redact: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/api/flows/export/har?redact=$redact")
                .post(json.encodeToString(rows).toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: $body")
                }
                body
            }
        }
    }

    suspend fun exportAllHar(redact: Boolean): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/api/flows/export/har?redact=$redact")
                .get()
                .build()
            client.newCall(req).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}: $body")
                }
                body
            }
        }
    }

    suspend fun getCaInfo(): Result<CaInfo> = executeGet("/api/ca/info")

    suspend fun regenerateCa(): Result<CaInfo> = executePost("/api/ca/regenerate", "{}")

    suspend fun replay(request: ReplayRequest): Result<ReplayResponse> =
        executePost("/api/replay", json.encodeToString(request))

    // ---- v1.1 Rewrite / Map Local Rules ----

    suspend fun getRewriteRules(): Result<RewriteRulesResponse> =
        executeGet("/api/rules/rewrite")

    suspend fun createRewriteRule(request: CreateRewriteRuleRequest): Result<RewriteRule> =
        executePost("/api/rules/rewrite", json.encodeToString(request))

    suspend fun toggleRewriteRule(id: Long): Result<RewriteRule> =
        executePost("/api/rules/rewrite/$id/toggle", "{}")

    suspend fun deleteRewriteRule(id: Long): Result<OkResponse> =
        executeDelete("/api/rules/rewrite/$id")

    // ---- v1.1 Breakpoint Rules & Pending ----

    suspend fun getBreakpointRules(): Result<BreakpointRulesResponse> =
        executeGet("/api/breakpoints/rules")

    suspend fun createBreakpointRule(request: CreateBreakpointRuleRequest): Result<BreakpointRule> =
        executePost("/api/breakpoints/rules", json.encodeToString(request))

    suspend fun toggleBreakpointRule(id: Long): Result<BreakpointRule> =
        executePost("/api/breakpoints/rules/$id/toggle", "{}")

    suspend fun deleteBreakpointRule(id: Long): Result<OkResponse> =
        executeDelete("/api/breakpoints/rules/$id")

    suspend fun getPendingBreakpoints(): Result<PendingBreakpointsResponse> =
        executeGet("/api/breakpoints/pending")

    suspend fun resolvePendingBreakpoint(
        id: Long,
        request: ResolveBreakpointRequest
    ): Result<OkResponse> =
        executePost("/api/breakpoints/pending/$id/resolve", json.encodeToString(request))

    suspend fun getSessions(): Result<SessionsResponse> = executeGet("/api/sessions")

    suspend fun saveSession(request: SaveSessionRequest): Result<SessionMeta> =
        executePost("/api/sessions/save", json.encodeToString(request))

    suspend fun updateSession(id: String, request: SaveSessionRequest): Result<SessionMeta> =
        executePut("/api/sessions/$id", json.encodeToString(request))

    suspend fun loadSession(id: String, replace: Boolean = true): Result<LoadSessionResponse> =
        executePost("/api/sessions/$id/load", json.encodeToString(LoadSessionRequest(replace)))

    suspend fun deleteSession(id: String): Result<OkResponse> =
        executeDelete("/api/sessions/$id")

    suspend fun importHar(harJson: String, replace: Boolean = false, saveAs: String? = null): Result<ImportHarResponse> =
        withContext(Dispatchers.IO) {
            runCatching {
                val urlBuilder = "$baseUrl/api/flows/import/har".toHttpUrl().newBuilder()
                    .addQueryParameter("replace", replace.toString())
                if (!saveAs.isNullOrBlank()) urlBuilder.addQueryParameter("save_as", saveAs.trim())
                val req = Request.Builder()
                    .url(urlBuilder.build())
                    .post(harJson.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                executeAndDecode<ImportHarResponse>(req)
            }
        }

    private suspend inline fun <reified T> executeGet(path: String): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$baseUrl$path")
                    .get()
                    .build()
                executeAndDecode<T>(req)
            }
        }

    private suspend inline fun <reified T> executePost(path: String, jsonBody: String): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$baseUrl$path")
                    .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                executeAndDecode<T>(req)
            }
        }

    private suspend inline fun <reified T> executePut(path: String, jsonBody: String): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$baseUrl$path")
                    .put(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                executeAndDecode<T>(req)
            }
        }

    private suspend inline fun <reified T> executeDelete(path: String): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url("$baseUrl$path")
                    .delete()
                    .build()
                executeAndDecode<T>(req)
            }
        }

    private inline fun <reified T> executeAndDecode(request: Request): T {
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}: ${body.take(256)}")
            }
            return json.decodeFromString(body)
        }
    }
}
