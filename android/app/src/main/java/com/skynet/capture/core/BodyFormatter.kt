package com.skynet.capture.core

import android.util.Base64
import com.skynet.capture.data.model.FlowDetail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BodyViewMode(val label: String) {
    JSON("JSON"),
    TEXT("Text"),
    HEX("Hex")
}

object BodyFormatter {
    private val prettyJson = Json {
        prettyPrint = true
        isLenient = true
    }

    fun formatBody(
        text: String,
        base64: String,
        isBinary: Boolean,
        mode: BodyViewMode
    ): String {
        val rawBytes = decodeBase64Safe(base64)
        if (text.isEmpty() && rawBytes.isEmpty()) {
            return "(Empty Body)"
        }
        return when (mode) {
            BodyViewMode.JSON -> {
                val src = text.ifEmpty {
                    if (isBinary) return "(Binary payload: ${rawBytes.size} bytes — switch to Hex view)"
                    rawBytes.toString(Charsets.UTF_8)
                }
                prettyPrintJson(src)
            }
            BodyViewMode.TEXT -> {
                if (isBinary && text.isEmpty()) {
                    "(Binary payload: ${rawBytes.size} bytes — switch to Hex view)"
                } else {
                    text.ifEmpty { rawBytes.toString(Charsets.UTF_8) }
                }
            }
            BodyViewMode.HEX -> {
                val bytes = if (rawBytes.isNotEmpty()) rawBytes else text.toByteArray(Charsets.UTF_8)
                formatHexDump(bytes)
            }
        }
    }

    fun prettyPrintJson(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "(Empty Body)"
        return try {
            val element: JsonElement = prettyJson.parseToJsonElement(trimmed)
            prettyJson.encodeToString(JsonElement.serializer(), element)
        } catch (_: Exception) {
            raw
        }
    }

    fun formatHexDump(bytes: ByteArray, maxBytes: Int = 4096): String {
        if (bytes.isEmpty()) return "(Empty)"
        val limit = minOf(bytes.size, maxBytes)
        val sb = StringBuilder()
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
        if (bytes.size > maxBytes) {
            sb.append("... (${bytes.size - maxBytes} more bytes truncated)")
        }
        return sb.toString().trimEnd()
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
        val sdf = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return sdf.format(Date(timestampMs))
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

    private fun shellEscape(input: String): String = input.replace("'", "'\\''")
}
