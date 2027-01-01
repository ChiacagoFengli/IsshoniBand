package com.isshoniband.v2.gp

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile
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
        // Some Guitar Pro writers reverse the two sizes in the streaming
        // data descriptors. Use the ZIP directory, then verify the actual
        // inflated length and CRC for every entry, including embedded audio.
        ZipFile(file).use { zip ->
            require(zip.size() in 1..512) { "文件目录异常" }
            val buf = ByteArray(16384)
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val item = entries.nextElement()
                val path = item.name.replace('\\', '/')
                require(!path.startsWith('/') && ':' !in path && ".." !in path.split('/')) {
                    "文件目录异常"
                }
                val score = path == "Content/score.gpif"
                require(!(found && score)) { "乐谱内容重复" }
                val crc = CRC32()
                var count = 0
                zip.getInputStream(item).use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= GP_MAX_UNPACKED) { "解压后超过 24 MB，请分段导出" }
                        count += n
                        crc.update(buf, 0, n)
                    }
                }
                require(count.toLong() == item.size && crc.value == item.crc) { "GP 文件校验失败，请重新获取原谱" }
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
internal data class GpFile(
    val id: String, val name: String, val bytes: Long,
    val meter: Int = 0, val bpmCenti: Int = 0, val beats: Double = 0.0, val visits: Int = 0
) {
    fun grid() = if (meter in 1..4 && bpmCenti in 3000..32500 && beats > 0 && beats <= 8192 * 255 * 4)
        com.isshoniband.v2.sync.Grid(beatsPerBar = meter).withAutoTempo(bpmCenti) else null

    // Used to restore solo practice before the reader opens. Legacy files only
    // cached whole regular bars. A variable score always has an explicit visit count.
    fun matches(anchor: GpAlignment): Boolean {
        if (grid() == null || anchor.offset < -9999 * anchor.meter || !(anchor.offset < beats)) return false
        if (meter == 1) return anchor.visit in 0 until visits && anchor.beat in 0..254
        return anchor.meter == meter && anchor.visit in 0 until (beats / meter).toInt() && anchor.beat in 0 until meter
    }
}

internal enum class GpLayout(val label: String) { AUTO("自动"), HORIZONTAL("横向滚动"), PAGE("逐行翻谱") }

@Serializable
internal data class GpViewOptions(
    val track: Int = 0, val zoom: Int = 85, val profile: Int = 0, val layout: GpLayout = GpLayout.AUTO
)

internal data class GpSource(val info: GpFile, val file: File, val pending: Boolean = false) {
    fun discard() { if (pending) file.delete() }
}

