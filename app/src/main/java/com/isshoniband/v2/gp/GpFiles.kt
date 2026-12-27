package com.isshoniband.v2.gp

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val GP_MAX_BYTES = 16 * 1024 * 1024
private const val GP_MAX_UNPACKED = 24 * 1024 * 1024
private val hashPattern = Regex("[0-9a-f]{64}")

internal fun ByteArray.hexId() = joinToString("") { "%02x".format(it) }

/** Inspect the container without extracting anything to disk or trusting declared lengths. */
internal fun validateGp(file: File) {
    require(file.length() in 16L..GP_MAX_BYTES.toLong()) { "文件不完整或超过 16 MB" }
    val header = ByteArray(32)
    file.inputStream().use { it.read(header) }
    val magic = String(header, 0, 4, Charsets.ISO_8859_1)
    if (magic == "BCFS") return
    if (magic == "BCFZ") {
        val length = (0..3).sumOf { (header[it + 4].toInt() and 255) shl (8 * it) }
        require(length in 4..GP_MAX_UNPACKED) { "GPX 内容过大或损坏" }
        return
    }
    if (magic == "PK\u0003\u0004") {
        var found = false
        var total = 0
        var entries = 0
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            val buf = ByteArray(16384)
            while (true) {
                val item = zip.nextEntry ?: break
                val path = item.name.replace('\\', '/')
                require(++entries <= 512 && !path.startsWith('/') && ':' !in path && ".." !in path.split('/')) {
                    "文件目录异常"
                }
                val score = path == "Content/score.gpif"
                require(!(found && score)) { "乐谱内容重复" }
                var count = 0
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    total += n
                    count += n
                    require(total <= GP_MAX_UNPACKED) { "解压后超过 24 MB，请分段导出" }
                }
                if (score && count > 0) found = true
            }
        }
        require(found) { "没有找到 GP 乐谱内容" }
        return
    }
    val signature = String(header, 1, 30, Charsets.ISO_8859_1)
    require(Regex("^FICHIER GUITAR PRO v[345]\\.", RegexOption.IGNORE_CASE).containsMatchIn(signature)) {
        "请选择 Guitar Pro 乐谱（GP3、GP4、GP5、GPX 或 GP）"
    }
}

@Serializable
internal data class GpFile(val id: String, val name: String, val bytes: Long)

@Serializable
internal data class GpViewOptions(val track: Int = 0, val zoom: Int = 85, val profile: Int = 0)

internal data class GpSource(val info: GpFile, val file: File, val pending: Boolean = false) {
    fun discard() { if (pending) file.delete() }
}

/** GP files live outside both the media library and the transfer inbox. */
internal class GpFiles(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.filesDir, "gp")
    private val prefs = app.getSharedPreferences("gp-library", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private fun path(id: String): File {
        require(hashPattern.matches(id))
        return File(directory, id)
    }
    private inline fun <reified T> read(key: String): T? = runCatching {
        json.decodeFromString<T>(prefs.getString(key, null) ?: return null)
    }.getOrNull()

    fun entries() = prefs.all.keys.filter { it.startsWith("file.") }.mapNotNull { key ->
        read<GpFile>(key)?.takeIf { hashPattern.matches(it.id) && key == "file." + it.id }
    }.sortedBy { it.name.lowercase() }

    fun options(id: String) = read<GpViewOptions>("view." + id) ?: GpViewOptions()
    fun options(id: String, v: GpViewOptions) = prefs.edit().putString("view." + id, json.encodeToString(v)).apply()
    fun last(scope: String): String? = if (scope.isEmpty()) null else prefs.getString("last." + scope, null)
    fun alignment(id: String, scope: String) = if (scope.isEmpty()) null else read<GpAlignment>("at.$id.$scope")
    fun bind(id: String, scope: String, mapping: GpAlignment?) {
        if (scope.isEmpty()) return
        prefs.edit().putString("last." + scope, id)
            .putString("at.$id.$scope", mapping?.let { json.encodeToString(it) }).apply()
    }

    fun remove(item: GpFile): Boolean {
        val target = path(item.id)
        if (target.exists() && !target.delete()) return false
        val edit = prefs.edit().remove("file." + item.id).remove("view." + item.id)
        for ((key, value) in prefs.all) {
            if (key.startsWith("at." + item.id + ".") || (key.startsWith("last.") && value == item.id)) edit.remove(key)
        }
        edit.apply()
        return true
    }

    fun open(item: GpFile): GpSource {
        val target = path(item.id)
        require(target.isFile && target.length() == item.bytes) { "本机副本缺失，请重新导入" }
        return GpSource(item, target)
    }

    /** Called only after the parser AND first layout succeeded. Never overwrite an existing document. */
    fun accept(source: GpSource): GpSource {
        if (!source.pending) return source
        val target = path(source.info.id)
        directory.mkdirs()
        if (!target.exists()) check(source.file.renameTo(target)) { "无法保存乐谱，请检查可用空间" }
        else {
            require(target.length() == source.info.bytes) { "本机副本异常，请先移除再导入" }
            source.discard()
        }
        val key = "file." + source.info.id
        val info = read<GpFile>(key) ?: source.info
        prefs.edit().putString(key, json.encodeToString(info)).apply()
        return GpSource(info, target)
    }

    suspend fun stage(uri: Uri): GpSource {
        var temp: File? = null
        return try {
            withContext(Dispatchers.IO) {
                val resolver = app.contentResolver
                val name = runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull().orEmpty().filterNot { it.isISOControl() }.take(140).ifBlank { "未命名乐谱" }
                val part = File.createTempFile("gp_", ".part", app.cacheDir)
                temp = part
                val digest = MessageDigest.getInstance("SHA-256")
                val input = resolver.openInputStream(uri) ?: error("无法读取选中的文件")
                val bytes = input.use { copy(it, part, digest) }
                validateGp(part)
                GpSource(GpFile(digest.digest().hexId(), name, bytes), part, true)
            }.also { temp = null }
        } finally { temp?.delete() }
    }

    private suspend fun copy(input: InputStream, file: File, digest: MessageDigest): Long {
        var size = 0L
        file.outputStream().buffered().use { output ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                size += n
                require(size <= GP_MAX_BYTES) { "乐谱超过 16 MB，请去掉内嵌音频或分段导出" }
                digest.update(buf, 0, n)
                output.write(buf, 0, n)
            }
        }
        return size
    }
}
