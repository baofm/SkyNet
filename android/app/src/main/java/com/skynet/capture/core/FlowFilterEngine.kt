package com.skynet.capture.core

import com.skynet.capture.data.model.FlowSummary
import kotlinx.serialization.Serializable

enum class ContentCategory(val label: String) {
    JSON("JSON"),
    HTML_XML("HTML/XML"),
    JS_CSS("JS/CSS"),
    IMAGE("图片"),
    MEDIA("音视频"),
    TEXT("文本"),
    BINARY("二进制"),
    WS("WS")
}

enum class ProtocolFilter(val label: String) {
    ALL("全部协议"),
    HTTPS("HTTPS"),
    HTTP("HTTP"),
    WS("WS/WSS")
}

@Serializable
data class FilterPreset(
    val id: String,
    val name: String,
    val query: String = "",
    val bodyQuery: String = "",
    val reqBodyQuery: String = "",
    val resBodyQuery: String = "",
    val headerQuery: String = "",
    val hideAssets: Boolean = false,
    val onlyRewritten: Boolean = false,
    val useRegex: Boolean = false,
    val invertMatch: Boolean = false,
    val methods: List<String> = emptyList(),
    val statusGroups: List<String> = emptyList(),
    val contentCategories: List<String> = emptyList(),
    val protocolFilter: String = ProtocolFilter.ALL.name,
    val minDurationMs: Long = 0L,
    val minResponseBytes: Long = 0L,
    val focusHosts: List<String> = emptyList(),
    val excludeHosts: List<String> = emptyList(),
    val builtIn: Boolean = false
)

data class RemoteContentQuery(
    val bodyQ: String = "",
    val reqBodyQ: String = "",
    val resBodyQ: String = "",
    val headerQ: String = "",
    val reqHeaderQ: String = "",
    val resHeaderQ: String = ""
) {
    val isEmpty: Boolean
        get() = bodyQ.isEmpty() &&
            reqBodyQ.isEmpty() &&
            resBodyQ.isEmpty() &&
            headerQ.isEmpty() &&
            reqHeaderQ.isEmpty() &&
            resHeaderQ.isEmpty()
}

data class CaptureFilterState(
    val query: String = "",
    val bodyQuery: String = "",
    val reqBodyQuery: String = "",
    val resBodyQuery: String = "",
    val headerQuery: String = "",
    val useRegex: Boolean = false,
    val invertMatch: Boolean = false,
    val hideAssets: Boolean = false,
    val onlyRewritten: Boolean = false,
    val methods: Set<String> = emptySet(),
    val statusGroups: Set<String> = emptySet(),
    val contentCategories: Set<ContentCategory> = emptySet(),
    val protocolFilter: ProtocolFilter = ProtocolFilter.ALL,
    val minDurationMs: Long = 0L,
    val minResponseBytes: Long = 0L,
    val focusHosts: Set<String> = emptySet(),
    val excludeHosts: Set<String> = emptySet(),
    val selectedAppUids: Set<Int> = emptySet()
) {
    val hasActiveFilters: Boolean
        get() = query.isNotBlank() ||
            bodyQuery.isNotBlank() ||
            reqBodyQuery.isNotBlank() ||
            resBodyQuery.isNotBlank() ||
            headerQuery.isNotBlank() ||
            invertMatch ||
            hideAssets ||
            onlyRewritten ||
            methods.isNotEmpty() ||
            statusGroups.isNotEmpty() ||
            contentCategories.isNotEmpty() ||
            protocolFilter != ProtocolFilter.ALL ||
            minDurationMs > 0L ||
            minResponseBytes > 0L ||
            focusHosts.isNotEmpty() ||
            excludeHosts.isNotEmpty() ||
            selectedAppUids.isNotEmpty()

    val activeAdvancedCount: Int
        get() {
            var count = 0
            if (bodyQuery.isNotBlank()) count++
            if (reqBodyQuery.isNotBlank()) count++
            if (resBodyQuery.isNotBlank()) count++
            if (headerQuery.isNotBlank()) count++
            if (useRegex) count++
            if (invertMatch) count++
            if (hideAssets) count++
            if (onlyRewritten) count++
            if (methods.isNotEmpty()) count++
            if (statusGroups.isNotEmpty()) count++
            if (contentCategories.isNotEmpty()) count++
            if (protocolFilter != ProtocolFilter.ALL) count++
            if (minDurationMs > 0L) count++
            if (minResponseBytes > 0L) count++
            if (focusHosts.isNotEmpty()) count++
            if (excludeHosts.isNotEmpty()) count++
            if (selectedAppUids.isNotEmpty()) count++
            return count
        }

    fun toPreset(id: String, name: String): FilterPreset = FilterPreset(
        id = id,
        name = name,
        query = query,
        bodyQuery = bodyQuery,
        reqBodyQuery = reqBodyQuery,
        resBodyQuery = resBodyQuery,
        headerQuery = headerQuery,
        hideAssets = hideAssets,
        onlyRewritten = onlyRewritten,
        useRegex = useRegex,
        invertMatch = invertMatch,
        methods = methods.toList(),
        statusGroups = statusGroups.toList(),
        contentCategories = contentCategories.map { it.name },
        protocolFilter = protocolFilter.name,
        minDurationMs = minDurationMs,
        minResponseBytes = minResponseBytes,
        focusHosts = focusHosts.toList(),
        excludeHosts = excludeHosts.toList(),
        builtIn = false
    )

    companion object {
        fun fromPreset(preset: FilterPreset): CaptureFilterState = CaptureFilterState(
            query = preset.query,
            bodyQuery = preset.bodyQuery,
            reqBodyQuery = preset.reqBodyQuery,
            resBodyQuery = preset.resBodyQuery,
            headerQuery = preset.headerQuery,
            useRegex = preset.useRegex,
            invertMatch = preset.invertMatch,
            hideAssets = preset.hideAssets,
            onlyRewritten = preset.onlyRewritten,
            methods = preset.methods.map { it.uppercase() }.toSet(),
            statusGroups = preset.statusGroups.map { it.lowercase() }.toSet(),
            contentCategories = preset.contentCategories.mapNotNull {
                runCatching { ContentCategory.valueOf(it) }.getOrNull()
            }.toSet(),
            protocolFilter = runCatching { ProtocolFilter.valueOf(preset.protocolFilter) }
                .getOrDefault(ProtocolFilter.ALL),
            minDurationMs = preset.minDurationMs,
            minResponseBytes = preset.minResponseBytes,
            focusHosts = preset.focusHosts.toSet(),
            excludeHosts = preset.excludeHosts.toSet()
        )
    }
}

