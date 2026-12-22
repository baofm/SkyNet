package com.skynet.capture.core

import com.skynet.capture.data.model.FlowDetail
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

enum class BodyViewMode(val label: String) {
    JSON("JSON"),
    TEXT("Text"),
    HEX("Hex")
}

data class BodyCursor(
    val offset: Int = 0,
    val indent: Int = 0,
    val inString: Boolean = false,
    val escaped: Boolean = false
)

class BodyPreview(
    val text: String,
    val binary: Boolean,
    val json: Boolean,
    val truncated: Boolean,
    val storedBytes: Int,
    val grpc: GrpcBodyPreview? = null,
    private val expandedJson: String? = null
) {
    val jsonText: String get() = grpc?.json ?: expandedJson ?: text
    val defaultMode: BodyViewMode get() = if (binary && grpc?.json == null) BodyViewMode.HEX else BodyViewMode.JSON
}

class FormattedBodyResult(
    val chunks: List<String>,
    val nextPage: BodyCursor? = null,
    val hexBytesShown: Int = 0
)

object BodyFormatter {
    const val PAGE_CHARS: Int = 16 * 1024
    const val DEFAULT_HEX_BYTES: Int = 4096
    const val HEX_LOAD_STEP_BYTES: Int = 16 * 1024
    const val MAX_HEX_BYTES: Int = 128 * 1024
    const val MAX_CLIPBOARD_CHARS: Int = 256 * 1024
    private const val MAX_CAPTURE_BYTES = 1024 * 1024
    private const val MAX_GRPC_WIRE_BYTES = 2 * 1024 * 1024

    private const val MAX_LINES_PER_CHUNK = 24
    private const val MAX_CHARS_PER_CHUNK = 2048
    private const val MAX_SINGLE_LINE_CHARS = 1024
    private const val MAX_JSON_INDENT_LEVEL = 64

    private val timeFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    fun preparePreview(
        text: String,
        base64: String,
        isBinary: Boolean,
        textTruncated: Boolean?,
        wireSize: Long,
        headers: List<List<String>> = emptyList(),
        protobufMessage: ProtobufMessage? = null
    ): BodyPreview {
        val storedBytes = if (base64.isEmpty()) text.length else estimateBase64DecodedSize(base64)
        var truncated = textTruncated ?: (wireSize > storedBytes && base64.isNotEmpty())
        fun header(name: String): String? = headers.firstOrNull {
            it.firstOrNull()?.equals(name, ignoreCase = true) == true
        }?.getOrNull(1)
        val mime = header("content-type")?.substringBefore(';')?.trim()
        val grpcMime = mime.equals("application/grpc", true) || mime.equals("application/grpc+proto", true)
        if (base64.isNotEmpty() && grpcMime) {
            val (wire, total) = decodeBase64PrefixSafe(base64, MAX_GRPC_WIRE_BYTES)
            val grpc = GrpcBodyDecoder.decode(
                wire,
                header("grpc-encoding"),
                truncated || wireSize > storedBytes,
                protobufMessage,
                inputLimited = wire.isNotEmpty() && total > wire.size
            )
            return BodyPreview(text, isBinary, grpc.json != null, truncated, storedBytes, grpc)
        }
        val protobufMime = mime?.lowercase(Locale.ROOT) in setOf("application/protobuf", "application/x-protobuf", "application/vnd.google.protobuf")
        val emptyRawProtobuf = !grpcMime && protobufMessage != null && base64.isEmpty() && text.isEmpty() && wireSize == 0L && !truncated
        if (!grpcMime && (protobufMime || protobufMessage != null) && (base64.isNotEmpty() || emptyRawProtobuf)) {
            val (wire, total) = decodeBase64PrefixSafe(base64, MAX_CAPTURE_BYTES)
            val protobuf = GrpcBodyDecoder.decodeProtobuf(
                wire,
                truncated || wireSize > storedBytes,
                protobufMessage,
                inputLimited = wire.isNotEmpty() && total > wire.size
            )
            return BodyPreview(text, isBinary, protobuf.json != null, truncated, storedBytes, protobuf)
        }
        var source = text
        // Older daemons may mark a JSON prefix binary when the last UTF-8 character was cut.
        if (source.isEmpty() && base64.isNotEmpty() && (!isBinary || textTruncated == null)) {
            val inspect = !isBinary || looksLikeJson(
                decodeBase64PrefixSafe(base64, 1024).first.toString(Charsets.UTF_8), truncated = true
            )
            if (inspect) {
                val (bytes, total) = decodeBase64PrefixSafe(base64, MAX_CAPTURE_BYTES)
                truncated = truncated || total > bytes.size || (textTruncated == null && bytes.size == MAX_CAPTURE_BYTES)
                val decoder = Charsets.UTF_8.newDecoder()
                val chars = CharBuffer.allocate(bytes.size)
                val status = decoder.decode(ByteBuffer.wrap(bytes), chars, !truncated)
                if (!status.isError) {
                    chars.flip()
                    val decoded = chars.toString()
                    if (!isBinary || ('\u0000' !in decoded && looksLikeJson(decoded, truncated))) source = decoded
                }
            }
        }
        val isJson = looksLikeJson(source, truncated)
        val expanded = if (isJson) EncodedJsonPreview.expandDocument(source) else EncodedJsonPreview.value(source)?.toString()
        return BodyPreview(source, isBinary && source.isEmpty(), isJson || expanded != null, truncated, storedBytes, expandedJson = expanded)
    }

