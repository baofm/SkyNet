package com.skynet.capture.core

import android.content.Context
import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ProtobufCatalog(
    val schema: ProtobufSchema? = null,
    val fileCount: Int = 0,
    val error: String? = null,
    val loaded: Boolean = false
)

/** The previous catalog remains active if an import cannot be linked or persisted. */
class ProtobufSchemaStore private constructor(private val context: Application) {
    private val mutex = Mutex()
    private val archive = AtomicFile(File(context.filesDir, "protobuf-schemas.zip"))
    private val mutableCatalog = MutableStateFlow(ProtobufCatalog())
    val catalog = mutableCatalog.asStateFlow()
    private var sources: Map<String, ByteArray> = emptyMap()
    private val selections by lazy { context.getSharedPreferences("protobuf-message-types", Context.MODE_PRIVATE) }

    fun selectedType(host: String, path: String, response: Boolean): String? =
        selections.getString(selectionKey(host, path, response), null)

    fun selectType(host: String, path: String, response: Boolean, type: String?) {
        selections.edit().putString(selectionKey(host, path, response), type).apply()
    }

    private fun selectionKey(host: String, path: String, response: Boolean): String =
        (if (response) "response:" else "request:") + host + path.substringBefore('?')

    suspend fun load(): ProtobufCatalog = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked() }
    }

    private fun loadLocked(): ProtobufCatalog {
        if (mutableCatalog.value.loaded) return mutableCatalog.value
        try {
            if (archive.baseFile.exists() || File(archive.baseFile.path + ".bak").exists()) {
                val files = archive.openRead().use(ProtobufSources::readZip)
                val schema = ProtobufSchema.compile(files, context.cacheDir)
                sources = files
                mutableCatalog.value = ProtobufCatalog(schema, files.size, loaded = true)
            } else mutableCatalog.value = ProtobufCatalog(loaded = true)
        } catch (e: Exception) {
            mutableCatalog.value = ProtobufCatalog(error = e.message ?: "协议加载失败", loaded = true)
        }
        return mutableCatalog.value
    }

    suspend fun importDocuments(uris: List<Uri>): ProtobufCatalog = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            val additions = linkedMapOf<String, ByteArray>()
            for (uri in uris) {
                val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    ?: uri.lastPathSegment.orEmpty()
                val files = context.contentResolver.openInputStream(uri)?.use { input ->
                    when {
                        name.endsWith(".zip", true) -> ProtobufSources.readZip(input)
                        name.endsWith(".proto", true) -> mapOf(ProtobufSchema.validatePath(name) to ProtobufSources.readFile(input))
                        else -> error("请选择 .proto 或 .zip 文件")
                    }
                } ?: error("无法读取文件: " + name)
                for ((path, bytes) in files) {
                    require(additions.put(path, bytes) == null) { "所选文件中存在重复路径: " + path }
                }
                require(additions.size <= ProtobufSchema.MAX_FILES) { "协议文件不能超过 512 个" }
                require(additions.values.sumOf { it.size.toLong() } <= ProtobufSchema.MAX_SOURCE_BYTES) { "协议文件合计不能超过 8 MiB" }
            }
            val combined = sources + additions
            val schema = ProtobufSchema.compile(combined, context.cacheDir)
            val output = archive.startWrite()
            try {
                // AtomicFile owns the stream; finishWrite must flush/sync/close it itself.
                val zip = ZipOutputStream(output)
                for ((path, bytes) in combined) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                zip.finish()
                zip.flush()
                archive.finishWrite(output)
            } catch (e: Exception) {
                archive.failWrite(output)
                throw e
            }
            sources = combined
            ProtobufCatalog(schema, combined.size, loaded = true).also { mutableCatalog.value = it }
        }
    }

    suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            archive.delete()
            sources = emptyMap()
            selections.edit().clear().apply()
            mutableCatalog.value = ProtobufCatalog(loaded = true)
        }
    }

    companion object {
        @Volatile private var instance: ProtobufSchemaStore? = null
        fun get(context: Context): ProtobufSchemaStore = instance ?: synchronized(this) {
            instance ?: ProtobufSchemaStore(context.applicationContext as Application).also { instance = it }
        }
    }
}
