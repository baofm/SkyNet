package com.skynet.capture.core

import com.google.protobuf.CodedOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.GZIPOutputStream

class ProtobufSchemaTest {
    @get:Rule val temp = TemporaryFolder()

    private fun definitions() = linkedMapOf(
        "shared/common.proto" to """
            syntax = "proto3";
            package shared;
            message Page { int32 page_size = 1; string next_token = 2; }
        """.trimIndent().toByteArray(),
        "alpha/search.proto" to """
            syntax = "proto3";
            package alpha.search.v1;
            import "shared/common.proto";
            service Search {
              rpc SearchAll (Request) returns (Reply);
              rpc Suggest (Request) returns (Reply);
            }
            message Request {
              string keyword = 1;
              shared.Page pagination = 2;
              repeated sint32 offsets = 3;
              map<string, Item> items = 4;
              bool include_hidden = 5;
              sint64 cursor = 6;
              float rank = 7;
              double score = 8;
              bytes token = 9;
              State state = 10;
              repeated State states = 11;
              oneof source { string url = 12; int64 id = 13; }
              repeated string labels = 14;
              map<int32, bool> flags = 15;
            }
            enum State { UNKNOWN = 0; READY = 1; }
            message Item { string title = 1; }
            message Reply { string result_text = 1; repeated Item results = 2; }
            message Envelope { Request request = 1; }
        """.trimIndent().toByteArray(),
        "omega/orders.proto" to """
            syntax = "proto3";
            package omega.orders.v2;
            service Search { rpc SearchAll (Request) returns (Reply); }
            message Request { uint64 order_id = 1; repeated string tags = 2; }
            message Reply { bool accepted = 1; fixed32 revision = 2; }
        """.trimIndent().toByteArray()
    )
    private fun schema() = ProtobufSchema.compile(definitions(), temp.root)