    fun formatBodyPage(
        body: BodyPreview,
        base64: String,
        mode: BodyViewMode,
        cursor: BodyCursor,
        maxHexBytes: Int
    ): FormattedBodyResult {
        if (body.text.isEmpty() && base64.isEmpty() && (mode != BodyViewMode.JSON || body.grpc?.json == null)) {
            return FormattedBodyResult(listOf("(Empty Body)"))
        }
        if (mode == BodyViewMode.HEX) {
            val limit = maxHexBytes.coerceIn(1, MAX_HEX_BYTES)
            val bytes = if (base64.isNotEmpty()) {
                decodeBase64PrefixSafe(base64, limit).first
            } else {
                val encoded = safeSubstring(body.text, limit).toByteArray(Charsets.UTF_8)
                if (encoded.size > limit) encoded.copyOf(limit) else encoded
            }
            val hex = formatHexDump(bytes, limit, body.storedBytes)
            return FormattedBodyResult(splitIntoRenderChunks(hex), hexBytesShown = bytes.size)
        }
        val grpc = body.grpc
        if (mode == BodyViewMode.JSON && grpc != null && grpc.json == null) return FormattedBodyResult(listOf(grpc.note))
        if (body.binary && (mode != BodyViewMode.JSON || grpc?.json == null)) {
            return FormattedBodyResult(listOf("二进制正文，请切换到 Hex 查看"))
        }
        val text = if (mode == BodyViewMode.JSON) body.jsonText else body.text
        if (text.isEmpty()) return FormattedBodyResult(listOf("(Empty Body)"))
        val (page, next) = if (mode == BodyViewMode.JSON && body.json) {
            formatJsonPage(text, cursor, PAGE_CHARS)
        } else {
            var end = cursor.offset + minOf(PAGE_CHARS, text.length - cursor.offset)
            if (end < text.length && Character.isHighSurrogate(text[end - 1])) end++
            text.substring(cursor.offset, end) to if (end < text.length) BodyCursor(end) else null
        }
        return FormattedBodyResult(splitIntoRenderChunks(page), next)
    }

