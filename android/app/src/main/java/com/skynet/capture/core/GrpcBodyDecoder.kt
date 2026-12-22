package com.skynet.capture.core

import com.google.protobuf.CodedInputStream
import com.google.protobuf.InvalidProtocolBufferException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

class GrpcBodyPreview(val json: String?, val note: String)

internal object GrpcBodyDecoder {
    private const val MAX_DECODED_BYTES = 1024 * 1024
    private const val MAX_FRAMES = 128

    fun decode(
        wire: ByteArray,
        encoding: String?,
        captureTruncated: Boolean,
        definition: ProtobufMessage? = null,
        inputLimited: Boolean = false
    ): GrpcBodyPreview {
        val input = ByteBuffer.wrap(wire) // gRPC frame lengths are big-endian.
        val frames = mutableListOf<JsonElement>()
        val parser = ProtobufFields(definition)
        var remainingBytes = MAX_DECODED_BYTES
        var note = ""
        try {
            while (input.hasRemaining()) {
                if (frames.size >= MAX_FRAMES || remainingBytes == 0) {
                    note = "已达到预览上限"
                    break
                }
                if (input.remaining() < 5) {
                    if (inputLimited) {
                        note = "已达到预览上限"
                        break
                    }
                    throw EOFException()
                }
                val flag = input.get().toInt()
                val length = input.int.toLong() and 0xffffffffL
                val available = minOf(length, input.remaining().toLong()).toInt()
                val shortFrame = available.toLong() < length
                val stream = ByteArrayInputStream(wire, input.position(), available)
                input.position(input.position() + available)
                val output = ByteArrayOutputStream(minOf(available, remainingBytes, 8192))
                val buffer = ByteArray(8192)
                try {
                    val payload = when (flag) {
                        0 -> stream
                        1 -> when (encoding?.trim()?.lowercase()) {
                            "gzip" -> GZIPInputStream(stream)
                            "deflate" -> InflaterInputStream(stream)
                            else -> throw IOException("不支持的 gRPC 压缩编码（${encoding ?: "未声明"}）")
                        }
                        else -> throw IOException("无效的 gRPC 帧标志")
                    }
                    payload.use { source ->
                        while (output.size() <= remainingBytes) {
                            val n = source.read(buffer, 0, minOf(buffer.size, remainingBytes + 1 - output.size()))
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                } catch (e: EOFException) {
                    if (!shortFrame) throw e
                }
                val bytes = output.toByteArray()
                val size = minOf(bytes.size, remainingBytes)
                val limited = size < bytes.size
                remainingBytes -= size
                val message = parser.message(CodedInputStream.newInstance(bytes, 0, size), 0, shortFrame || limited)
                if (!message.isEmpty() || (!shortFrame && !limited)) frames.add(message)
                if (shortFrame || limited || parser.exhausted) {
                    note = when {
                        limited || parser.exhausted || (shortFrame && inputLimited) -> "已达到预览上限"
                        else -> "此帧未保存完整"
                    }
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
        if (inputLimited && !note.contains("已达到预览上限")) {
            note = if (note.isEmpty()) "已达到预览上限" else "$note；已达到预览上限"
        }
        if (note.isEmpty() && captureTruncated) note = "正文未保存完整"
        if (frames.isEmpty()) {
            return GrpcBodyPreview(null, "gRPC · ${note.ifEmpty { "没有可预览的消息" }}，可切换到 Hex 查看原始字节。")
        }
        val json = if (frames.size == 1) frames[0] else JsonArray(frames)
        val description = description(definition, parser, "gRPC / Protobuf")
        return GrpcBodyPreview(json.toString(), if (note.isEmpty()) description else "$description；$note")
    }

    fun decodeProtobuf(
        wire: ByteArray,
        captureTruncated: Boolean,
        definition: ProtobufMessage?,
        inputLimited: Boolean = false
    ): GrpcBodyPreview {
        val parser = ProtobufFields(definition)
        return try {
            val limited = wire.size > MAX_DECODED_BYTES
            val allowPartial = captureTruncated || limited || inputLimited
            val input = CodedInputStream.newInstance(wire, 0, minOf(wire.size, MAX_DECODED_BYTES))
            val json = parser.message(input, allowPartial = allowPartial)
            if (json.isEmpty() && wire.isNotEmpty() && allowPartial) {
                val reason = if (inputLimited || limited) "Protobuf 预览达到上限，正文可能不完整。"
                else "Protobuf 正文未保存完整，无法预览。"
                return GrpcBodyPreview(null, "$reason 可切换到 Hex 查看原始字节。")
            }
            val note = when {
                inputLimited || limited || parser.exhausted -> "；已达到预览上限"
                captureTruncated -> "；正文未保存完整"
                else -> ""
            }
            GrpcBodyPreview(json.toString(), description(definition, parser, "Protobuf") + note)
        } catch (_: InvalidProtocolBufferException) {
            val note = if (inputLimited || wire.size > MAX_DECODED_BYTES) "Protobuf 预览达到上限，正文可能不完整。"
            else "Protobuf 解码失败，协议可能不匹配。"
            GrpcBodyPreview(null, "$note 可切换到 Hex 查看原始字节。")
        }
    }

    private fun description(definition: ProtobufMessage?, parser: ProtobufFields, format: String): String {
        if (definition == null) return format + " · 未匹配协议，暂按字段编号显示；可在工具中导入 .proto，或选择消息类型"
        return format + " · " + definition.name + when {
            parser.hasMismatch -> "；部分字段与协议类型不符，已保留在 @unknown 中"
            parser.hasUnknown -> "；协议未定义的字段保留在 @unknown 中"
            else -> ""
        }
    }
}