/** GP 与音视频共用曲目，原件按内容去重，不能送给音频解码器或自动对外分享。 */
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

    fun hasOptions(id: String) = prefs.contains("view.$id")
    fun options(id: String) = read<GpViewOptions>("view." + id) ?: GpViewOptions()
    fun options(id: String, v: GpViewOptions) = prefs.edit().putString("view." + id, json.encodeToString(v)).apply()
    fun find(id: String?): GpFile? = id?.takeIf(hashPattern::matches)?.let {
        read<GpFile>("file.$it")?.takeIf { f -> f.id == it }
    }

    // 旧 352 只记了 last 和 at，首次编辑时将本曲已定位的谱一起带入。
    private fun ids(scope: String): Set<String> {
        if (scope.isBlank()) return emptySet()
        prefs.getStringSet("parts.$scope", null)?.let { return it.toSet() }
        val last = prefs.getString("last.$scope", null)
        return buildSet {
            if (last != null && hashPattern.matches(last)) add(last)
            for (key in prefs.all.keys) {
                if (key.length == 68 + scope.length && key.startsWith("at.") && key.endsWith(".$scope")) {
                    key.substring(3, 67).takeIf(hashPattern::matches)?.let { add(it) }
                }
            }
        }
    }

    fun parts(scope: String) = ids(scope).mapNotNull(::find).sortedBy { it.name.lowercase() }

    fun last(scope: String): String? = if (scope.isBlank()) null else
        prefs.getString("last.$scope", null)?.takeIf { it in ids(scope) && find(it) != null }

    fun alignment(id: String, scope: String) = if (scope.isBlank()) null else read<GpAlignment>("at.$id.$scope")

    fun draftAlignment(id: String) = read<GpAlignment>("draft.$id")

    fun setDraftAlignment(id: String, mapping: GpAlignment?) {
        if (find(id) != null)
            prefs.edit().putString("draft.$id", mapping?.let { json.encodeToString(it) }).apply()
    }

    fun attach(id: String, scope: String, select: Boolean = true) {
        if (scope.isBlank() || find(id) == null) return
        val parts = ids(scope)
        val edit = prefs.edit().putStringSet("parts.$scope", parts + id)
        if (select || last(scope) == null) edit.putString("last.$scope", id)
        edit.apply()
    }

    fun bind(id: String, scope: String, mapping: GpAlignment?) {
        if (scope.isBlank() || find(id) == null) return
        prefs.edit().putStringSet("parts.$scope", ids(scope) + id).putString("last.$scope", id)
            .putString("at.$id.$scope", mapping?.let { json.encodeToString(it) }).apply()
    }

    fun detach(id: String, scope: String) {
        if (scope.isBlank()) return
        val left = ids(scope) - id
        val edit = prefs.edit().putStringSet("parts.$scope", left).remove("at.$id.$scope")
        if (last(scope) == id) edit.putString("last.$scope", left.sorted().firstOrNull())
        edit.apply()
    }

    fun copySong(source: String, target: String?, move: Boolean) {
        if (source.isBlank() || source == target) return
        val edit = prefs.edit()
        val parts = ids(source)
        if (!target.isNullOrBlank()) {
            edit.putStringSet("parts.$target", parts).putString("last.$target", last(source))
            for (id in parts) edit.putString("at.$id.$target", prefs.getString("at.$id.$source", null))
        }
        if (move) {
            edit.remove("parts.$source").remove("last.$source")
            for (id in parts) edit.remove("at.$id.$source")
        }
        edit.apply()
    }

    fun marks(id: String) = read<List<com.isshoniband.v2.sync.SongBookmark>>("marks.$id").orEmpty()
    fun marks(id: String, values: List<com.isshoniband.v2.sync.SongBookmark>) {
        if (find(id) != null) prefs.edit().putString("marks.$id", json.encodeToString(values)).apply()
    }

    fun remove(item: GpFile): Boolean {
        val target = path(item.id)
        if (target.exists() && !target.delete()) return false
        val edit = prefs.edit().remove("file." + item.id).remove("view." + item.id).remove("marks." + item.id)
            .remove("draft." + item.id)
        for ((key, value) in prefs.all) {
            if (key.startsWith("at." + item.id + ".")) edit.remove(key)
            if (key.startsWith("parts.") && value is Set<*> && item.id in value)
                edit.putStringSet(key, value.filterIsInstance<String>().toSet() - item.id)
            if (key.startsWith("last.") && value == item.id)
                edit.putString(key, (ids(key.removePrefix("last.")) - item.id).sorted().firstOrNull())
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
    fun accept(source: GpSource, chart: GpChart? = null): GpSource {
        val course = chart?.course()
        val metadata = when {
            course == null -> source.info
            course.warning != null -> source.info.copy(meter = 0, bpmCenti = 0, beats = 0.0, visits = 0)
            else -> source.info.copy(meter = course.meter, bpmCenti = kotlin.math.round(chart.bpm * 100).toInt(),
                beats = course.length, visits = course.order.size)
        }
        if (!source.pending && source.info != metadata) {
            prefs.edit().putString("file." + source.info.id, json.encodeToString(metadata)).apply()
            return source.copy(info = metadata)
        }
        if (!source.pending) return source
        val target = path(source.info.id)
        directory.mkdirs()
        if (!target.exists()) check(source.file.renameTo(target)) { "无法保存乐谱，请检查可用空间" }
        else {
            require(target.length() == source.info.bytes) { "本机副本异常，请先移除再导入" }
            source.discard()
        }
        val key = "file." + source.info.id
        val old = read<GpFile>(key)
        val info = if (old == null) metadata else if (chart != null) metadata.copy(name = old.name) else old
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