    fun formatBody(
        text: String,
        base64: String,
        isBinary: Boolean,
        mode: BodyViewMode
    ): String {
        val hasBase64 = base64.isNotBlank()
        if (text.isEmpty() && !hasBase64) return "(Empty Body)"
        val totalBytesEstimate = if (hasBase64) estimateBase64DecodedSize(base64) else text.length
        return when (mode) {
            BodyViewMode.JSON -> {
                if (text.isEmpty() && isBinary) {
                    "(Binary payload: ${formatBytes(totalBytesEstimate.toLong())} — switch to Hex view)"
                } else {
                    val src = text.ifEmpty { decodeBase64Safe(base64).toString(Charsets.UTF_8) }
                    prettyPrintJson(src)
                }
            }
            BodyViewMode.TEXT -> {
                if (isBinary && text.isEmpty()) {
                    "(Binary payload: ${formatBytes(totalBytesEstimate.toLong())} — switch to Hex view)"
                } else {
                    text.ifEmpty { decodeBase64Safe(base64).toString(Charsets.UTF_8) }
                }
            }
            BodyViewMode.HEX -> {
                val (bytes, totalBytes) = if (hasBase64) {
                    decodeBase64PrefixSafe(base64, DEFAULT_HEX_BYTES)
                } else {
                    val prefix = if (text.length > DEFAULT_HEX_BYTES) safeSubstring(text, DEFAULT_HEX_BYTES) else text
                    val encoded = prefix.toByteArray(Charsets.UTF_8)
                    val capped = if (encoded.size > DEFAULT_HEX_BYTES) encoded.copyOf(DEFAULT_HEX_BYTES) else encoded
                    capped to maxOf(text.length, encoded.size)
                }
                formatHexDump(bytes, maxBytes = DEFAULT_HEX_BYTES, totalBytes = totalBytes)
            }
        }
    }

    fun prettyPrintJson(raw: String, maxOutputChars: Int = Int.MAX_VALUE): String {
        if (raw.isBlank()) return "(Empty Body)"
        if (!looksLikeJson(raw)) {
            return if (raw.length > maxOutputChars) safeSubstring(raw, maxOutputChars) else raw
        }
        return prettyPrintJsonFast(raw, maxOutputChars).first
    }

    /**
     * O(1)-memory check whether a string starts like a JSON object or array
     * without allocating a trimmed copy of the entire string.
     */
    fun looksLikeJson(raw: String, truncated: Boolean = false): Boolean {
        val len = raw.length
        var i = if (raw.startsWith('\uFEFF')) 1 else 0
        while (i < len && raw[i].isWhitespace()) i++
        if (i >= len) return false
        val first = raw[i]
        if (first != '{' && first != '[') return false

        // Peek next non-whitespace char to avoid misclassifying JS/CSS blocks like "{ color: red }"
        var j = i + 1
        while (j < len && raw[j].isWhitespace()) j++
        if (j >= len) return false
        val next = raw[j]
        val startsValid = when (first) {
            '{' -> next == '"' || next == '}'
            '[' -> next == ']' || next == '{' || next == '[' || next == '"' ||
                next == '-' || next in '0'..'9' || next == 't' || next == 'f' || next == 'n'
            else -> false
        }
        if (!startsValid) return false
        if (truncated) return true

        // For non-truncated payloads (< 512KB), require a matching closing bracket so plain logs
        // such as "[2026-12-11] INFO ..." are not misformatted as JSON.
        var end = len - 1
        while (end > i && raw[end].isWhitespace()) end--
        val expectedClose = if (first == '{') '}' else ']'
        if (raw[end] == expectedClose) return true

        // Allow truncated huge JSON (e.g., daemon 1 MiB body cap) if the opening structure matches JSON
        if (len < 512 * 1024) return false
        return if (first == '{') {
            next == '"'
        } else {
            next == '{' || next == '[' || next == '"'
        }
    }

    /**
     * Single-pass streaming JSON pretty-printer with zero AST allocation and early-stop support.
     * Also formats truncated large JSON payloads gracefully instead of falling back to an
     * unbroken 1MB single line.
     */
    fun prettyPrintJsonFast(raw: String, maxOutputChars: Int = Int.MAX_VALUE): Pair<String, Boolean> {
        val (page, next) = formatJsonPage(raw, BodyCursor(), maxOutputChars)
        return page to (next != null)
    }