data class FilterExecutionResult(
    val flows: List<FlowSummary>,
    val syntaxWarning: String? = null
)

/**
 * Combined Charles + mitmproxy style flow filter engine.
 *
 * Supported query syntax (can be combined with `&`/space (AND), `|` (OR), `!`/`-` (NOT), `(...)`):
 * - Plain keywords: matches URL, host, path, content-type, app name or package name
 * - mitmproxy filters:
 *   `~u <pattern>` URL, `~d <pattern>` domain/host, `~m <pattern>` method,
 *   `~c <200|4xx|400-499>` status code, `~t <pattern>` content-type,
 *   `~e` errors, `~a` static assets (e.g. `!~a` hides assets),
 *   `~w` / `~ws` WebSocket, `~rw` rewritten/mocked,
 *   `~s >10k` response size, `~dur >500` duration ms, `~p 443` port, `~app <name>` app/pkg/uid
 * - Charles / DevTools key:value filters:
 *   `host:`, `domain:`, `url:`, `path:`, `method:`, `status:`, `code:`,
 *   `type:`, `mime:`, `app:`, `port:`, `size:`, `dur:`, `is:error`, `is:asset`, `is:ws`, `is:rw`
 * - Quick negation: `-cdn.example.com`, `-host:ads`, `!~a`
 */
object FlowFilterEngine {

    val BUILT_IN_PRESETS: List<FilterPreset> = listOf(
        FilterPreset(
            id = "builtin_api_json",
            name = "仅看 API (JSON / 去静态)",
            hideAssets = true,
            contentCategories = listOf(ContentCategory.JSON.name),
            builtIn = true
        ),
        FilterPreset(
            id = "builtin_errors",
            name = "异常请求 (4xx / 5xx / ERR)",
            statusGroups = listOf("4xx", "5xx", "err"),
            builtIn = true
        ),
        FilterPreset(
            id = "builtin_slow",
            name = "慢接口 (>500ms)",
            hideAssets = true,
            minDurationMs = 500L,
            builtIn = true
        ),
        FilterPreset(
            id = "builtin_ws",
            name = "WebSocket 流量",
            protocolFilter = ProtocolFilter.WS.name,
            builtIn = true
        ),
        FilterPreset(
            id = "builtin_large",
            name = "大响应 (>100KB)",
            minResponseBytes = 100L * 1024L,
            builtIn = true
        )
    )

    data class SyntaxHelpItem(
        val syntax: String,
        val description: String,
        val example: String
    )

    val SYNTAX_HELP_ITEMS: List<SyntaxHelpItem> = listOf(
        SyntaxHelpItem("~b <关键字>", "搜索请求体 / 响应体 / WS 帧正文", "~b "),
        SyntaxHelpItem("~bq <关键字>", "仅搜索请求体 (Request Body)", "~bq "),
        SyntaxHelpItem("~bs <关键字>", "仅搜索响应体 (Response Body)", "~bs "),
        SyntaxHelpItem("~h <关键字>", "搜索请求头 / 响应头 (~hq 请求头 / ~hs 响应头)", "~h "),
        SyntaxHelpItem("!~a", "隐藏静态资源（图片/JS/CSS/字体/音视频）", "!~a"),
        SyntaxHelpItem("~d <域名>", "按域名/Host 过滤（支持 * 通配符和正则）", "~d api"),
        SyntaxHelpItem("~u <路径>", "按完整 URL 匹配", "~u /v1/"),
        SyntaxHelpItem("~m <方法>", "按请求方法匹配（如 GET|POST）", "~m POST"),
        SyntaxHelpItem("~c <状态码>", "按状态码或区间匹配（200 / 4xx / 400-599）", "~c 4xx | ~c 5xx"),
        SyntaxHelpItem("~t <类型>", "按 Content-Type 过滤（json/html/image）", "~t json"),
        SyntaxHelpItem("~e / ~w / ~rw", "错误请求 / WebSocket / 命中重写规则", "~e"),
        SyntaxHelpItem("~dur >500", "按耗时过滤（支持 > >= < <=）", "~dur >500"),
        SyntaxHelpItem("~s >50k", "按响应大小过滤（支持 b/k/m 单位）", "~s >50k"),
        SyntaxHelpItem("~app <名称>", "按应用名 / 包名 / UID 过滤", "~app "),
        SyntaxHelpItem("-关键词", "快速排除（搜索风格）", "-log -metrics"),
        SyntaxHelpItem("组合逻辑", "空格/& 表示且，| 表示或，! 表示非，支持 ()", "(~m POST | ~m PUT) & !~a")
    )

