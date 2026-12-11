package com.skynet.capture.core

import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.CharacterCodingException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object EncodedJsonPreview {
    private const val MAX_FIELD_CHARS = 256 * 1024
    private val encodedOpening = Regex("%(?:25)?(?:7b|5b)", RegexOption.IGNORE_CASE)

    /** Scan only complete string values. The containing document can be a large, truncated capture. */
    fun expandDocument(raw: String, embeddedStrings: Boolean = true): String? {
        if (!encodedOpening.containsMatchIn(raw)) return null
        var result: StringBuilder? = null
        var copied = 0
        var i = 0
        while (i < raw.length) {
            if (raw[i++] != '"') continue
            val start = i - 1
            var percent = false
            while (i < raw.length && raw[i] != '"') {
                when (raw[i++]) {
                    '\\' -> if (i < raw.length) i++
                    '%' -> percent = true
                }
            }
            if (i == raw.length) break
            i++
            if (!percent || i - start > MAX_FIELD_CHARS) continue
            var after = i
            while (after < raw.length && raw[after].isWhitespace()) after++
            if (raw.getOrNull(after) == ':') continue
            val text = try {
                Json.decodeFromString<String>(raw.substring(start, i))
            } catch (_: SerializationException) {
                continue
            }
            val expanded = value(text, embeddedStrings) ?: continue
            if (result == null) result = StringBuilder(raw.length)
            result.append(raw, copied, start).append(expanded)
            copied = i
        }
        return result?.append(raw, copied, raw.length)?.toString()
    }

    fun value(text: String, embeddedStrings: Boolean = true): JsonElement? {
        if (text.length > MAX_FIELD_CHARS || !encodedOpening.containsMatchIn(text)) return null
        val start = text.trimStart()
        if (encodedOpening.matchesAt(start, 0)) return encodedContainer(start)
        if (start.startsWith('{') || start.startsWith('[')) {
            if (!embeddedStrings) return null
            val expanded = expandDocument(start, embeddedStrings = false) ?: return null
            return parseContainer(expanded)
        }
        if ('?' !in text) return null
        val uri = try { URI(text) } catch (_: URISyntaxException) { return null }
        val query = uri.rawQuery ?: return null
        val params = query.split('&', limit = 129)
        if (params.size > 128) return null
        val grouped = linkedMapOf<String, MutableList<JsonElement>>()
        var structured = false
        for (param in params) {
            val name = percentDecode(param.substringBefore('=')) ?: return null
            val rawValue = param.substringAfter('=', "")
            val container = encodedContainer(rawValue)
            if (container != null) structured = true
            val display = when {
                container != null -> container
                encodedOpening.matchesAt(rawValue, 0) -> JsonPrimitive(rawValue)
                '=' !in param -> JsonNull
                else -> JsonPrimitive(percentDecode(rawValue) ?: return null)
            }
            grouped.getOrPut(name) { mutableListOf() }.add(display)
        }
        if (!structured) return null
        return buildJsonObject {
            put("url", text.substringBefore('?'))
            put("query", JsonObject(grouped.mapValues { (_, values) -> values.singleOrNull() ?: JsonArray(values) }))
            uri.rawFragment?.let { put("fragment", it) }
        }
    }

    private fun encodedContainer(text: String): JsonElement? {
        if (!encodedOpening.matchesAt(text, 0)) return null
        val once = percentDecode(text) ?: return null
        val decoded = if (encodedOpening.matchesAt(once, 0)) percentDecode(once) ?: return null else once
        return parseContainer(decoded)
    }

    private fun percentDecode(text: String): String? {
        if ('%' !in text) return text
        // Decode %HH bytes in place, leaving literal '+' and existing Unicode untouched.
        val bytes = text.toByteArray(Charsets.UTF_8)
        var read = 0
        var written = 0
        while (read < bytes.size) {
            var byte = bytes[read++]
            if (byte == '%'.code.toByte()) {
                if (bytes.size - read < 2) return null
                val high = bytes[read++].toInt().toChar().digitToIntOrNull(16) ?: return null
                val low = bytes[read++].toInt().toChar().digitToIntOrNull(16) ?: return null
                byte = (high * 16 + low).toByte()
            }
            bytes[written++] = byte
        }
        return try { bytes.decodeToString(0, written, throwOnInvalidSequence = true) }
        catch (_: CharacterCodingException) { null }
    }

    private fun parseContainer(text: String): JsonElement? {
        if (text.length > MAX_FIELD_CHARS || (!text.startsWith('{') && !text.startsWith('['))) return null
        // Bound both nesting and element allocations before invoking the JSON tree parser.
        var depth = 0
        var elements = 0
        var quoted = false
        var i = 0
        while (i < text.length) {
            when (text[i++]) {
                '"' -> quoted = !quoted
                '\\' -> if (quoted && i < text.length) i++
                '{', '[' -> if (!quoted) { depth++; elements++ }
                '}', ']' -> if (!quoted) depth--
                ',' -> if (!quoted) elements++
            }
            if (depth !in 0..32 || elements > 8192) return null
        }
        if (quoted || depth != 0) return null
        return try { Json.parseToJsonElement(text) } catch (_: SerializationException) { null }
    }
}
