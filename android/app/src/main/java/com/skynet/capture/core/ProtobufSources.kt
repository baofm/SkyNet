package com.skynet.capture.core

import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Bounded source reader. ZIP paths are preserved so the .proto import statements work. */
internal object ProtobufSources {
    fun readFile(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, ProtobufSchema.MAX_FILE_BYTES + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
            require(output.size() <= ProtobufSchema.MAX_FILE_BYTES) { "单个协议文件不能超过 2 MiB" }
        }
        return output.toByteArray()
    }

    fun readZip(input: InputStream): Map<String, ByteArray> {
        val sources = linkedMapOf<String, ByteArray>()
        var total = 0L
        var entries = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 2048) { "ZIP 文件条目过多" }
                if (entry.isDirectory || !entry.name.endsWith(".proto", true)) continue
                val path = ProtobufSchema.validatePath(entry.name)
                val bytes = readFile(zip)
                total += bytes.size
                require(total <= ProtobufSchema.MAX_SOURCE_BYTES) { "解压后的文件合计不能超过 8 MiB" }
                require(sources.put(path, bytes) == null) { "ZIP 中有重复的协议路径: " + path }
                require(sources.size <= ProtobufSchema.MAX_FILES) { "协议文件不能超过 512 个" }
            }
        }
        require(sources.isNotEmpty()) { "ZIP 中没有找到 .proto 文件" }
        return stripArchiveRoot(sources)
    }

    private fun stripArchiveRoot(sources: Map<String, ByteArray>): Map<String, ByteArray> {
        // Accommodate the leading repository folder in GitHub/downloaded ZIP archives.
        val imports = sources.values.flatMap {
            Regex("""(?m)^\s*import\s+(?:(?:public|weak)\s+)?"([^"]+)"""")
                .findAll(it.toString(Charsets.UTF_8)).map { match -> match.groupValues[1] }.toList()
        }.toSet()
        val prefixCandidates = sources.keys.first().split('/').dropLast(1)
            .runningFold("") { prefix, segment -> prefix + segment + "/" }.reversed()
        val prefix = prefixCandidates.firstOrNull { candidate ->
            sources.keys.all { it.startsWith(candidate) } &&
                sources.keys.any { it.removePrefix(candidate) in imports }
        }.orEmpty()
        return sources.mapKeys { (path, _) -> path.removePrefix(prefix) }
    }
}