    /**
     * Extracts body/header search clauses from both structured filter inputs and
     * mitmproxy/Charles query tokens (`~b`, `~bq`, `~bs`, `~h`, `~hq`, `~hs`,
     * `body:`, `reqbody:`, `resbody:`, `header:`, `reqheader:`, `resheader:`)
     * so the daemon can evaluate them server-side without transferring huge bodies.
     */
    fun extractRemoteContentQuery(state: CaptureFilterState): RemoteContentQuery {
        var bodyQ = state.bodyQuery.trim()
        var reqBodyQ = state.reqBodyQuery.trim()
        var resBodyQ = state.resBodyQuery.trim()
        var headerQ = state.headerQuery.trim()
        var reqHeaderQ = ""
        var resHeaderQ = ""

        val trimmed = state.query.trim()
        if (trimmed.isNotEmpty()) {
            val tokens = tokenize(trimmed)
            var i = 0
            while (i < tokens.size) {
                val tok = tokens[i]
                if (tok is Token.Word && !tok.quoted) {
                    val raw = tok.text
                    val lower = raw.lowercase()
                    val nextWord = (tokens.getOrNull(i + 1) as? Token.Word)?.text?.trim().orEmpty()
                    when (lower) {
                        "~b", "~body" -> {
                            if (nextWord.isNotEmpty()) {
                                if (bodyQ.isEmpty()) bodyQ = nextWord
                                i += 2
                                continue
                            }
                        }
                        "~bq", "~reqbody" -> {
                            if (nextWord.isNotEmpty()) {
                                if (reqBodyQ.isEmpty()) reqBodyQ = nextWord
                                i += 2
                                continue
                            }
                        }
                        "~bs", "~resbody" -> {
                            if (nextWord.isNotEmpty()) {
                                if (resBodyQ.isEmpty()) resBodyQ = nextWord
                                i += 2
                                continue
                            }
                        }
                        "~h", "~header" -> {
                            if (nextWord.isNotEmpty()) {
                                if (headerQ.isEmpty()) headerQ = nextWord
                                i += 2
                                continue
                            }
                        }
                        "~hq", "~reqheader" -> {
                            if (nextWord.isNotEmpty()) {
                                if (reqHeaderQ.isEmpty()) reqHeaderQ = nextWord
                                i += 2
                                continue
                            }
                        }
                        "~hs", "~resheader" -> {
                            if (nextWord.isNotEmpty()) {
                                if (resHeaderQ.isEmpty()) resHeaderQ = nextWord
                                i += 2
                                continue
                            }
                        }
                        else -> {
                            val colonIdx = raw.indexOf(':')
                            if (colonIdx in 1 until raw.length - 1) {
                                val k = raw.substring(0, colonIdx).lowercase()
                                val v = raw.substring(colonIdx + 1).trim()
                                if (v.isNotEmpty()) {
                                    when (k) {
                                        "body" -> if (bodyQ.isEmpty()) bodyQ = v
                                        "reqbody", "requestbody" -> if (reqBodyQ.isEmpty()) reqBodyQ = v
                                        "resbody", "responsebody" -> if (resBodyQ.isEmpty()) resBodyQ = v
                                        "header", "headers" -> if (headerQ.isEmpty()) headerQ = v
                                        "reqheader" -> if (reqHeaderQ.isEmpty()) reqHeaderQ = v
                                        "resheader" -> if (resHeaderQ.isEmpty()) resHeaderQ = v
                                    }
                                }
                            }
                        }
                    }
                }
                i++
            }
        }

        return RemoteContentQuery(
            bodyQ = bodyQ,
            reqBodyQ = reqBodyQ,
            resBodyQ = resBodyQ,
            headerQ = headerQ,
            reqHeaderQ = reqHeaderQ,
            resHeaderQ = resHeaderQ
        )
    }

    private val STATIC_EXTENSIONS = setOf(
        "js", "mjs", "cjs", "css", "map",
        "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "avif", "heic",
        "woff", "woff2", "ttf", "otf", "eot",
        "mp4", "m4v", "webm", "mov", "avi", "m3u8", "ts",
        "mp3", "wav", "ogg", "aac", "flac", "m4a"
    )

