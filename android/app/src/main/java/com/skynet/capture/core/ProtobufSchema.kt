package com.skynet.capture.core

import com.squareup.wire.schema.Location
import com.squareup.wire.schema.MessageType
import com.squareup.wire.schema.Schema
import com.squareup.wire.schema.SchemaLoader
import okio.FileSystem
import java.io.File
import java.nio.file.Files

/** Linked definitions shared by all services; names are never inferred from endpoint names. */
class ProtobufSchema private constructor(private val schema: Schema) {
    private val methods = schema.protoFiles.flatMap { file ->
        file.services.flatMap { service -> service.rpcs.map { rpc ->
            ("/" + service.type + "/" + rpc.name) to (rpc.requestType to rpc.responseType)
        } }
    }.toMap()
    val methodCount: Int get() = methods.size
    val messageNames: List<String> = schema.types.filter { schema.getType(it) is MessageType }
        .map { it.toString() }.sorted()

    fun message(path: String, response: Boolean, explicitType: String? = null): ProtobufMessage? {
        val method = methods["/" + path.substringBefore('?').trim('/')]
        val type = explicitType ?: (if (response) method?.second else method?.first)?.toString()
        return (type?.let(schema::getType) as? MessageType)?.let { ProtobufMessage(schema, it) }
    }

    companion object {
        const val MAX_FILES = 512
        const val MAX_SOURCE_BYTES = 8 * 1024 * 1024
        const val MAX_FILE_BYTES = 2 * 1024 * 1024

        fun validatePath(path: String): String {
            require(path.isNotEmpty() && !path.startsWith('/') && ':' !in path && '\\' !in path && '\u0000' !in path &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "无效的协议文件路径: " + path }
            require(path.endsWith(".proto", true)) { "只支持 .proto 文件" }
            return path
        }

        fun compile(sources: Map<String, ByteArray>, workDirectory: File): ProtobufSchema {
            require(sources.isNotEmpty()) { "没有找到 .proto 文件" }
            require(sources.size <= MAX_FILES) { "协议文件不能超过 512 个" }
            require(sources.values.sumOf { it.size.toLong() } <= MAX_SOURCE_BYTES) { "协议文件合计不能超过 8 MiB" }
            workDirectory.mkdirs()
            val root = Files.createTempDirectory(workDirectory.toPath(), "proto-").toFile()
            try {
                for ((path, bytes) in sources) {
                    validatePath(path)
                    require(bytes.size <= MAX_FILE_BYTES) { "单个协议文件不能超过 2 MiB" }
                    File(root, path).apply { parentFile?.mkdirs(); writeBytes(bytes) }
                }
                val loader = SchemaLoader(FileSystem.SYSTEM)
                loader.permitPackageCycles = true
                loader.loadExhaustively = true
                loader.initRoots(sourcePath = listOf(Location.get(root.absolutePath)))
                return ProtobufSchema(loader.loadSchema())
            } finally {
                root.deleteRecursively()
            }
        }
    }
}

class ProtobufMessage internal constructor(internal val schema: Schema, internal val type: MessageType) {
    val name: String get() = type.type.toString()
    internal val fields = type.fieldsAndOneOfFields.associateBy { it.tag }
}