    internal fun formatJsonPage(raw: String, cursor: BodyCursor, maxOutputChars: Int): Pair<String, BodyCursor?> {
        val len = raw.length
        var start = cursor.offset
        if (start == 0) {
            if (raw.startsWith('\uFEFF')) start++
            while (start < len && raw[start].isWhitespace()) start++
            if (start >= len) return "(Empty Body)" to null
        }

        val initialCap = minOf(maxOf(256, len - start + (len - start) / 4), minOf(maxOutputChars, 256 * 1024))
        val sb = StringBuilder(initialCap)
        var indent = cursor.indent
        var inString = cursor.inString
        var escaped = cursor.escaped

        var i = start
        while (i < len) {
            if (sb.length >= maxOutputChars && !(sb.isNotEmpty() && Character.isHighSurrogate(sb[sb.length - 1]))) {
                if (!inString) while (i < len && raw[i].isWhitespace()) i++
                val next = if (i < len) BodyCursor(i, indent, inString, escaped) else null
                return sb.toString() to next
            }
            val c = raw[i]
            if (inString) {
                sb.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                i++
                continue
            }

            when (c) {
                '"' -> {
                    inString = true
                    sb.append(c)
                }
                '{', '[' -> {
                    sb.append(c)
                    // Keep empty "{}" / "[]" compact
                    var nextIdx = i + 1
                    while (nextIdx < len && raw[nextIdx].isWhitespace()) nextIdx++
                    val expectedClose = if (c == '{') '}' else ']'
                    if (nextIdx < len && raw[nextIdx] == expectedClose) {
                        sb.append(expectedClose)
                        i = nextIdx + 1
                        continue
                    }
                    indent++
                    sb.append('\n')
                    appendIndent(sb, indent)
                }
                '}', ']' -> {
                    if (indent > 0) indent--
                    sb.append('\n')
                    appendIndent(sb, indent)
                    sb.append(c)
                }
                ',' -> {
                    sb.append(",\n")
                    appendIndent(sb, indent)
                }
                ':' -> {
                    sb.append(": ")
                }
                ' ', '\t', '\r', '\n' -> {
                    // skip insignificant whitespace outside strings
                }
                else -> {
                    sb.append(c)
                }
            }
            i++
        }

        return sb.toString() to null
    }

    private fun appendIndent(sb: StringBuilder, level: Int) {
        val clamped = level.coerceIn(0, MAX_JSON_INDENT_LEVEL)
        repeat(clamped) { sb.append("  ") }
    }

    /**
     * Split potentially huge text into small chunks (bounded by line count, char count,
     * and single-line length) so Compose LazyColumn only measures & draws visible chunks.
     */
    fun splitIntoRenderChunks(
        text: String,
        maxLinesPerChunk: Int = MAX_LINES_PER_CHUNK,
        maxCharsPerChunk: Int = MAX_CHARS_PER_CHUNK,
        maxSingleLineChars: Int = MAX_SINGLE_LINE_CHARS
    ): List<String> {
        if (text.isEmpty()) return listOf("")
        if (text.length <= maxSingleLineChars && text.count { it == '\n' } < maxLinesPerChunk) {
            return listOf(text)
        }

        val chunks = ArrayList<String>((text.length / maxCharsPerChunk).coerceAtLeast(4))
        val len = text.length
        var chunkStart = 0
        var lineCount = 0
        var lineStart = 0
        var i = 0

        while (i < len) {
            val c = text[i]
            if (c == '\n') {
                lineCount++
                val chunkLen = i - chunkStart
                if (lineCount >= maxLinesPerChunk || chunkLen >= maxCharsPerChunk) {
                    chunks.add(text.substring(chunkStart, i))
                    chunkStart = i + 1
                    lineStart = chunkStart
                    lineCount = 0
                } else {
                    lineStart = i + 1
                }
                i++
                continue
            }

            // Guard against ultra-long minified single lines (e.g. 1MB JS/HTML/Base64 without '\n')
            val currentLineLen = i - lineStart + 1
            val currentChunkLen = i - chunkStart + 1
            if (currentLineLen >= maxSingleLineChars || currentChunkLen >= maxCharsPerChunk) {
                var cut = i + 1
                if (cut < len && Character.isHighSurrogate(text[cut - 1])) {
                    cut++
                }
                chunks.add(text.substring(chunkStart, cut.coerceAtMost(len)))
                chunkStart = cut.coerceAtMost(len)
                lineStart = chunkStart
                lineCount = 0
                i = chunkStart
                continue
            }
            i++
        }

        if (chunkStart < len) {
            chunks.add(text.substring(chunkStart, len))
        }
        return if (chunks.isEmpty()) listOf("") else chunks
    }