    fun filterFlows(
        flows: List<FlowSummary>,
        state: CaptureFilterState,
        appLookup: (Int) -> AppDisplayInfo
    ): FilterExecutionResult {
        if (!state.hasActiveFilters) {
            return FilterExecutionResult(flows = flows, syntaxWarning = null)
        }

        val parsedQuery = parseQuery(state.query, state.useRegex)
        val focusMatchers = state.focusHosts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { compileHostPattern(it) }
        val excludeMatchers = state.excludeHosts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { compileHostPattern(it) }

        val needsAppInfo = state.query.isNotBlank()
        val appInfoLocalCache = if (needsAppInfo) HashMap<Int, AppDisplayInfo>() else null
        val resolveApp: (Int) -> AppDisplayInfo? = { uid ->
            if (appInfoLocalCache == null) {
                null
            } else {
                appInfoLocalCache.getOrPut(uid) { appLookup(uid) }
            }
        }

        val matched = ArrayList<FlowSummary>(flows.size)
        for (flow in flows) {
            val baseMatch = matchesStructured(flow, state, focusMatchers, excludeMatchers) &&
                parsedQuery.node.matches(flow, resolveApp)
            val finalMatch = if (state.invertMatch) !baseMatch else baseMatch
            if (finalMatch) {
                matched.add(flow)
            }
        }

        return FilterExecutionResult(
            flows = matched,
            syntaxWarning = parsedQuery.warning
        )
    }

    private fun matchesStructured(
        flow: FlowSummary,
        state: CaptureFilterState,
        focusMatchers: List<StringMatcher>,
        excludeMatchers: List<StringMatcher>
    ): Boolean {
        if (state.hideAssets && isStaticAsset(flow)) return false
        if (state.onlyRewritten && !flow.rewritten) return false
        if (state.minDurationMs > 0L && flow.durationMs < state.minDurationMs) return false
        if (state.minResponseBytes > 0L && flow.resSize < state.minResponseBytes) return false

        if (state.selectedAppUids.isNotEmpty() && flow.uid !in state.selectedAppUids) {
            return false
        }

        if (state.methods.isNotEmpty() && flow.method.uppercase() !in state.methods) {
            return false
        }

        if (state.statusGroups.isNotEmpty()) {
            val anyStatus = state.statusGroups.any { matchesStatusGroup(flow, it) }
            if (!anyStatus) return false
        }

        if (state.protocolFilter != ProtocolFilter.ALL) {
            val protoOk = when (state.protocolFilter) {
                ProtocolFilter.ALL -> true
                ProtocolFilter.HTTPS -> flow.scheme.equals("https", ignoreCase = true) && !isWebSocket(flow)
                ProtocolFilter.HTTP -> flow.scheme.equals("http", ignoreCase = true) && !isWebSocket(flow)
                ProtocolFilter.WS -> isWebSocket(flow)
            }
            if (!protoOk) return false
        }

        if (state.contentCategories.isNotEmpty()) {
            val cat = classifyContentCategory(flow)
            if (cat !in state.contentCategories) return false
        }

        val host = flow.host
        if (focusMatchers.isNotEmpty() && focusMatchers.none { it.matches(host) }) {
            return false
        }
        if (excludeMatchers.isNotEmpty() && excludeMatchers.any { it.matches(host) }) {
            return false
        }

        return true
    }

    fun isWebSocket(flow: FlowSummary): Boolean {
        return flow.wsFrameCount > 0 ||
            flow.protocol.equals("WS", ignoreCase = true) ||
            flow.protocol.equals("WSS", ignoreCase = true) ||
            flow.scheme.equals("ws", ignoreCase = true) ||
            flow.scheme.equals("wss", ignoreCase = true)
    }

    fun isStaticAsset(flow: FlowSummary): Boolean {
        if (isWebSocket(flow)) return false
        val ct = flow.contentType.lowercase()
        if (ct.startsWith("image/") ||
            ct.startsWith("audio/") ||
            ct.startsWith("video/") ||
            ct.startsWith("font/") ||
            ct.contains("javascript") ||
            ct.contains("ecmascript") ||
            ct.contains("text/css") ||
            ct.contains("font-woff")
        ) {
            return true
        }
        val cleanPath = flow.path.substringBefore('?').substringBefore('#')
        val lastSeg = cleanPath.substringAfterLast('/')
        val dot = lastSeg.lastIndexOf('.')
        if (dot in 1 until lastSeg.length - 1) {
            val ext = lastSeg.substring(dot + 1).lowercase()
            if (ext in STATIC_EXTENSIONS) return true
        }
        return false
    }

    fun classifyContentCategory(flow: FlowSummary): ContentCategory {
        if (isWebSocket(flow)) return ContentCategory.WS
        val ct = flow.contentType.lowercase()
        return when {
            ct.contains("json") -> ContentCategory.JSON
            ct.contains("html") || ct.contains("xml") -> ContentCategory.HTML_XML
            ct.contains("javascript") || ct.contains("ecmascript") || ct.contains("text/css") -> ContentCategory.JS_CSS
            ct.startsWith("image/") -> ContentCategory.IMAGE
            ct.startsWith("audio/") || ct.startsWith("video/") || ct.contains("mpegurl") -> ContentCategory.MEDIA
            ct.startsWith("text/") || ct.contains("x-www-form-urlencoded") -> ContentCategory.TEXT
            ct.isEmpty() -> {
                val cleanPath = flow.path.substringBefore('?').substringBefore('#').lowercase()
                when {
                    cleanPath.endsWith(".json") -> ContentCategory.JSON
                    cleanPath.endsWith(".js") || cleanPath.endsWith(".css") -> ContentCategory.JS_CSS
                    cleanPath.endsWith(".html") || cleanPath.endsWith(".htm") || cleanPath.endsWith(".xml") -> ContentCategory.HTML_XML
                    cleanPath.endsWith(".png") || cleanPath.endsWith(".jpg") || cleanPath.endsWith(".jpeg") ||
                        cleanPath.endsWith(".webp") || cleanPath.endsWith(".gif") || cleanPath.endsWith(".svg") ||
                        cleanPath.endsWith(".ico") -> ContentCategory.IMAGE
                    cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mp3") || cleanPath.endsWith(".m3u8") -> ContentCategory.MEDIA
                    else -> ContentCategory.TEXT
                }
            }
            else -> ContentCategory.BINARY
        }
    }