    private fun message(write: CodedOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().apply { CodedOutputStream.newInstance(this).apply { write(); flush() } }.toByteArray()

    private fun frame(data: ByteArray): ByteArray {
        val compressed = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(data) } }.toByteArray()
        return ByteBuffer.allocate(5 + compressed.size).put(1).putInt(compressed.size).put(compressed).array()
    }

    private fun decode(schema: ProtobufSchema, path: String, response: Boolean, payload: ByteArray): JsonObject {
        val wire = frame(payload)
        val body = BodyFormatter.preparePreview(
            "", Base64.getEncoder().encodeToString(wire), true, false, wire.size.toLong(),
            listOf(listOf("content-type", "application/grpc"), listOf("grpc-encoding", "gzip")),
            schema.message(path, response)
        )
        assertTrue(body.grpc!!.note.contains(schema.message(path, response)!!.name))
        return Json.parseToJsonElement(body.jsonText).jsonObject
    }

    @Test fun matchesFullServiceAndMethodAndSeparatesRequestAndResponse() {
        val schema = schema()
        assertEquals(3, schema.methodCount)
        assertNull(schema.message("/different.Search/SearchAll", false))
        assertNull(schema.message("/alpha.search.v1.Search/Missing", false))
        assertEquals("alpha.search.v1.Request", schema.message("/alpha.search.v1.Search/Suggest", false)!!.name)
        val alpha = decode(schema, "/alpha.search.v1.Search/SearchAll?trace=1", false, message { writeString(1, "hello") })
        assertEquals(setOf("keyword"), alpha.keys)
        val alphaReply = decode(schema, "/alpha.search.v1.Search/SearchAll", true, message { writeString(1, "found") })
        assertEquals(setOf("result_text"), alphaReply.keys)
        val omega = decode(schema, "/omega.orders.v2.Search/SearchAll", false, message {
            writeUInt64(1, -1L); writeString(2, "one")
        })
        assertEquals("18446744073709551615", omega.getValue("order_id").jsonPrimitive.content)
        assertEquals(1, omega.getValue("tags").jsonArray.size)
        val omegaReply = decode(schema, "/omega.orders.v2.Search/SearchAll", true, message {
            writeBool(1, true); writeFixed32(2, -1)
        })
        assertEquals("true", omegaReply.getValue("accepted").jsonPrimitive.content)
        assertEquals("4294967295", omegaReply.getValue("revision").jsonPrimitive.content)
    }

    @Test fun usesDeclaredNestedRepeatedPackedMapEnumAndScalarTypes() {
        val schema = schema()
        val data = message {
            writeByteArray(2, message { writeInt32(1, 20); writeString(2, "next") })
            writeByteArray(3, message { writeSInt32NoTag(-5); writeSInt32NoTag(7) })
            writeSInt32(3, -9)
            writeByteArray(4, message { writeString(1, "a"); writeByteArray(2, message { writeString(1, "first") }) })
            writeByteArray(4, message { writeString(1, "b"); writeByteArray(2, message { writeString(1, "second") }) })
            writeBool(5, true); writeSInt64(6, -100L); writeFloat(7, 1.25f); writeDouble(8, -2.5)
            writeByteArray(9, byteArrayOf(0, 1, 2)); writeEnum(10, 1)
            writeByteArray(11, message { writeEnumNoTag(1); writeEnumNoTag(123) })
            writeString(12, "old"); writeInt64(13, 42); writeString(14, "only")
            writeByteArray(15, message { writeInt32(1, -2); writeBool(2, true) })
        }
        val fields = decode(schema, "/alpha.search.v1.Search/SearchAll", false, data)
        assertEquals("20", fields.getValue("pagination").jsonObject.getValue("page_size").jsonPrimitive.content)
        assertEquals("[-5,7,-9]", fields.getValue("offsets").toString())
        assertEquals("second", fields.getValue("items").jsonObject.getValue("b").jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals("true", fields.getValue("include_hidden").jsonPrimitive.content)
        assertEquals("-100", fields.getValue("cursor").jsonPrimitive.content)
        assertEquals("1.25", fields.getValue("rank").jsonPrimitive.content)
        assertEquals("-2.5", fields.getValue("score").jsonPrimitive.content)
        assertEquals("AAEC", fields.getValue("token").jsonPrimitive.content)
        assertEquals("READY", fields.getValue("state").jsonPrimitive.content)
        assertEquals("""["READY",123]""", fields.getValue("states").toString())
        assertFalse(fields.containsKey("url"))
        assertEquals("42", fields.getValue("id").jsonPrimitive.content)
        assertEquals("""["only"]""", fields.getValue("labels").toString())
        assertEquals("""{"-2":true}""", fields.getValue("flags").toString())
    }

    @Test fun keepsUnknownAndMismatchedFieldsWithoutInventingNames() {
        val schema = schema()
        val wire = frame(message { writeString(1, "known"); writeString(5, "wrong wire"); writeUInt32(99, 42) })
        val preview = GrpcBodyDecoder.decode(wire, "gzip", false, schema.message("/alpha.search.v1.Search/SearchAll", false))
        val fields = Json.parseToJsonElement(preview.json!!).jsonObject
        assertEquals("known", fields.getValue("keyword").jsonPrimitive.content)
        assertFalse(fields.containsKey("include_hidden"))
        assertEquals("wrong wire", fields.getValue("@unknown").jsonObject.getValue("field_5").jsonPrimitive.content)
        assertEquals("42", fields.getValue("@unknown").jsonObject.getValue("field_99").jsonPrimitive.content)
        assertTrue(preview.note.contains("类型不符"))
    }

    @Test fun mergesMessagesButReplacesSingularStringsAndDuplicateMapKeys() {
        val schema = schema()
        val first = message {
            writeString(1, "%7B%22old%22%3A1%7D")
            writeByteArray(2, message { writeInt32(1, 20) })
            writeString(14, "a")
            writeByteArray(4, message {
                writeString(1, "key"); writeByteArray(2, message { writeString(1, "before") })
            })
        }
        val second = message {
            writeString(1, "%7B%22new%22%3A2%7D")
            writeByteArray(2, message { writeString(2, "tail") })
            writeString(14, "b")
            writeByteArray(4, message { writeString(1, "key"); writeByteArray(2, byteArrayOf()) })
        }
        val body = message { writeByteArray(1, first); writeByteArray(1, second) }
        val preview = GrpcBodyDecoder.decodeProtobuf(body, false, schema.message("", false, "alpha.search.v1.Envelope"))
        val request = Json.parseToJsonElement(preview.json!!).jsonObject.getValue("request").jsonObject
        assertEquals("""{"new":2}""", request.getValue("keyword").toString())
        assertEquals("""{"page_size":20,"next_token":"tail"}""", request.getValue("pagination").toString())
        assertEquals("""["a","b"]""", request.getValue("labels").toString())
        assertEquals("""{"key":{}}""", request.getValue("items").toString())
        val unknownMap = message { writeByteArray(4, message { writeString(1, "key"); writeString(99, "extra") }) }
        val extra = GrpcBodyDecoder.decodeProtobuf(unknownMap, false, schema.message("", false, "alpha.search.v1.Request"))
        val fields = Json.parseToJsonElement(extra.json!!).jsonObject
        assertTrue(fields.getValue("@unknown").jsonObject.getValue("field_4").jsonObject.containsKey("base64"))
    }

    @Test fun explicitTypeWorksForRawProtobufAndStringContentsAreNotGuessedAsMessages() {
        val schema = schema()
        val data = message { writeString(1, "\b\u0001") }
        val base64 = Base64.getEncoder().encodeToString(data)
        val body = BodyFormatter.preparePreview(
            "", base64, true, false, data.size.toLong(),
            listOf(listOf("content-type", "application/octet-stream")),
            schema.message("/ordinary/http/path", false, "alpha.search.v1.Request")
        )
        val fields = Json.parseToJsonElement(body.jsonText).jsonObject
        assertEquals("\b\u0001", fields.getValue("keyword").jsonPrimitive.content)
        assertEquals(BodyViewMode.JSON, body.defaultMode)
        assertEquals("alpha.search.v1.Reply", schema.message("", true, "alpha.search.v1.Reply")!!.name)

        val empty = BodyFormatter.preparePreview(
            "", "", false, false, 0,
            listOf(listOf("content-type", "application/octet-stream")),
            schema.message("", false, "alpha.search.v1.Request")
        )
        assertEquals("{}", empty.jsonText)
        assertEquals(BodyViewMode.JSON, empty.defaultMode)
        val emptyPage = BodyFormatter.formatBodyPage(empty, "", BodyViewMode.JSON, BodyCursor(), 4096)
        assertFalse(emptyPage.chunks.contains("(Empty Body)"))
        assertTrue(emptyPage.chunks.joinToString("").contains("{}"))

        // 0-byte gRPC (e.g. Trailers-Only error) must not fall through to raw Protobuf and fabricate "{}".
        val emptyGrpc = BodyFormatter.preparePreview(
            "", "", false, false, 0,
            listOf(listOf("content-type", "application/grpc")),
            schema.message("/alpha.search.v1.Search/SearchAll", true)
        )
        assertNull(emptyGrpc.grpc)
        assertEquals(listOf("(Empty Body)"), BodyFormatter.formatBodyPage(emptyGrpc, "", BodyViewMode.JSON, BodyCursor(), 4096).chunks)

        // Missing/uncaptured raw Protobuf body (wireSize > 0 or truncated) must not fabricate "{}".
        val missingRaw = BodyFormatter.preparePreview(
            "", "", true, false, 500,
            listOf(listOf("content-type", "application/protobuf")),
            schema.message("", false, "alpha.search.v1.Request")
        )
        assertNull(missingRaw.grpc)
        val truncatedEmptyRaw = BodyFormatter.preparePreview(
            "", "", true, true, 0,
            listOf(listOf("content-type", "application/protobuf")),
            schema.message("", false, "alpha.search.v1.Request")
        )
        assertNull(truncatedEmptyRaw.grpc)
    }

    @Test fun reportsPreviewLimitSeparatelyFromCaptureTruncation() {
        val schema = schema()
        val binding = schema.message("", false, "alpha.search.v1.Request")
        val limit = 1024 * 1024
        val first = message { writeString(1, "x".repeat(limit - 4)) }
        assertEquals(limit, first.size)
        val full = first + message { writeString(1, "tail") }
        val preview = BodyFormatter.preparePreview(
            "", Base64.getEncoder().encodeToString(full), true, false, full.size.toLong(),
            listOf(listOf("content-type", "application/protobuf")),
            binding
        )
        assertTrue(preview.grpc!!.note.contains("已达到预览上限"))
        assertFalse(preview.grpc.note.contains("正文未保存完整"))

        // When a field straddles the 1 MiB input limit, earlier complete fields must still be preserved.
        val straddling = message {
            writeString(1, "preserved")
            writeByteArray(9, ByteArray(limit + 128))
        }
        val partialPreview = BodyFormatter.preparePreview(
            "", Base64.getEncoder().encodeToString(straddling), true, false, straddling.size.toLong(),
            listOf(listOf("content-type", "application/protobuf")),
            binding
        )
        assertNotNull(partialPreview.grpc!!.json)
        assertEquals("preserved", Json.parseToJsonElement(partialPreview.jsonText).jsonObject.getValue("keyword").jsonPrimitive.content)
        assertTrue(partialPreview.grpc.note.contains("已达到预览上限"))
        assertFalse(partialPreview.grpc.note.contains("正文未保存完整"))

        // When the very first field exceeds 1 MiB, report the preview limit instead of fabricating "{}".
        val singleHugeField = message { writeByteArray(9, ByteArray(limit + 128)) }
        val unreadablePreview = BodyFormatter.preparePreview(
            "", Base64.getEncoder().encodeToString(singleHugeField), true, false, singleHugeField.size.toLong(),
            listOf(listOf("content-type", "application/protobuf")),
            binding
        )
        assertNull(unreadablePreview.grpc!!.json)
        assertTrue(unreadablePreview.grpc.note.contains("预览达到上限"))

        // Malformed Base64 must not be misreported as reaching the preview limit.
        val invalidB64 = BodyFormatter.preparePreview(
            "", "!!!not-valid-base64!!!", true, false, 16,
            listOf(listOf("content-type", "application/protobuf")),
            binding
        )
        assertFalse(invalidB64.grpc!!.note.contains("上限"))
    }

    @Test fun boundsPackedElementsAndPreservesPriorFieldsInTruncatedMessages() {
        val schema = schema()
        val binding = schema.message("/alpha.search.v1.Search/SearchAll", false)
        val huge = message { writeString(1, "ok"); writeByteArray(3, ByteArray(30_000)) }
        val preview = GrpcBodyDecoder.decode(frame(huge), "gzip", false, binding)
        val fields = Json.parseToJsonElement(preview.json!!).jsonObject
        assertEquals("ok", fields.getValue("keyword").jsonPrimitive.content)
        assertTrue(fields.getValue("offsets").jsonArray.size < 16_384)
        assertTrue(preview.note.contains("上限"))
        val partial = message { writeString(1, "saved"); writeString(14, "cut") }.dropLast(2).toByteArray()
        val decoded = GrpcBodyDecoder.decodeProtobuf(partial, true, binding)
        assertEquals("""{"keyword":"saved"}""", decoded.json)
        assertTrue(decoded.note.contains("未保存完整"))
    }

    @Test fun decodesHighEntropyGzipFramesWithinTheDecompressedLimit() {
        val schema = schema()
        val decodedLimit = 1024 * 1024
        val bytes = ByteArray(decodedLimit - 4)
        java.util.Random(7).nextBytes(bytes)
        val payload = message { writeByteArray(9, bytes) }
        assertEquals(decodedLimit, payload.size)
        val wire = frame(payload)
        assertTrue(wire.size > decodedLimit)
        val preview = BodyFormatter.preparePreview(
            "", Base64.getEncoder().encodeToString(wire), true, false, wire.size.toLong(),
            listOf(listOf("content-type", "application/grpc"), listOf("grpc-encoding", "gzip")),
            schema.message("/alpha.search.v1.Search/SearchAll", false)
        )
        assertNotNull(preview.grpc!!.json)
        assertFalse(preview.grpc.note.contains("上限"))
        val fields = Json.parseToJsonElement(preview.jsonText).jsonObject
        assertEquals(Base64.getEncoder().encodeToString(bytes), fields.getValue("token").jsonPrimitive.content)
    }

    @Test fun limitsGrpcFrameCountAndRetainsUnknownLegacyGroups() {
        val schema = schema()
        val binding = schema.message("", false, "alpha.search.v1.Request")
        val frames = ByteBuffer.allocate(129 * 5).apply {
            repeat(129) { put(0); putInt(0) }
        }.array()
        val limited = GrpcBodyDecoder.decode(frames, null, false, binding)
        assertTrue(limited.note.contains("上限"))
        assertEquals(128, Json.parseToJsonElement(limited.json!!).jsonArray.size)

        val group = message {
            writeTag(100, 3)
            writeString(1, "inside")
            writeTag(100, 4)
        }
        val decoded = GrpcBodyDecoder.decodeProtobuf(group, false, binding)
        val fields = Json.parseToJsonElement(decoded.json!!).jsonObject
        assertEquals("inside", fields.getValue("@unknown").jsonObject
            .getValue("field_100").jsonObject.getValue("1").jsonPrimitive.content)

        // Truncated field inside a group under allowPartial must not leak trailing bytes into the parent message.
        val truncatedGroup = message {
            writeTag(100, 3)
            writeString(1, "inside")
            writeTag(2, 2)
            writeUInt32NoTag(100)
            // Trailing unread bytes that look like top-level field 1 ("keyword" = "leak").
            writeString(1, "leak")
        }
        val partialGroup = GrpcBodyDecoder.decodeProtobuf(truncatedGroup, captureTruncated = true, binding)
        val partialFields = Json.parseToJsonElement(partialGroup.json!!).jsonObject
        assertFalse(partialFields.containsKey("keyword"))
        assertEquals("inside", partialFields.getValue("@unknown").jsonObject
            .getValue("field_100").jsonObject.getValue("1").jsonPrimitive.content)

        // Deeply nested valid legacy groups (> 12 levels) are skipped iteratively and preserve sibling fields.
        val deepClosedGroup = message {
            repeat(15) { writeTag(100, 3) }
            writeString(1, "deep")
            repeat(15) { writeTag(100, 4) }
            writeString(1, "after")
        }
        val deepDecoded = GrpcBodyDecoder.decodeProtobuf(deepClosedGroup, false, binding)
        assertTrue(deepDecoded.note.contains("已达到预览上限"))
        assertEquals("after", Json.parseToJsonElement(deepDecoded.json!!).jsonObject.getValue("keyword").jsonPrimitive.content)

        // Unclosed legacy groups must still fail even after an earlier deep field triggered MAX_DEPTH.
        val unclosedAfterDeep = message {
            repeat(14) { writeTag(100, 3) }
            writeTag(100, 4) // closes only the innermost group; 13 outer groups remain unclosed
        }
        assertNull(GrpcBodyDecoder.decodeProtobuf(unclosedAfterDeep, false, binding).json)

        // Failed speculative parsing of wire-type-2 bytes containing nested group tags must fall back to base64
        // without falsely marking the message as hitting the preview limit.
        val opaqueBlob = message { writeByteArray(99, unclosedAfterDeep) }
        val opaqueDecoded = GrpcBodyDecoder.decodeProtobuf(opaqueBlob, false, binding)
        assertNotNull(opaqueDecoded.json)
        assertFalse(opaqueDecoded.note.contains("上限"))
        assertTrue(Json.parseToJsonElement(opaqueDecoded.json!!).jsonObject
            .getValue("@unknown").jsonObject.getValue("field_99").jsonObject.containsKey("base64"))
    }

    @Test fun reportsGrpcInputLimitWithoutFalseCaptureTruncation() {
        val schema = schema()
        val binding = schema.message("/alpha.search.v1.Search/SearchAll", false)
        val firstPayload = message { writeString(1, "first") }
        val firstFrame = ByteBuffer.allocate(5 + firstPayload.size).put(0).putInt(firstPayload.size).put(firstPayload).array()
        val oversizedSecondPayload = message {
            writeString(1, "second")
            writeByteArray(9, ByteArray(2 * 1024 * 1024))
        }
        val secondFrame = ByteBuffer.allocate(5 + oversizedSecondPayload.size)
            .put(0).putInt(oversizedSecondPayload.size).put(oversizedSecondPayload).array()
        val wire = firstFrame + secondFrame
        val preview = BodyFormatter.preparePreview(
            "", Base64.getEncoder().encodeToString(wire), true, false, wire.size.toLong(),
            listOf(listOf("content-type", "application/grpc")),
            binding
        )
        assertNotNull(preview.grpc!!.json)
        assertTrue(preview.grpc.note.contains("已达到预览上限"))
        assertFalse(preview.grpc.note.contains("未保存完整"))
        assertFalse(preview.grpc.note.contains("帧不完整"))

        // If the 2 MiB input cutoff lands inside a trailing frame header (< 5 bytes), report preview limit only.
        val trailingHeaderCut = firstFrame + byteArrayOf(0, 0, 1)
        val cutHeader = GrpcBodyDecoder.decode(trailingHeaderCut, null, captureTruncated = false, binding, inputLimited = true)
        assertNotNull(cutHeader.json)
        assertTrue(cutHeader.note.contains("已达到预览上限"))
        assertFalse(cutHeader.note.contains("帧不完整"))
        assertFalse(cutHeader.note.contains("未保存完整"))
    }

    @Test fun stopsAtNestedMessageDepthLimit() {
        val recursive = ProtobufSchema.compile(mapOf("node.proto" to """
            syntax = "proto3";
            package recursive;
            message Node { Node child = 1; string value = 2; }
        """.trimIndent().toByteArray()), temp.root).message("", false, "recursive.Node")
        var nested = message { writeString(2, "bottom") }
        repeat(14) { nested = message { writeByteArray(1, nested) } }
        val decoded = GrpcBodyDecoder.decodeProtobuf(nested, false, recursive)
        assertTrue(decoded.note.contains("上限"))
        assertNotNull(decoded.json)

        // An unclosed legacy group after hitting MAX_DEPTH on an earlier field must still be rejected.
        val withUnclosedGroup = nested + message {
            writeTag(100, 3)
            writeString(1, "unclosed")
        }
        assertNull(GrpcBodyDecoder.decodeProtobuf(withUnclosedGroup, false, recursive).json)
    }

    @Test fun resolvesStandardGoogleImportsAndRejectsMissingDependencies() {
        val sources = mapOf("timed.proto" to """
            syntax = "proto3"; package timed;
            import "google/protobuf/timestamp.proto";
            message Event { google.protobuf.Timestamp created = 1; }
        """.trimIndent().toByteArray())
        assertTrue(ProtobufSchema.compile(sources, temp.root).messageNames.contains("timed.Event"))
        val incomplete = definitions().filterKeys { it != "shared/common.proto" }
        assertThrows(Exception::class.java) { ProtobufSchema.compile(incomplete, temp.root) }
    }

    @Test fun importsZipWithDependenciesAndRejectsUnsafeOrOversizedSources() {
        fun zip(sources: Map<String, ByteArray>) = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { output ->
                sources.forEach { (path, bytes) -> output.putNextEntry(ZipEntry(path)); output.write(bytes); output.closeEntry() }
            }
        }.toByteArray()
        val archive = zip(definitions().mapKeys { "download-repo/protos/" + it.key })
        val files = ProtobufSources.readZip(ByteArrayInputStream(archive))
        assertEquals(definitions().keys, files.keys)
        assertEquals(3, ProtobufSchema.compile(files, temp.root).methodCount)
        val unsafe = zip(mapOf("../outside.proto" to "syntax = \"proto3\";".toByteArray()))
        assertThrows(IllegalArgumentException::class.java) { ProtobufSources.readZip(ByteArrayInputStream(unsafe)) }
        val unsafeIgnoredFile = zip(mapOf("../outside.txt" to "ignored".toByteArray()))
        assertThrows(IllegalArgumentException::class.java) {
            ProtobufSources.readZip(ByteArrayInputStream(unsafeIgnoredFile))
        }
        val expansionBomb = zip(mapOf("README.txt" to ByteArray(ProtobufSources.MAX_ARCHIVE_UNCOMPRESSED_BYTES + 1)))
        assertThrows(IllegalArgumentException::class.java) {
            ProtobufSources.readZip(ByteArrayInputStream(expansionBomb))
        }
        val tooManyEntries = zip((0..2048).associate { "asset-$it.txt" to byteArrayOf() })
        assertThrows(IllegalArgumentException::class.java) {
            ProtobufSources.readZip(ByteArrayInputStream(tooManyEntries))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProtobufSources.readFile(ByteArrayInputStream(ByteArray(ProtobufSchema.MAX_FILE_BYTES + 1)))
        }
        val tooManySources = (0..ProtobufSchema.MAX_FILES).associate { "$it.proto" to byteArrayOf() }
        assertThrows(IllegalArgumentException::class.java) { ProtobufSchema.compile(tooManySources, temp.root) }
        val tooLargeCatalog = (0..4).associate { "$it.proto" to ByteArray(2 * 1024 * 1024) }
        assertThrows(IllegalArgumentException::class.java) { ProtobufSchema.compile(tooLargeCatalog, temp.root) }
        assertThrows(IllegalArgumentException::class.java) { ProtobufSchema.compile(mapOf("/absolute.proto" to byteArrayOf()), temp.root) }
        assertThrows(IllegalArgumentException::class.java) { ProtobufSchema.compile(mapOf("bad\u0000.proto" to byteArrayOf()), temp.root) }
        assertThrows(Exception::class.java) { ProtobufSchema.compile(mapOf("broken.proto" to "bad!".toByteArray()), temp.root) }
    }
}
