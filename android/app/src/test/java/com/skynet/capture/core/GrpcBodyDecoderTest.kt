package com.skynet.capture.core

import com.google.protobuf.CodedOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.GZIPOutputStream

class GrpcBodyDecoderTest {
    private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        CodedOutputStream.newInstance(bytes).apply { write(); flush() }
        return bytes.toByteArray()
    }

    private fun frame(data: ByteArray, compressed: Boolean): ByteArray {
        val payload = if (compressed) ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write(data) }
        }.toByteArray() else data
        return ByteBuffer.allocate(5 + payload.size)
            .put(if (compressed) 1.toByte() else 0.toByte()).putInt(payload.size).put(payload).array()
    }

    @Test
    fun existingBinaryCaptureSupportsJsonPagingAndOriginalHex() {
        val nested = message { writeString(1, "搜索"); writeUInt64(7, -1L) }
        val wire = frame(message {
            writeByteArray(4, nested)
            writeByteArray(4, nested)
            writeString(8, "你好".repeat(12000))
        }, true)
        val encoded = Base64.getEncoder().encodeToString(wire)
        val headers = listOf(listOf("Content-Type", "application/grpc; charset=utf-8"), listOf("Grpc-Encoding", "gzip"))
        val body = BodyFormatter.preparePreview("", encoded, true, null, wire.size.toLong(), headers)
        assertEquals(BodyViewMode.JSON, body.defaultMode)
        val parsed = Json.parseToJsonElement(body.jsonText).jsonObject
        val repeated = parsed.getValue("4").jsonArray
        assertEquals(2, repeated.size)
        assertEquals("搜索", repeated[0].jsonObject.getValue("1").jsonPrimitive.content)
        assertEquals("18446744073709551615", repeated[0].jsonObject.getValue("7").jsonPrimitive.content)
        val page = BodyFormatter.formatBodyPage(body, encoded, BodyViewMode.JSON, BodyCursor(), 16)
        assertNotNull(page.nextPage)
        assertTrue(page.chunks.first().contains("\"4\""))
        val hex = BodyFormatter.formatBodyPage(body, encoded, BodyViewMode.HEX, BodyCursor(), 16)
        assertTrue(hex.chunks.first().contains("00000000  01"))
        val binary = BodyFormatter.preparePreview("", encoded, true, null, wire.size.toLong())
        assertEquals(BodyViewMode.HEX, binary.defaultMode)
    }

    @Test
    fun encodedJsonQueryParametersExpandInsideCompressedProtobufStrings() {
        val payload = Json.parseToJsonElement("""{"title":"搜索 C++","cid":42}""")
        val encoded = URLEncoder.encode(payload.toString(), "UTF-8").replace("+", "%20")
        val url = "bilibili://video/42?player_preload=$encoded&report_flow_data=%7B%22from%22%3A%22search%22%7D"
        val nested = message {
            writeString(1, url)
            writeString(25, buildJsonObject { put("link", url) }.toString())
        }
        val wire = frame(message { writeByteArray(4, nested) }, true)
        val base64 = Base64.getEncoder().encodeToString(wire)
        val headers = listOf(listOf("content-type", "application/grpc"), listOf("grpc-encoding", "gzip"))
        val body = BodyFormatter.preparePreview("", base64, true, null, wire.size.toLong(), headers)
        val fields = Json.parseToJsonElement(body.jsonText).jsonObject.getValue("4").jsonObject
        val direct = fields.getValue("1").jsonObject
        assertEquals(payload, direct.getValue("query").jsonObject["player_preload"])
        assertEquals(JsonPrimitive("search"), direct.getValue("query").jsonObject
            .getValue("report_flow_data").jsonObject["from"])
        assertEquals(direct, fields.getValue("25").jsonObject["link"])
    }

    @Test
    fun supportsMultipleFramesAndReportsIncompleteOrUnsupportedPayloads() {
        val data = message { writeUInt32(1, 42); writeString(2, "tail") }
        val one = frame(data, false)
        val both = GrpcBodyDecoder.decode(one + frame(data, true), "gzip", false)
        assertEquals(2, Json.parseToJsonElement(both.json!!).jsonArray.size)
        val partial = GrpcBodyDecoder.decode(one.copyOf(one.size - 2), null, true)
        assertEquals("42", Json.parseToJsonElement(partial.json!!).jsonObject.getValue("1").jsonPrimitive.content)
        assertTrue(partial.note.contains("未保存完整"))
        assertNull(GrpcBodyDecoder.decode(frame(data, true), "unknown", false).json)
        assertNull(GrpcBodyDecoder.decode(byteArrayOf(0, 0, 0), null, true).json)
    }

    @Test
    fun boundedGzipExpansionKeepsOnlyCompleteFields() {
        val large = message { writeString(1, "ok"); writeByteArray(2, ByteArray(2 * 1024 * 1024)) }
        val preview = GrpcBodyDecoder.decode(frame(large, true), "gzip", false)
        assertEquals("""{"1":"ok"}""", preview.json)
        assertTrue(preview.note.contains("上限"))
    }
}
