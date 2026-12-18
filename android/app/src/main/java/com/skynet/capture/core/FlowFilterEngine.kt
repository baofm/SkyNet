package com.skynet.capture.core

import com.skynet.capture.data.model.ContentTerm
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
    val onlyMarked: Boolean = false,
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
    val selectedAppUids: List<Int> = emptyList(),
    val builtIn: Boolean = false
)

class FilterPlan(
    val terms: List<ContentTerm>,
    val evaluate: (List<FlowSummary>, (Int) -> AppDisplayInfo) -> FilterExecutionResult
)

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
    val onlyMarked: Boolean = false,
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
            onlyMarked ||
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
            if (onlyMarked) count++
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
        onlyMarked = onlyMarked,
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
        selectedAppUids = selectedAppUids.sorted(),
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
            onlyMarked = preset.onlyMarked,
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
            excludeHosts = preset.excludeHosts.toSet(),
            selectedAppUids = preset.selectedAppUids.toSet()
        )
    }
}

data class FilterExecutionResult(
    val flows: List<FlowSummary>,
    val syntaxWarning: String? = null
)

/** Display filters use mitmproxy expressions, plus explicit app, duration and size filters. */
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
        SyntaxHelpItem("~marked / ~marker", "已标记 / 按星标名称匹配", "~marked"),
        SyntaxHelpItem("~comment <内容>", "搜索本次会话的备注", "~comment "),
        SyntaxHelpItem("~q / ~s", "尚无响应 / 已有响应", "~q"),
        SyntaxHelpItem("~e", "记录到错误", "~e"),
        SyntaxHelpItem("~http / ~websocket", "HTTP 请求 / WebSocket 会话", "~websocket"),
        SyntaxHelpItem("~b / ~bq / ~bs", "全部正文 / 请求体 / 响应体，含对应方向的 WS 消息", "~b "),
        SyntaxHelpItem("~h / ~hq / ~hs", "全部标头 / 请求头 / 响应头", "~hq \"^content-type: .*json\""),
        SyntaxHelpItem("!~a", "隐藏图片、JS、CSS 和字体", "!~a"),
        SyntaxHelpItem("~d <域名>", "域名正则，通配符可用 host:*.example.org", "~d api"),
        SyntaxHelpItem("~u <地址>", "在完整 URL 中匹配", "~u /v1/"),
        SyntaxHelpItem("~m <方法>", "匹配请求方法", "~m POST"),
        SyntaxHelpItem("~c <状态码>", "支持单值、分组和区间", "(~c 4xx | ~c 5xx)"),
        SyntaxHelpItem("~t / ~tq / ~ts", "全部 / 请求 / 响应的 Content-Type", "~t json"),
        SyntaxHelpItem("~dst <地址>", "目标主机和端口", "~dst :443$"),
        SyntaxHelpItem("~meta <内容>", "本地元数据，例如 uid、rewritten", "~meta \"^uid: \""),
        SyntaxHelpItem("~rw", "命中重写规则", "~rw"),
        SyntaxHelpItem("~dur >500", "按耗时过滤（支持 > >= < <=）", "~dur >500"),
        SyntaxHelpItem("~size >50k", "按响应大小过滤（支持 b/k/m 单位）", "~size >50k"),
        SyntaxHelpItem("~app <名称>", "按应用名 / 包名 / UID 过滤", "~app "),
        SyntaxHelpItem("-关键词", "快速排除（搜索风格）", "-log -metrics"),
        SyntaxHelpItem("组合逻辑", "空格/& 表示且，| 表示或，! 表示非，支持 ()", "(~m POST | ~m PUT) & !~a")
    )

    // Each content predicate keeps its position in the expression tree.
    private class ContentTerms {
        val terms = mutableListOf<ContentTerm>()

        fun node(field: String, pattern: String, regex: Boolean = false): FilterNode {
            require(pattern.isNotBlank()) { "请输入搜索内容" }
            if (regex) require(runCatching { Regex(pattern) }.isSuccess) { "正文或标头正则无效" }
            val term = ContentTerm(field, pattern, regex)
            val index = terms.indexOf(term).takeIf { it >= 0 } ?: terms.size.also { terms.add(term) }
            return FilterNode { flow, _ -> index in flow.matches }
        }
    }

    fun prepare(state: CaptureFilterState): FilterPlan = try {
        compilePlan(state)
    } catch (e: IllegalArgumentException) {
        FilterPlan(emptyList()) { _, _ ->
            FilterExecutionResult(emptyList(), e.message ?: "筛选表达式无效")
        }
    }

    private fun compilePlan(state: CaptureFilterState): FilterPlan {
        require(state.query.length <= 4096) { "筛选表达式过长" }
        val content = ContentTerms()
        val parsed = parseQuery(state.query, state.useRegex, content)
        val required = listOf(
            "body" to state.bodyQuery,
            "request_body" to state.reqBodyQuery,
            "response_body" to state.resBodyQuery,
            "header" to state.headerQuery
        ).mapNotNull { (field, value) ->
            value.trim().takeIf { it.isNotEmpty() }?.let { content.node(field, it, state.useRegex) }
        }
        require(content.terms.size <= 32) { "最多支持 32 个正文或标头条件" }
        return FilterPlan(content.terms) { flows, lookup ->
            filterFlows(flows, state, parsed, required, lookup)
        }
    }

    private fun filterFlows(
        flows: List<FlowSummary>,
        state: CaptureFilterState,
        parsedQuery: FilterNode,
        required: List<FilterNode>,
        appLookup: (Int) -> AppDisplayInfo
    ): FilterExecutionResult {
        if (!state.hasActiveFilters) return FilterExecutionResult(flows)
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
                required.all { it.matches(flow, resolveApp) } &&
                parsedQuery.matches(flow, resolveApp)
            val finalMatch = if (state.invertMatch) !baseMatch else baseMatch
            if (finalMatch) {
                matched.add(flow)
            }
        }

        return FilterExecutionResult(matched)
    }

    private fun matchesStructured(
        flow: FlowSummary,
        state: CaptureFilterState,
        focusMatchers: List<StringMatcher>,
        excludeMatchers: List<StringMatcher>
    ): Boolean {
        if (state.hideAssets && isStaticAsset(flow)) return false
        if (state.onlyRewritten && !flow.rewritten) return false
        if (state.onlyMarked && flow.marker.isEmpty()) return false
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

    private fun isHttp(flow: FlowSummary): Boolean =
        flow.protocol.startsWith("HTTP", ignoreCase = true) || isWebSocket(flow) ||
            flow.protocol.uppercase() in setOf("H2", "H3", "SSE")

    fun isStaticAsset(flow: FlowSummary): Boolean {
        if (flow.status == 0 || !isHttp(flow)) return false
        val type = (flow.responseType ?: flow.contentType).lowercase()
        return type.startsWith("image/") || type.startsWith("font/") ||
            type.startsWith("application/font") || type.startsWith("text/css") ||
            type.startsWith("text/javascript") || type.startsWith("application/javascript") ||
            type.startsWith("application/x-javascript")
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

    private sealed class Token {
        data object LParen : Token()
        data object RParen : Token()
        data object And : Token()
        data object Or : Token()
        data object Not : Token()
        data class Word(val text: String, val quoted: Boolean = false) : Token()
    }

    private fun parseQuery(rawQuery: String, forceRegexMode: Boolean, content: ContentTerms): FilterNode {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return MATCH_ALL

        if (forceRegexMode && !looksLikeExpressionQuery(trimmed)) {
            val (matcher, err) = compilePattern(trimmed, forceRegex = true)
            require(err == null) { "正则表达式无效" }
            return FilterNode { flow, _ -> matcher.matches(flow.url) }
        }
        val tokens = tokenize(trimmed)
        require(tokens.size <= 256) { "筛选条件过多" }
        return ExprParser(tokens, forceRegexMode, content).parse()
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
                    require(i < len) { "引号未闭合" }
                    i++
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
                            require(i < len) { "引号未闭合" }
                            i++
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
        private val content: ContentTerms
    ) {
        private var pos = 0

        private fun peek(): Token? = tokens.getOrNull(pos)
        private fun next(): Token? = tokens.getOrNull(pos++)

        fun parse(): FilterNode {
            val result = parseSequence()
            require(peek() == null) { "多余的右括号" }
            return result
        }

        // mitmproxy joins adjacent complete expressions after explicit operators.
        private fun parseSequence(): FilterNode {
            val nodes = mutableListOf(parseOr())
            while (peek() is Token.Word || peek() is Token.Not || peek() is Token.LParen) {
                nodes.add(parseOr())
            }
            return nodes.singleOrNull() ?: FilterNode { f, app -> nodes.all { it.matches(f, app) } }
        }

        private fun parseOr(): FilterNode {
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
            while (peek() is Token.And) {
                next()
                val right = parseUnary()
                val l = left
                left = FilterNode { flow, app -> l.matches(flow, app) && right.matches(flow, app) }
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
            return when (val tok = next()) {
                is Token.LParen -> {
                    val inner = parseSequence()
                    require(next() is Token.RParen) { "括号未闭合" }
                    inner
                }
                is Token.Word -> parseWordTerm(tok)
                else -> throw IllegalArgumentException("缺少筛选条件，请检查运算符和括号")
            }
        }

        private fun consumeArg(): String {
            val op = (tokens.getOrNull(pos - 1) as? Token.Word)?.text.orEmpty()
            val word = next() as? Token.Word
            require(word != null && word.text.isNotBlank() &&
                (word.quoted || !word.text.startsWith("~"))) { "$op 缺少参数" }
            return word.text
        }

        private fun parseWordTerm(tok: Token.Word): FilterNode {
            val raw = tok.text
            if (tok.quoted) {
                val matcher = compileSafe(raw, forceRegex = true)
                return FilterNode { flow, _ -> matcher.matches(flow.url) }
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

            val matcher = compileSafe(raw, forceRegex = true)
            return FilterNode { flow, _ -> matcher.matches(flow.url) }
        }

        private fun contentArg(field: String): FilterNode {
            val arg = consumeArg()
            return content.node(field, arg, regex = true)
        }

        private fun parseMitmFilter(op: String): FilterNode {
            val lower = op.lowercase()
            return when (lower) {
                "~b", "~body" -> contentArg("body")
                "~bq", "~reqbody" -> contentArg("request_body")
                "~bs", "~resbody" -> contentArg("response_body")
                "~h", "~header" -> contentArg("header")
                "~hq", "~reqheader" -> contentArg("request_header")
                "~hs", "~resheader" -> contentArg("response_header")
                "~all" -> MATCH_ALL
                "~marked" -> FilterNode { f, _ -> f.marker.isNotEmpty() }
                "~marker" -> {
                    val m = compileSafe(consumeArg(), true)
                    FilterNode { f, _ -> m.matches(f.marker) }
                }
                "~comment" -> {
                    val m = compileSafe("(?m)" + consumeArg(), true)
                    FilterNode { f, _ -> m.matches(f.comment) }
                }
                "~e", "~err" -> FilterNode { flow, _ -> !flow.error.isNullOrBlank() }
                "~a", "~asset" -> FilterNode { flow, _ -> isStaticAsset(flow) }
                "~w", "~ws", "~websocket" -> FilterNode { flow, _ -> isWebSocket(flow) }
                "~http" -> FilterNode { f, _ -> isHttp(f) }
                "~tcp", "~udp", "~dns" -> FilterNode { f, _ ->
                    f.protocol.equals(lower.drop(1), ignoreCase = true)
                }
                "~q" -> FilterNode { f, _ -> (isHttp(f) || f.protocol == "DNS") && f.status == 0 }
                "~s" -> {
                    val size = peek() as? Token.Word
                    if (size != null && !size.quoted && legacySize.matches(size.text)) {
                        buildSizeMatcher(consumeArg())
                    } else FilterNode { f, _ -> (isHttp(f) || f.protocol == "DNS") && f.status > 0 }
                }
                "~dst" -> {
                    val m = compileSafe(consumeArg(), true)
                    FilterNode { f, _ -> m.matches(f.host + ":" + f.port) }
                }
                "~meta" -> {
                    val m = compileSafe(consumeArg(), true)
                    FilterNode { f, _ -> m.matches("uid: " + f.uid) ||
                        m.matches("rewritten: " + f.rewritten) ||
                        (f.matchedRule != null && m.matches("matched_rule: " + f.matchedRule)) }
                }
                "~src", "~replay", "~replayq", "~replays" ->
                    throw IllegalArgumentException("当前记录未保存 $op 所需的信息")
                "~rw", "~mock" -> FilterNode { flow, _ -> flow.rewritten }
                "~u", "~url" -> {
                    val arg = consumeArg()
                    val m = compileSafe(arg, forceRegex = true)
                    FilterNode { flow, _ -> m.matches(flow.url) }
                }
                "~d", "~domain", "~host" -> {
                    val arg = consumeArg()
                    val m = compileSafe(arg, forceRegex = true)
                    FilterNode { flow, _ -> m.matches(flow.host) }
                }
                "~m", "~method" -> {
                    val arg = consumeArg()
                    val m = compileSafe(arg, forceRegex = true)
                    FilterNode { flow, _ -> m.matches(flow.method) }
                }
                "~c", "~code" -> {
                    val arg = consumeArg()
                    buildStatusMatcher(arg)
                }
                "~t", "~type", "~tq", "~ts" -> {
                    val m = compileSafe(consumeArg(), true)
                    FilterNode { f, _ ->
                        val res = f.responseType ?: f.contentType.takeIf { it.isNotEmpty() }
                        (lower != "~ts" && f.requestType?.let(m::matches) == true) ||
                            (lower != "~tq" && f.status > 0 && res?.let(m::matches) == true)
                    }
                }
                "~p", "~port" -> {
                    val arg = consumeArg()
                    buildNumberMatcher(arg) { it.port.toLong() }
                }
                "~size" -> {
                    val arg = consumeArg()
                    buildSizeMatcher(arg)
                }
                "~dur", "~time" -> {
                    val arg = consumeArg()
                    buildDurationMatcher(arg)
                }
                "~app" -> {
                    val arg = consumeArg()
                    val m = compileSafe(arg, forceRegex = forceRegexMode)
                    FilterNode { flow, resolveApp ->
                        val info = resolveApp(flow.uid)
                        m.matches(flow.uid.toString()) ||
                            (info != null && (m.matches(info.appName) || m.matches(info.packageName)))
                    }
                }
                else -> throw IllegalArgumentException("未知筛选条件 $op")
            }
        }

        private fun buildKeyValueNode(key: String, value: String): FilterNode? {
            return when (key) {
                "body" -> content.node("body", value)
                "reqbody", "requestbody" -> content.node("request_body", value)
                "resbody", "responsebody" -> content.node("response_body", value)
                "header", "headers" -> content.node("header", value)
                "reqheader" -> content.node("request_header", value)
                "resheader" -> content.node("response_header", value)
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
            require(warn == null) { "正则表达式无效，请检查括号和转义" }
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
                    require(start <= end) { "状态码区间起点不能大于终点" }
                    return FilterNode { flow, _ -> flow.status in start..end }
                }
            }
            // Comparison e.g. >=400, >399
            if (cleaned.startsWith(">") || cleaned.startsWith("<")) {
                return buildNumberMatcher(cleaned) { it.status.toLong() }
            }
            require(cleaned.any { it.isDigit() }) { "状态码应为数字、分组或区间" }
            // Exact or regex (e.g. 200 or 40[134])
            val exact = cleaned.toIntOrNull()
            if (exact != null) {
                require(exact in 100..599) { "请输入 100 至 599 的状态码" }
                return FilterNode { flow, _ -> flow.status == exact }
            }
            val m = compileSafe(cleaned, forceRegex = true)
            return FilterNode { flow, _ -> m.matches(flow.status.toString()) }
        }

        private fun buildNumberMatcher(expr: String, extractor: (FlowSummary) -> Long): FilterNode {
            val (op, numStr) = splitComparison(expr)
            val target = numStr.toLongOrNull() ?: throw IllegalArgumentException("请输入有效数字")
            return FilterNode { flow, _ -> compareLong(extractor(flow), op, target) }
        }

        private fun buildDurationMatcher(expr: String): FilterNode {
            val (op, rawNum) = splitComparison(expr)
            val lower = rawNum.lowercase().trim()
            val ms = when {
                lower.endsWith("ms") -> lower.removeSuffix("ms").toDoubleOrNull()?.toLong()
                lower.endsWith("s") -> lower.removeSuffix("s").toDoubleOrNull()?.times(1000.0)?.toLong()
                else -> lower.toDoubleOrNull()?.toLong()
            } ?: throw IllegalArgumentException("数值或单位无效")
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
            } ?: throw IllegalArgumentException("数值或单位无效")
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

    private val legacySize = Regex("""[<>=]=?[0-9]+(?:[.][0-9]+)?[kKmM]?[bB]?""")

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
                StringMatcher { target -> target.lowercase().contains(needle) } to "正则表达式无效"
            }
        }
        val needle = pattern.lowercase()
        return StringMatcher { target -> target.lowercase().contains(needle) } to null
    }
}