    fun matchesStatusGroup(flow: FlowSummary, group: String): Boolean {
        return when (group.lowercase()) {
            "2xx" -> flow.status in 200..299
            "3xx" -> flow.status in 300..399
            "4xx" -> flow.status in 400..499
            "5xx" -> flow.status in 500..599
            "err", "error" -> !flow.error.isNullOrBlank() || flow.status == 0
            else -> true
        }
    }

    // ---- Query Expression Parser (mitmproxy + Charles syntax) ----

    private fun interface FilterNode {
        fun matches(flow: FlowSummary, resolveApp: (Int) -> AppDisplayInfo?): Boolean
    }

    private val MATCH_ALL = FilterNode { _, _ -> true }

    private data class ParsedQuery(
        val node: FilterNode,
        val warning: String? = null
    )

    private sealed class Token {
        data object LParen : Token()
        data object RParen : Token()
        data object And : Token()
        data object Or : Token()
        data object Not : Token()
        data class Word(val text: String, val quoted: Boolean = false) : Token()
    }

    private fun parseQuery(rawQuery: String, forceRegexMode: Boolean): ParsedQuery {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return ParsedQuery(MATCH_ALL)

        if (forceRegexMode && !looksLikeExpressionQuery(trimmed)) {
            val (matcher, err) = compilePattern(trimmed, forceRegex = true)
            return ParsedQuery(
                node = FilterNode { flow, resolveApp ->
                    matchesGeneral(flow, matcher, resolveApp)
                },
                warning = err
            )
        }

        val tokens = tokenize(trimmed)
        if (tokens.isEmpty()) return ParsedQuery(MATCH_ALL)

        val warnings = ArrayList<String>()
        val parser = ExprParser(tokens, forceRegexMode, warnings)
        val node = parser.parseOr()
        return ParsedQuery(
            node = node,
            warning = warnings.firstOrNull()
        )
    }

    private fun looksLikeExpressionQuery(q: String): Boolean {
        return q.contains("~") ||
            q.contains("host:") ||
            q.contains("domain:") ||
            q.contains("method:") ||
            q.contains("status:") ||
            q.contains("code:") ||
            q.contains("type:") ||
            q.contains("app:") ||
            q.contains("dur:") ||
            q.contains("size:") ||
            q.contains("body:") ||
            q.contains("reqbody:") ||
            q.contains("resbody:") ||
            q.contains("header:") ||
            q.contains("reqheader:") ||
            q.contains("resheader:") ||
            q.contains("is:")
    }

    private fun tokenize(input: String): List<Token> {
        val result = ArrayList<Token>()
        val len = input.length
        var i = 0

        while (i < len) {
            val c = input[i]
            if (c.isWhitespace()) {
                i++
                continue
            }
            when (c) {
                '(' -> {
                    result.add(Token.LParen)
                    i++
                }
                ')' -> {
                    result.add(Token.RParen)
                    i++
                }
                '&' -> {
                    result.add(Token.And)
                    i += if (i + 1 < len && input[i + 1] == '&') 2 else 1
                }
                '|' -> {
                    result.add(Token.Or)
                    i += if (i + 1 < len && input[i + 1] == '|') 2 else 1
                }
                '!' -> {
                    result.add(Token.Not)
                    i++
                }
                '"', '\'' -> {
                    val quote = c
                    i++
                    val sb = StringBuilder()
                    while (i < len && input[i] != quote) {
                        if (input[i] == '\\' && i + 1 < len) {
                            i++
                        }
                        sb.append(input[i])
                        i++
                    }
                    if (i < len && input[i] == quote) i++
                    result.add(Token.Word(sb.toString(), quoted = true))
                }
                else -> {
                    val sb = StringBuilder()
                    while (i < len) {
                        val ch = input[i]
                        if (ch.isWhitespace() || ch == '(' || ch == ')') {
                            break
                        }
                        // Treat "&&" / "||" as logical operators even without spaces,
                        // while keeping single "&" (URL query params like a=1&b=2) and
                        // single "|" inside a token (regex alternation like GET|POST) intact.
                        if ((ch == '&' && i + 1 < len && input[i + 1] == '&') ||
                            (ch == '|' && i + 1 < len && input[i + 1] == '|')
                        ) {
                            break
                        }
                        if (ch == '"' || ch == '\'') {
                            val quote = ch
                            i++
                            while (i < len && input[i] != quote) {
                                if (input[i] == '\\' && i + 1 < len) i++
                                sb.append(input[i])
                                i++
                            }
                            if (i < len && input[i] == quote) i++
                            continue
                        }
                        sb.append(ch)
                        i++
                    }
                    val word = sb.toString()
                    when (word.uppercase()) {
                        "AND" -> result.add(Token.And)
                        "OR" -> result.add(Token.Or)
                        "NOT" -> result.add(Token.Not)
                        else -> if (word.isNotEmpty()) result.add(Token.Word(word))
                    }
                }
            }
        }
        return result
    }

