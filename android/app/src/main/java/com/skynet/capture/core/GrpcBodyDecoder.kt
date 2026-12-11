package com.skynet.capture.core

import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.WireFormat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

class GrpcBodyPreview(val json: String?, val note: String)

internal object GrpcBodyDecoder {
    private const val MAX_DECODED_BYTES = 1024 * 1024
    private const val MAX_FRAMES = 128
    private const val MAX_FIELDS = 16_384
    private const val MAX_DEPTH = 12

    fun decode(wire: ByteArray, encoding: String?, captureTruncated: Boolean): GrpcBodyPreview {
        val input = ByteBuffer.wrap(wire) // gRPC frame lengths are big-endian.
        val frames = mutableListOf<JsonElement>()
        val parser = Fields()
        var remainingBytes = MAX_DECODED_BYTES
        var note = ""
        try {
            while (input.hasRemaining()) {
                if (frames.size >= MAX_FRAMES || remainingBytes == 0) {
                    note = "已达到预览上限"
                    break
                }
                if (input.remaining() < 5) throw EOFException()
                val flag = input.get().toInt()
                val length = input.int.toLong() and 0xffffffffL
                val available = minOf(length, input.remaining().toLong()).toInt()
                val shortFrame = available.toLong() < length
                val stream = ByteArrayInputStream(wire, input.position(), available)
                input.position(input.position() + available)
                val payload = when (flag) {
                    0 -> stream
                    1 -> when (encoding?.trim()?.lowercase()) {
                        "gzip" -> GZIPInputStream(stream)
                        "deflate" -> InflaterInputStream(stream)
                        else -> throw IOException("不支持的 gRPC 压缩编码（${encoding ?: "未声明"}）")
                    }
                    else -> throw IOException("无效的 gRPC 帧标志")
                }

                val output = ByteArrayOutputStream(minOf(available, remainingBytes, 8192))
                val buffer = ByteArray(8192)
                payload.use { source ->
                    try {
                        while (output.size() <= remainingBytes) {
                            val n = source.read(buffer, 0, minOf(buffer.size, remainingBytes + 1 - output.size()))
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    } catch (e: EOFException) {
                        if (!shortFrame) throw e
                    }
                }
                val bytes = output.toByteArray()
                val size = minOf(bytes.size, remainingBytes)
                val limited = size < bytes.size
                remainingBytes -= size
                val message = parser.message(CodedInputStream.newInstance(bytes, 0, size), 0, shortFrame || limited)
                if (!message.isEmpty() || (!shortFrame && !limited)) frames.add(message)
                if (shortFrame || limited || parser.exhausted) {
                    note = if (shortFrame) "此帧未保存完整" else "已达到预览上限"
                    break
                }
            }
        } catch (_: EOFException) {
            note = "gRPC 帧不完整"
        } catch (_: InvalidProtocolBufferException) {
            note = "消息不是可识别的 Protobuf 编码"
        } catch (e: IOException) {
            note = e.message ?: "gRPC 消息解码失败"
        }
        if (note.isEmpty() && captureTruncated) note = "正文未保存完整"
        if (frames.isEmpty()) {
            return GrpcBodyPreview(null, "gRPC · ${note.ifEmpty { "没有可预览的消息" }}，可切换到 Hex 查看原始字节。")
        }
        val json = if (frames.size == 1) frames[0] else JsonArray(frames)
        val description = "gRPC / Protobuf · 按字段编号显示，嵌套结构为推断结果"
        return GrpcBodyPreview(json.toString(), if (note.isEmpty()) description else "$description；$note")
    }

    private class Fields {
        private var remaining = MAX_FIELDS
        var exhausted = false
            private set

        fun message(input: CodedInputStream, depth: Int, allowPartial: Boolean = false): JsonObject {
            val fields = linkedMapOf<Int, MutableList<JsonElement>>()
            try {
                while (!input.isAtEnd) {
                    if (remaining == 0) {
                        exhausted = true
                        break
                    }
                    remaining--
                    val tag = input.readTag()
                    val value = when (WireFormat.getTagWireType(tag)) {
                        WireFormat.WIRETYPE_VARINT -> {
                            val n = input.readUInt64().toULong()
                            if (n <= 9_007_199_254_740_991uL) JsonPrimitive(n.toLong()) else JsonPrimitive(n.toString())
                        }
                        WireFormat.WIRETYPE_FIXED32 -> JsonPrimitive("0x" + input.readFixed32().toUInt().toString(16).padStart(8, '0'))
                        WireFormat.WIRETYPE_FIXED64 -> JsonPrimitive("0x" + input.readFixed64().toULong().toString(16).padStart(16, '0'))
                        WireFormat.WIRETYPE_LENGTH_DELIMITED -> lengthDelimited(input.readBytes(), depth)
                        else -> throw InvalidProtocolBufferException("Unsupported wire type")
                    }
                    fields.getOrPut(WireFormat.getTagFieldNumber(tag)) { mutableListOf() }.add(value)
                }
            } catch (e: InvalidProtocolBufferException) {
                if (!allowPartial) throw e
            }
            return JsonObject(fields.entries.associate { (number, values) ->
                number.toString() to (values.singleOrNull() ?: JsonArray(values))
            })
        }

        private fun lengthDelimited(bytes: ByteString, depth: Int): JsonElement {
            if (bytes.isValidUtf8) {
                val text = bytes.toStringUtf8()
                if (text.none { it.isISOControl() && it !in "\t\n\r" }) {
                    return EncodedJsonPreview.value(text) ?: JsonPrimitive(text)
                }
            }
            if (depth < MAX_DEPTH) {
                try {
                    return message(bytes.newCodedInput(), depth + 1)
                } catch (_: InvalidProtocolBufferException) {
                    // A length-delimited field can also be packed scalars or arbitrary bytes.
                }
            }
            return JsonObject(mapOf("base64" to JsonPrimitive(Base64.getEncoder().encodeToString(bytes.toByteArray()))))
        }
    }
}