    fun formatHexDump(
        bytes: ByteArray,
        maxBytes: Int = DEFAULT_HEX_BYTES,
        totalBytes: Int = bytes.size
    ): String {
        if (bytes.isEmpty()) return "(Empty)"
        val limit = minOf(bytes.size, maxBytes)
        val lines = (limit + 15) / 16
        val sb = StringBuilder(lines * 80)
        var offset = 0
        while (offset < limit) {
            sb.append(String.format(Locale.US, "%08X  ", offset))
            val lineEnd = minOf(offset + 16, limit)
            for (i in offset until offset + 16) {
                if (i < lineEnd) {
                    sb.append(String.format(Locale.US, "%02X ", bytes[i].toInt() and 0xFF))
                } else {
                    sb.append("   ")
                }
                if (i == offset + 7) sb.append(' ')
            }
            sb.append(" |")
            for (i in offset until lineEnd) {
                val b = bytes[i].toInt() and 0xFF
                sb.append(if (b in 32..126) b.toChar() else '.')
            }
            sb.append("|\n")
            offset += 16
        }
        val effectiveTotal = maxOf(totalBytes, bytes.size)
        if (effectiveTotal > limit) {
            sb.append("... (${effectiveTotal - limit} more bytes truncated)")
        }
        return sb.toString().trimEnd()
    }

    /**
     * Estimate decoded byte size of a Base64 string without allocating a decoded ByteArray.
     */
    fun estimateBase64DecodedSize(base64: String): Int {
        if (base64.isEmpty()) return 0
        var validChars = 0
        var padding = 0
        for (idx in base64.indices) {
            when (val ch = base64[idx]) {
                ' ', '\n', '\r', '\t' -> continue
                '=' -> {
                    validChars++
                    padding++
                }
                else -> validChars++
            }
        }
        if (validChars == 0) return 0
        return ((validChars / 4) * 3 - padding).coerceAtLeast(0)
    }

