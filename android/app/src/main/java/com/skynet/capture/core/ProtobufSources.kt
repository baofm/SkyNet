package com.skynet.capture.core

import java.io.InputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Bounded source reader. ZIP paths are preserved so the .proto import statements work. */
internal object ProtobufSources {
    const val MAX_ARCHIVE_UNCOMPRESSED_BYTES = 16 * 1024 * 1024

    fun readFile(input: InputStream): ByteArray {
        return readBounded(input, ProtobufSchema.MAX_FILE_BYTES, "单个协议文件不能超过 2 MiB")
    }

    private fun readBounded(input: InputStream, maxBytes: Int, error: String): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, maxBytes + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
            require(output.size() <= maxBytes) { error }
        }
        return output.toByteArray()
    }

    fun readZip(input: InputStream): Map<String, ByteArray> {
        val sources = linkedMapOf<String, ByteArray>()
        var total = 0L
        var totalExpanded = 0L
        var entries = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++entries <= 2048) { "ZIP 文件条目过多" }
                validateZipEntryPath(entry.name, entry.isDirectory)
                val remainingArchiveBytes = MAX_ARCHIVE_UNCOMPRESSED_BYTES - totalExpanded
                require(remainingArchiveBytes >= 0) { "ZIP 解压读取量不能超过 16 MiB" }
                if (entry.isDirectory || !entry.name.endsWith(".proto", true)) {
                    totalExpanded += drainBounded(zip, remainingArchiveBytes)
                    continue
                }
                val path = ProtobufSchema.validatePath(entry.name)
                val bytes = readBounded(
                    zip,
                    minOf(ProtobufSchema.MAX_FILE_BYTES, remainingArchiveBytes.toInt()),
                    if (remainingArchiveBytes < ProtobufSchema.MAX_FILE_BYTES) "ZIP 解压读取量不能超过 16 MiB"
                    else "单个协议文件不能超过 2 MiB"
                )
                totalExpanded += bytes.size
                total += bytes.size
                require(total <= ProtobufSchema.MAX_SOURCE_BYTES) { "解压后的文件合计不能超过 8 MiB" }
                require(sources.put(path, bytes) == null) { "ZIP 中有重复的协议路径: " + path }
                require(sources.size <= ProtobufSchema.MAX_FILES) { "协议文件不能超过 512 个" }
            }
        }
        require(sources.isNotEmpty()) { "ZIP 中没有找到 .proto 文件" }
        return stripArchiveRoot(sources)
    }

    private fun drainBounded(input: InputStream, maxBytes: Long): Long {
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - total + 1).toInt())
            if (count < 0) return total
            total += count
            require(total <= maxBytes) { "ZIP 解压读取量不能超过 16 MiB" }
        }
    }

    private fun validateZipEntryPath(path: String, directory: Boolean) {
        val normalized = if (directory) path.removeSuffix("/") else path
        require(normalized.isNotEmpty() && !normalized.startsWith('/') && ':' !in normalized &&
            '\\' !in normalized && '\u0000' !in normalized &&
            normalized.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "ZIP 中包含无效路径: " + path
        }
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