    private class ExprParser(
        private val tokens: List<Token>,
        private val forceRegexMode: Boolean,
        private val warnings: MutableList<String>
    ) {
        private var pos = 0

        private fun peek(): Token? = tokens.getOrNull(pos)
        private fun next(): Token? = tokens.getOrNull(pos++)

        fun parseOr(): FilterNode {
            var left = parseAnd()
            while (peek() is Token.Or) {
                next()
                val right = parseAnd()
                val l = left
                left = FilterNode { flow, app -> l.matches(flow, app) || right.matches(flow, app) }
            }
            return left
        }

        private fun parseAnd(): FilterNode {
            var left = parseUnary()
            while (true) {
                val p = peek()
                if (p is Token.And) {
                    next()
                    val right = parseUnary()
                    val l = left
                    left = FilterNode { flow, app -> l.matches(flow, app) && right.matches(flow, app) }
                } else if (p is Token.Word || p is Token.Not || p is Token.LParen) {
                    // Implicit AND between adjacent terms (mitmproxy / Charles style)
                    val right = parseUnary()
                    val l = left
                    left = FilterNode { flow, app -> l.matches(flow, app) && right.matches(flow, app) }
                } else {
                    break
                }
            }
            return left
        }

        private fun parseUnary(): FilterNode {
            if (peek() is Token.Not) {
                next()
                val inner = parseUnary()
                return FilterNode { flow, app -> !inner.matches(flow, app) }
            }
            return parsePrimary()
        }

        private fun parsePrimary(): FilterNode {
            val tok = peek() ?: return MATCH_ALL
            return when (tok) {
                is Token.LParen -> {
                    next()
                    val inner = parseOr()
                    if (peek() is Token.RParen) {
                        next()
                    } else {
                        warnings.add("括号未闭合，已按前缀匹配")
                    }
                    inner
                }
                is Token.RParen -> {
                    next()
                    MATCH_ALL
                }
                is Token.Word -> {
                    next()
                    parseWordTerm(tok)
                }
                else -> {
                    next()
                    MATCH_ALL
                }
            }
        }

        private fun consumeArg(): String? {
            val t = peek()
            return if (t is Token.Word) {
                next()
                t.text
            } else {
                null
            }
        }

        private fun parseWordTerm(tok: Token.Word): FilterNode {
            val raw = tok.text
            if (tok.quoted) {
                val matcher = compileSafe(raw, forceRegex = forceRegexMode)
                return FilterNode { flow, app -> matchesGeneral(flow, matcher, app) }
            }

            // Charles / search style "-term" negation
            if (raw.length > 1 && raw.startsWith("-") && !raw.startsWith("--")) {
                val inner = parseWordTerm(Token.Word(raw.substring(1), quoted = false))
                return FilterNode { flow, app -> !inner.matches(flow, app) }
            }

            // mitmproxy "~" filters
            if (raw.startsWith("~")) {
                return parseMitmFilter(raw)
            }

            // Key:Value filters (Charles / DevTools style)
            val colonIdx = raw.indexOf(':')
            if (colonIdx in 1 until raw.length - 1) {
                val key = raw.substring(0, colonIdx).lowercase()
                val value = raw.substring(colonIdx + 1)
                val kvNode = buildKeyValueNode(key, value)
                if (kvNode != null) return kvNode
            }

            val matcher = compileSafe(raw, forceRegex = forceRegexMode)
            return FilterNode { flow, app -> matchesGeneral(flow, matcher, app) }
        }

        private fun parseMitmFilter(op: String): FilterNode {
            val lower = op.lowercase()
            return when (lower) {
                "~b", "~body", "~bq", "~reqbody", "~bs", "~resbody",
                "~h", "~header", "~hq", "~reqheader", "~hs", "~resheader" -> {
                    // Handled server-side by daemon FlowStore::query via RemoteContentQuery
                    consumeArg()
                    MATCH_ALL
                }
                "~all" -> MATCH_ALL
                "~e", "~err" -> FilterNode { flow, _ -> !flow.error.isNullOrBlank() || flow.status == 0 }
                "~a", "~asset" -> FilterNode { flow, _ -> isStaticAsset(flow) }
                "~w", "~ws" -> FilterNode { flow, _ -> isWebSocket(flow) }
                "~rw", "~mock" -> FilterNode { flow, _ -> flow.rewritten }
                "~u", "~url" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    val m = compileSafe(arg, forceRegex = forceRegexMode)
                    FilterNode { flow, _ -> m.matches(flow.url) || m.matches(flow.path) }
                }
                "~d", "~domain", "~host" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    val m = compileHostPattern(arg)
                    FilterNode { flow, _ -> m.matches(flow.host) }
                }
                "~m", "~method" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    val m = compileSafe(arg, forceRegex = true)
                    FilterNode { flow, _ -> m.matches(flow.method) }
                }
                "~c", "~code" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    buildStatusMatcher(arg)
                }
                "~t", "~type" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    val m = compileSafe(arg, forceRegex = forceRegexMode)
                    FilterNode { flow, _ -> m.matches(flow.contentType) }
                }
                "~p", "~port" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    buildNumberMatcher(arg) { it.port.toLong() }
                }
                "~s", "~size" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    buildSizeMatcher(arg)
                }
                "~dur", "~time" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    buildDurationMatcher(arg)
                }
                "~app" -> {
                    val arg = consumeArg() ?: return MATCH_ALL
                    val m = compileSafe(arg, forceRegex = forceRegexMode)
                    FilterNode { flow, resolveApp ->
                        val info = resolveApp(flow.uid)
                        m.matches(flow.uid.toString()) ||
                            (info != null && (m.matches(info.appName) || m.matches(info.packageName)))
                    }
                }
                else -> {
                    // Fallback: treat unknown ~token as plain text
                    val m = compileSafe(op, forceRegex = forceRegexMode)
                    FilterNode { flow, app -> matchesGeneral(flow, m, app) }
                }
            }
        }

        private fun buildKeyValueNode(key: String, value: String): FilterNode? {
            return when (key) {
                "body", "reqbody", "requestbody", "resbody", "responsebody",
                "header", "headers", "reqheader", "resheader" -> MATCH_ALL
                "host", "domain" -> {
                    val m = compileHostPattern(value)
                    FilterNode { flow, _ -> m.matches(flow.host) }
                }
                "url" -> {
                    val m = compileSafe(value, forceRegex = forceRegexMode)
                    FilterNode { flow, _ -> m.matches(flow.url) }
                }
                "path" -> {
                    val m = compileSafe(value, forceRegex = forceRegexMode)
                    FilterNode { flow, _ -> m.matches(flow.path) }
                }
                "method" -> {
                    val m = compileSafe(value, forceRegex = true)
                    FilterNode { flow, _ -> m.matches(flow.method) }
                }
                "status", "code" -> buildStatusMatcher(value)
                "type", "mime", "ct" -> {
                    val m = compileSafe(value, forceRegex = true)
                    FilterNode { flow, _ -> m.matches(flow.contentType) }
                }
                "port" -> buildNumberMatcher(value) { it.port.toLong() }
                "size", "larger-than" -> buildSizeMatcher(value)
                "dur", "duration", "time" -> buildDurationMatcher(value)
                "scheme", "proto", "protocol" -> {
                    val lower = value.lowercase()
                    FilterNode { flow, _ ->
                        flow.scheme.equals(lower, ignoreCase = true) ||
                            flow.protocol.lowercase().contains(lower)
                    }
                }
                "app", "pkg", "uid" -> {
                    val m = compileSafe(value, forceRegex = true)
                    FilterNode { flow, resolveApp ->
                        val info = resolveApp(flow.uid)
                        m.matches(flow.uid.toString()) ||
                            (info != null && (m.matches(info.appName) || m.matches(info.packageName)))
                    }
                }
                "is", "has" -> {
                    when (value.lowercase()) {
                        "error", "err" -> FilterNode { flow, _ -> !flow.error.isNullOrBlank() || flow.status == 0 }
                        "asset", "static" -> FilterNode { flow, _ -> isStaticAsset(flow) }
                        "ws", "websocket" -> FilterNode { flow, _ -> isWebSocket(flow) }
                        "rw", "rewrite", "mock" -> FilterNode { flow, _ -> flow.rewritten }
                        "https", "ssl", "tls" -> FilterNode { flow, _ -> flow.scheme.equals("https", ignoreCase = true) }
                        "http" -> FilterNode { flow, _ -> flow.scheme.equals("http", ignoreCase = true) }
                        else -> null
                    }
                }
                else -> null
            }
        }

        private fun compileSafe(pattern: String, forceRegex: Boolean): StringMatcher {
            val (matcher, warn) = compilePattern(pattern, forceRegex)
            if (warn != null) warnings.add(warn)
            return matcher
        }

        private fun buildStatusMatcher(expr: String): FilterNode {
            val cleaned = expr.trim().lowercase()
            if (cleaned in setOf("2xx", "3xx", "4xx", "5xx", "err", "error")) {
                return FilterNode { flow, _ -> matchesStatusGroup(flow, cleaned) }
            }
            // Range e.g. 400-499
            val dash = cleaned.indexOf('-')
            if (dash > 0) {
                val start = cleaned.substring(0, dash).toIntOrNull()
                val end = cleaned.substring(dash + 1).toIntOrNull()
                if (start != null && end != null) {
                    return FilterNode { flow, _ -> flow.status in start..end }
                }
            }
            // Comparison e.g. >=400, >399
            if (cleaned.startsWith(">") || cleaned.startsWith("<")) {
                return buildNumberMatcher(cleaned) { it.status.toLong() }
            }
            // Exact or regex (e.g. 200 or 40[134])
            val exact = cleaned.toIntOrNull()
            if (exact != null) {
                return FilterNode { flow, _ -> flow.status == exact }
            }
            val m = compileSafe(cleaned, forceRegex = true)
            return FilterNode { flow, _ -> m.matches(flow.status.toString()) }
        }

        private fun buildNumberMatcher(expr: String, extractor: (FlowSummary) -> Long): FilterNode {
            val (op, numStr) = splitComparison(expr)
            val target = numStr.toLongOrNull() ?: return MATCH_ALL
            return FilterNode { flow, _ -> compareLong(extractor(flow), op, target) }
        }

        private fun buildDurationMatcher(expr: String): FilterNode {
            val (op, rawNum) = splitComparison(expr)
            val lower = rawNum.lowercase().trim()
            val ms = when {
                lower.endsWith("ms") -> lower.removeSuffix("ms").toDoubleOrNull()?.toLong()
                lower.endsWith("s") -> lower.removeSuffix("s").toDoubleOrNull()?.times(1000.0)?.toLong()
                else -> lower.toDoubleOrNull()?.toLong()
            } ?: return MATCH_ALL
            return FilterNode { flow, _ -> compareLong(flow.durationMs, op, ms) }
        }

        private fun buildSizeMatcher(expr: String): FilterNode {
            val (op, rawNum) = splitComparison(expr)
            val lower = rawNum.lowercase().trim()
            val bytes = when {
                lower.endsWith("mb") -> lower.removeSuffix("mb").toDoubleOrNull()?.times(1024.0 * 1024.0)?.toLong()
                lower.endsWith("m") -> lower.removeSuffix("m").toDoubleOrNull()?.times(1024.0 * 1024.0)?.toLong()
                lower.endsWith("kb") -> lower.removeSuffix("kb").toDoubleOrNull()?.times(1024.0)?.toLong()
                lower.endsWith("k") -> lower.removeSuffix("k").toDoubleOrNull()?.times(1024.0)?.toLong()
                lower.endsWith("b") -> lower.removeSuffix("b").toDoubleOrNull()?.toLong()
                else -> lower.toDoubleOrNull()?.toLong()
            } ?: return MATCH_ALL
            return FilterNode { flow, _ -> compareLong(flow.resSize, op, bytes) }
        }

        private fun splitComparison(expr: String): Pair<String, String> {
            val t = expr.trim()
            return when {
                t.startsWith(">=") -> ">=" to t.substring(2)
                t.startsWith("<=") -> "<=" to t.substring(2)
                t.startsWith(">") -> ">" to t.substring(1)
                t.startsWith("<") -> "<" to t.substring(1)
                t.startsWith("=") -> "=" to t.substring(1)
                else -> ">=" to t
            }
        }

        private fun compareLong(actual: Long, op: String, target: Long): Boolean {
            return when (op) {
                ">" -> actual > target
                ">=" -> actual >= target
                "<" -> actual < target
                "<=" -> actual <= target
                "=" -> actual == target
                else -> actual >= target
            }
        }
    }

    private fun interface StringMatcher {
        fun matches(target: String): Boolean
    }

    private fun matchesGeneral(
        flow: FlowSummary,
        matcher: StringMatcher,
        resolveApp: (Int) -> AppDisplayInfo?
    ): Boolean {
        if (matcher.matches(flow.url) ||
            matcher.matches(flow.host) ||
            matcher.matches(flow.path) ||
            matcher.matches(flow.contentType)
        ) {
            return true
        }
        val app = resolveApp(flow.uid) ?: return false
        return matcher.matches(app.appName) || matcher.matches(app.packageName)
    }

    private fun compileHostPattern(pattern: String): StringMatcher {
        val trimmed = pattern.trim()
        if (trimmed.isEmpty()) return StringMatcher { true }
        // Wildcard style e.g. "*.example.com" or "*cdn*"
        if (trimmed.contains('*') && !trimmed.contains(".*") && !trimmed.contains("\\")) {
            val regexStr = buildString {
                append("^")
                for (c in trimmed) {
                    if (c == '*') append(".*") else append(Regex.escape(c.toString()))
                }
                append("$")
            }
            val regex = Regex(regexStr, RegexOption.IGNORE_CASE)
            return StringMatcher { target -> regex.containsMatchIn(target) }
        }
        return compilePattern(trimmed, forceRegex = false).first
    }

    private fun compilePattern(pattern: String, forceRegex: Boolean): Pair<StringMatcher, String?> {
        if (pattern.isEmpty()) return StringMatcher { true } to null
        // Avoid misinterpreting URL query chars like '?' or '+' as regex quantifiers unless
        // explicit regex mode is enabled or unambiguous regex constructs are used.
        val looksRegex = forceRegex ||
            pattern.contains(".*") ||
            pattern.contains(".+") ||
            pattern.any { it in "^$[]()\\|" }
        if (looksRegex) {
            return try {
                val regex = Regex(pattern, RegexOption.IGNORE_CASE)
                StringMatcher { target -> regex.containsMatchIn(target) } to null
            } catch (_: Exception) {
                val needle = pattern.lowercase()
                StringMatcher { target -> target.lowercase().contains(needle) } to "正则语法未完成，已按关键词匹配"
            }
        }
        val needle = pattern.lowercase()
        return StringMatcher { target -> target.lowercase().contains(needle) } to null
    }
}