    /**
     * Decode at most [maxBytes] bytes from a Base64 string without decoding the full payload.
     * Returns (decodedPrefix, estimatedTotalBytes).
     */
    fun decodeBase64PrefixSafe(base64: String, maxBytes: Int): Pair<ByteArray, Int> {
        if (base64.isBlank() || maxBytes <= 0) return ByteArray(0) to 0
        val totalEstimated = estimateBase64DecodedSize(base64)
        val neededB64CharsLong = ((maxBytes.toLong() + 2L) / 3L) * 4L

        if (base64.length.toLong() <= neededB64CharsLong + 64L) {
            val all = decodeBase64Safe(base64)
            val prefix = if (all.size > maxBytes) all.copyOf(maxBytes) else all
            return prefix to all.size
        }

        val neededB64Chars = neededB64CharsLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val sb = StringBuilder(neededB64Chars)
        for (idx in base64.indices) {
            val ch = base64[idx]
            if (ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t') continue
            sb.append(ch)
            if (sb.length == neededB64Chars) break
        }
        val alignedLen = (sb.length / 4) * 4
        if (alignedLen == 0) return ByteArray(0) to totalEstimated
        val decoded = decodeBase64Safe(sb.substring(0, alignedLen))
        val prefix = if (decoded.size > maxBytes) decoded.copyOf(maxBytes) else decoded
        return prefix to maxOf(totalEstimated, prefix.size)
    }

    fun decodeBase64Safe(base64: String): ByteArray {
        if (base64.isBlank()) return ByteArray(0)
        return try {
            Base64.getMimeDecoder().decode(base64)
        } catch (_: Exception) {
            ByteArray(0)
        }
    }

    fun encodeBase64(text: String): String {
        if (text.isEmpty()) return ""
        return Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
    }

    fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "${bytes}B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.2fMB", bytes / (1024.0 * 1024.0))
        }
    }

    fun formatTimestamp(timestampMs: Long): String {
        if (timestampMs <= 0L) return "--:--:--"
        return timeFormatThreadLocal.get()!!.format(Date(timestampMs))
    }

    fun buildCurlCommand(flow: FlowDetail): String {
        val sb = StringBuilder()
        sb.append("curl -X ${flow.method} '${shellEscape(flow.url)}'")
        for (pair in flow.reqHeaders) {
            val k = pair.getOrNull(0) ?: continue
            val v = pair.getOrNull(1) ?: ""
            if (k.equals("host", ignoreCase = true) || k.equals("content-length", ignoreCase = true)) {
                continue
            }
            sb.append(" \\\n  -H '${shellEscape("$k: $v")}'")
        }
        if (flow.reqBodyText.isNotEmpty() && !flow.reqIsBinary) {
            sb.append(" \\\n  --data-raw '${shellEscape(flow.reqBodyText)}'")
        }
        return sb.toString()
    }

    fun buildPythonRequestsSnippet(flow: FlowDetail): String {
        val sb = StringBuilder()
        sb.append("import requests\n\n")
        sb.append("url = \"${escapeDoubleQuotes(flow.url)}\"\n")
        val filteredHeaders = flow.reqHeaders.filter { pair ->
            val k = pair.getOrNull(0).orEmpty()
            k.isNotEmpty() && !k.equals("host", true) && !k.equals("content-length", true)
        }
        if (filteredHeaders.isNotEmpty()) {
            sb.append("headers = {\n")
            for (pair in filteredHeaders) {
                val k = escapeDoubleQuotes(pair.getOrNull(0).orEmpty())
                val v = escapeDoubleQuotes(pair.getOrNull(1).orEmpty())
                sb.append("    \"$k\": \"$v\",\n")
            }
            sb.append("}\n")
        }
        val hasBody = flow.reqBodyText.isNotEmpty() && !flow.reqIsBinary
        if (hasBody) {
            sb.append("data = \"\"\"${flow.reqBodyText.replace("\"\"\"", "\\\"\\\"\\\"")}\"\"\"\n")
        }
        sb.append("resp = requests.request(\"${flow.method}\", url")
        if (filteredHeaders.isNotEmpty()) sb.append(", headers=headers")
        if (hasBody) sb.append(", data=data.encode(\"utf-8\")")
        sb.append(")\nprint(resp.status_code, resp.text)\n")
        return sb.toString()
    }

    fun buildOkHttpKotlinSnippet(flow: FlowDetail): String {
        val sb = StringBuilder()
        sb.append("val client = OkHttpClient()\n")
        val hasBody = flow.reqBodyText.isNotEmpty() && !flow.reqIsBinary
        if (hasBody) {
            val ct = flow.reqHeaders.firstOrNull { it.getOrNull(0)?.equals("content-type", true) == true }
                ?.getOrNull(1) ?: "application/json; charset=utf-8"
            sb.append("val mediaType = \"${escapeDoubleQuotes(ct)}\".toMediaTypeOrNull()\n")
            sb.append("val body = \"${escapeDoubleQuotes(flow.reqBodyText)}\".toRequestBody(mediaType)\n")
        }
        sb.append("val request = Request.Builder()\n")
        sb.append("    .url(\"${escapeDoubleQuotes(flow.url)}\")\n")
        for (pair in flow.reqHeaders) {
            val k = pair.getOrNull(0) ?: continue
            val v = pair.getOrNull(1) ?: ""
            if (k.equals("host", true) || k.equals("content-length", true)) continue
            sb.append("    .addHeader(\"${escapeDoubleQuotes(k)}\", \"${escapeDoubleQuotes(v)}\")\n")
        }
        if (hasBody) {
            sb.append("    .method(\"${flow.method}\", body)\n")
        } else if (flow.method.equals("GET", true)) {
            sb.append("    .get()\n")
        } else {
            sb.append("    .method(\"${flow.method}\", null)\n")
        }
        sb.append("    .build()\n")
        sb.append("val response = client.newCall(request).execute()\n")
        return sb.toString()
    }

    fun buildHttpieCommand(flow: FlowDetail): String {
        val sb = StringBuilder()
        sb.append("http ${flow.method} '${shellEscape(flow.url)}'")
        for (pair in flow.reqHeaders) {
            val k = pair.getOrNull(0) ?: continue
            val v = pair.getOrNull(1) ?: ""
            if (k.equals("host", true) || k.equals("content-length", true)) continue
            sb.append(" \\\n  '${shellEscape("$k:$v")}'")
        }
        if (flow.reqBodyText.isNotEmpty() && !flow.reqIsBinary) {
            return "printf '%s' '${shellEscape(flow.reqBodyText)}' | $sb"
        }
        return sb.toString()
    }

    fun parseQueryParams(path: String): List<Pair<String, String>> {
        val idx = path.indexOf('?')
        if (idx < 0 || idx == path.lastIndex) return emptyList()
        val qs = path.substring(idx + 1).substringBefore('#')
        if (qs.isBlank()) return emptyList()
        return qs.split('&').filter { it.isNotEmpty() }.map { pair ->
            val eq = pair.indexOf('=')
            val rawK = if (eq >= 0) pair.substring(0, eq) else pair
            val rawV = if (eq >= 0) pair.substring(eq + 1) else ""
            decodeUrlComponent(rawK) to decodeUrlComponent(rawV)
        }
    }

    fun parseCookies(headers: List<List<String>>, isResponse: Boolean): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        if (isResponse) {
            for (pair in headers) {
                if (pair.getOrNull(0)?.equals("set-cookie", ignoreCase = true) == true) {
                    val value = pair.getOrNull(1).orEmpty().trim()
                    val firstPart = value.substringBefore(';').trim()
                    val eq = firstPart.indexOf('=')
                    if (eq > 0) {
                        val attrs = value.substringAfter(';', "").trim()
                        val displayVal = if (attrs.isNotEmpty()) "${firstPart.substring(eq + 1)}  ($attrs)" else firstPart.substring(eq + 1)
                        result += firstPart.substring(0, eq).trim() to displayVal
                    }
                }
            }
        } else {
            for (pair in headers) {
                if (pair.getOrNull(0)?.equals("cookie", ignoreCase = true) == true) {
                    val raw = pair.getOrNull(1).orEmpty()
                    for (part in raw.split(';')) {
                        val trimmed = part.trim()
                        val eq = trimmed.indexOf('=')
                        if (eq > 0) {
                            result += trimmed.substring(0, eq).trim() to trimmed.substring(eq + 1).trim()
                        }
                    }
                }
            }
        }
        return result
    }

    private fun decodeUrlComponent(s: String): String {
        return try {
            java.net.URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }

    private fun escapeDoubleQuotes(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")

    private fun safeSubstring(s: String, maxChars: Int): String {
        if (s.length <= maxChars) return s
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(s[end - 1])) {
            end--
        }
        return s.substring(0, end)
    }

    private fun shellEscape(input: String): String = input.replace("'", "'\\''")
}
