package com.skynet.capture.core

import android.util.Base64
import com.skynet.capture.data.model.FlowDetail
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BodyViewMode(val label: String) {
    JSON("JSON"),
    TEXT("Text"),
    HEX("Hex")
}

data class FormattedBodyResult(
    val mode: BodyViewMode,
    val chunks: List<String>,
    val totalChars: Int,
    val displayedChars: Int,
    val isTruncated: Boolean,
    val totalBytesEstimate: Int,
    val isJsonFormatted: Boolean = false
)

object BodyFormatter {
    const val DEFAULT_PREVIEW_CHARS: Int = 64 * 1024
    const val PREVIEW_LOAD_STEP_CHARS: Int = 128 * 1024
    const val DEFAULT_HEX_BYTES: Int = 4096
    const val HEX_LOAD_STEP_BYTES: Int = 16 * 1024
    const val MAX_HEX_BYTES: Int = 128 * 1024
    const val MAX_CLIPBOARD_CHARS: Int = 256 * 1024

    private const val MAX_LINES_PER_CHUNK = 24
    private const val MAX_CHARS_PER_CHUNK = 2048
    private const val MAX_SINGLE_LINE_CHARS = 1024
    private const val MAX_JSON_INDENT_LEVEL = 64

    private val timeFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    }

    /**
     * Format body for virtualized LazyColumn rendering.
     * Safe to run on a background thread (Dispatchers.Default); avoids unnecessary full Base64
     * decoding and huge JSON AST allocations, and splits output into small render chunks.
     */
    fun formatBodyChunked(
        text: String,
        base64: String,
        isBinary: Boolean,
        mode: BodyViewMode,
        maxDisplayChars: Int = DEFAULT_PREVIEW_CHARS,
        maxHexBytes: Int = DEFAULT_HEX_BYTES
    ): FormattedBodyResult {
        val hasBase64 = base64.isNotBlank()
        if (text.isEmpty() && !hasBase64) {
            return FormattedBodyResult(
                mode = mode,
                chunks = listOf("(Empty Body)"),
                totalChars = 0,
                displayedChars = 0,
                isTruncated = false,
                totalBytesEstimate = 0
            )
        }

        val totalBytesEstimate = if (hasBase64) {
            estimateBase64DecodedSize(base64)
        } else {
            text.length
        }

        return when (mode) {
            BodyViewMode.JSON -> {
                if (text.isEmpty() && isBinary) {
                    val msg = "(Binary payload: ${formatBytes(totalBytesEstimate.toLong())} — switch to Hex view)"
                    return FormattedBodyResult(
                        mode = mode,
                        chunks = listOf(msg),
                        totalChars = msg.length,
                        displayedChars = msg.length,
                        isTruncated = false,
                        totalBytesEstimate = totalBytesEstimate
                    )
                }
                val src = text.ifEmpty {
                    decodeBase64PrefixSafe(base64, maxDisplayChars).first.toString(Charsets.UTF_8)
                }
                val srcTruncatedByDecode = text.isEmpty() && totalBytesEstimate > maxDisplayChars
                if (src.isBlank()) {
                    return FormattedBodyResult(
                        mode = mode,
                        chunks = listOf("(Empty Body)"),
                        totalChars = 0,
                        displayedChars = 0,
                        isTruncated = false,
                        totalBytesEstimate = totalBytesEstimate
                    )
                }

                if (looksLikeJson(src)) {
                    val (formatted, truncatedByFormat) = prettyPrintJsonFast(src, maxOutputChars = maxDisplayChars)
                    val truncated = truncatedByFormat || srcTruncatedByDecode
                    val totalApprox = if (truncated) maxOf(src.length, formatted.length) else formatted.length
                    FormattedBodyResult(
                        mode = mode,
                        chunks = splitIntoRenderChunks(formatted),
                        totalChars = totalApprox,
                        displayedChars = formatted.length,
                        isTruncated = truncated,
                        totalBytesEstimate = totalBytesEstimate,
                        isJsonFormatted = true
                    )
                } else {
                    val truncated = src.length > maxDisplayChars || srcTruncatedByDecode
                    val displayed = if (src.length > maxDisplayChars) {
                        safeSubstring(src, maxDisplayChars)
                    } else {
                        src
                    }
                    FormattedBodyResult(
                        mode = mode,
                        chunks = splitIntoRenderChunks(displayed),
                        totalChars = if (srcTruncatedByDecode) totalBytesEstimate else src.length,
                        displayedChars = displayed.length,
                        isTruncated = truncated,
                        totalBytesEstimate = totalBytesEstimate,
                        isJsonFormatted = false
                    )
                }
            }

            BodyViewMode.TEXT -> {
                if (isBinary && text.isEmpty()) {
                    val msg = "(Binary payload: ${formatBytes(totalBytesEstimate.toLong())} — switch to Hex view)"
                    return FormattedBodyResult(
                        mode = mode,
                        chunks = listOf(msg),
                        totalChars = msg.length,
                        displayedChars = msg.length,
                        isTruncated = false,
                        totalBytesEstimate = totalBytesEstimate
                    )
                }
                val src = text.ifEmpty {
                    decodeBase64PrefixSafe(base64, maxDisplayChars).first.toString(Charsets.UTF_8)
                }
                val srcTruncatedByDecode = text.isEmpty() && totalBytesEstimate > maxDisplayChars
                val truncated = src.length > maxDisplayChars || srcTruncatedByDecode
                val displayed = if (src.length > maxDisplayChars) {
                    safeSubstring(src, maxDisplayChars)
                } else {
                    src
                }
                FormattedBodyResult(
                    mode = mode,
                    chunks = splitIntoRenderChunks(displayed),
                    totalChars = if (srcTruncatedByDecode) totalBytesEstimate else src.length,
                    displayedChars = displayed.length,
                    isTruncated = truncated,
                    totalBytesEstimate = totalBytesEstimate
                )
            }

            BodyViewMode.HEX -> {
                val effectiveLimit = maxHexBytes.coerceAtMost(MAX_HEX_BYTES)
                val (bytes, totalBytes) = if (hasBase64) {
                    decodeBase64PrefixSafe(base64, effectiveLimit)
                } else {
                    val prefix = if (text.length > effectiveLimit) safeSubstring(text, effectiveLimit) else text
                    val encoded = prefix.toByteArray(Charsets.UTF_8)
                    val capped = if (encoded.size > effectiveLimit) encoded.copyOf(effectiveLimit) else encoded
                    capped to maxOf(text.length, encoded.size)
                }
                val hex = formatHexDump(bytes, maxBytes = effectiveLimit, totalBytes = totalBytes)
                val truncated = totalBytes > bytes.size
                FormattedBodyResult(
                    mode = mode,
                    chunks = splitIntoRenderChunks(hex),
                    totalChars = hex.length,
                    displayedChars = bytes.size,
                    isTruncated = truncated,
                    totalBytesEstimate = totalBytes
                )
            }
        }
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
    fun looksLikeJson(raw: String): Boolean {
        val len = raw.length
        var i = 0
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
        val len = raw.length
        var start = 0
        while (start < len && raw[start].isWhitespace()) start++
        if (start >= len) return "(Empty Body)" to false

        val initialCap = minOf(maxOf(256, len - start + (len - start) / 4), minOf(maxOutputChars, 256 * 1024))
        val sb = StringBuilder(initialCap)
        var indent = 0
        var inString = false
        var escaped = false
        var truncated = false

        var i = start
        while (i < len) {
            if (sb.length >= maxOutputChars && !(sb.isNotEmpty() && Character.isHighSurrogate(sb[sb.length - 1]))) {
                truncated = true
                break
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

        return sb.toString() to truncated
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
            Base64.decode(base64, Base64.DEFAULT)
        } catch (_: Exception) {
            ByteArray(0)
        }
    }

    fun encodeBase64(text: String): String {
        if (text.isEmpty()) return ""
        return Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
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
