package com.isshoniband.v2.prefs
import com.isshoniband.v2.sync.*

import com.isshoniband.v2.audio.WaveCache
import com.isshoniband.v2.audio.writeHashed
import com.isshoniband.v2.sync.ScorePoint
import com.isshoniband.v2.sync.BookmarkNameLimit
import com.isshoniband.v2.sync.BookmarkCountLimit
import com.isshoniband.v2.sync.BookmarkArchiveLimitMs
import com.isshoniband.v2.sync.RoomBpmRange
import com.isshoniband.v2.sync.CountInBeatRange
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.BeatsPerBarRange
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.*
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** 文件顺序就是曲目内的分轨顺序。仅保存演奏数据，不读取设备、耳机、网络和外观偏好。 */
@Serializable
data class PackedTrack(
    val name: String, val bytes: Long, val point: ScorePoint? = null,
    val sourceCenti: Int? = null, val follow: Boolean? = null,
    val sha256: String? = null,
    // 旧包只有曲目拍数；新包的独立分轨记住自己的拍数。
    val sourceBeatsPerBar: Int? = null
) {
    fun sourceGrid(fallback: Int): Grid? = sourceCenti?.let {
        Grid(beatsPerBar = sourceBeatsPerBar ?: fallback).withAutoTempo(it)
    }
}

@Serializable
data class SongPackage(
    val format: Int,
    val song: TrackPreset,
    val tracks: List<PackedTrack>,
    val chosen: Int? = null,
    val loop: List<String> = emptyList()
) {
    fun checked(): SongPackage {
        song.lanes.validateLanes(tracks.map { it.name }.toSet())
        require(format in song.formatVersion()..3) { "这个曲目包需要使用更新的版本打开。" }
        require(song.name.isNotBlank() && song.name.length <= 180 && song.name.none { it.isISOControl() })
        require(song.bpm in RoomBpmRange && song.beatsPerBar in 1..12 && song.countInBars in 0..8)
        require(song.countInBeats == null || song.countInBeats in CountInBeatRange)
        require(song.autoBpmCenti == null || song.autoBpmCenti in 3000..32500)
        require(song.anchorUs == 0L)
        val marks = song.bookmarks
        require(marks.none { it.name.length > BookmarkNameLimit }) { "有书签名称过长，请缩短至 ${BookmarkNameLimit} 字以内。" }
        require(marks.size <= BookmarkCountLimit && marks.map { it.id }.distinct().size == marks.size)
        require(marks.all { mark ->
            mark.validOffset && mark.id.isNotBlank() && mark.id.length <= 120 &&
                mark.positionMs in 0L..BookmarkArchiveLimitMs &&
                ((mark.bar == null && mark.beat == null) ||
                    (mark.bar != null && mark.bar in 1..1_000_000 && mark.beat != null && mark.beat in 1..12))
        })
        require(loop.isEmpty() || (loop.size == 2 && loop.distinct().size == 2 && loop.all { id -> marks.any { it.id == id } }))
        require(tracks.size <= 128 && tracks.map { it.name }.distinct().size == tracks.size)
        require(chosen == null || chosen in tracks.indices)
        require(tracks.all { item ->
            val name = item.name
            val p = item.point
            name.isNotBlank() && name != "." && name != ".." && name.toByteArray().size <= 235 &&
                !name.endsWith(".part", ignoreCase = true) && name.none { it == '/' || it == '\\' || it.isISOControl() } &&
                item.bytes in 1L..8_589_934_592L &&
                (item.sourceCenti == null || item.sourceCenti in 3000..32500) &&
                (item.sourceBeatsPerBar == null || item.sourceBeatsPerBar in BeatsPerBarRange && item.sourceCenti != null) &&
                (item.sha256 == null || item.sha256.length == 64 && item.sha256.all { it in '0'..'9' || it in 'a'..'f' }) &&
                (p == null || ((p.savedBeatsPerBar == null || p.savedBeatsPerBar in BeatsPerBarRange) &&
                    p.fileUs in -MAX_TIME_US..MAX_TIME_US && p.bar in 1..1_000_000 && p.beat in 1..12 &&
                    (p.second == null || (p.second.fileUs in 0..MAX_TIME_US && p.second.fileUs > p.fileUs &&
                        p.second.bar in 1..1_000_000 && p.second.beat in 1..12))))
        }) { "曲目中的分轨信息无效。" }
        require(tracks.sumOf { it.bytes } <= 16L * 1024 * 1024 * 1024)
        return this
    }
    companion object { private const val MAX_TIME_US = 86_400_000_000L }
}

internal fun TrackPreset.formatVersion() = when {
    bookmarks.any { it.offsetMs != 0 } -> 3
    lanes.isNotEmpty() || bookmarks.any { it.structural } -> 2
    else -> 1
}

internal object SongArchive {
    private const val INDEX = "isshoni.json"
    private const val MANIFEST_LIMIT = 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun write(output: OutputStream, manifest: SongPackage, files: List<File>, valid: () -> Boolean = { true }, directory: File? = null) {
        manifest.checked()
        require(files.size == manifest.tracks.size)
        val bytes = json.encodeToString(SongPackage.serializer(), manifest).toByteArray()
        require(bytes.size <= MANIFEST_LIMIT)
        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            zip.putNextEntry(ZipEntry(INDEX))
            zip.write(bytes)
            zip.closeEntry()
            // 音视频本身已经压缩。直接流式写入，保持原始文件与定位不变。
            zip.setLevel(0)
            val buffer = ByteArray(64 * 1024)
            files.forEachIndexed { i, file ->
                val track = manifest.tracks[i]
                require(file.name == track.name && file.isFile && file.length() == track.bytes) { "分轨有变化，请重新导出。" }
                zip.putNextEntry(ZipEntry("media/$i"))
                val written = file.inputStream().use { copyBounded(it, zip, track.bytes, buffer, valid) }
                check(written == track.bytes)
                zip.closeEntry()
            }
            manifest.song.lanes.voices().forEach { (hash, size) ->
                val src = requireNotNull(directory).voice(hash)
                require(src.isFile && src.length() == size) { "提示语音缺失，请重新录制。" }
                zip.putNextEntry(ZipEntry("cue/$hash"))
                src.inputStream().use { check(copyBounded(it, zip, size, buffer, valid) == size) }
                zip.closeEntry()
            }
        }
    }

    /** 只接收固定顺序的条目，外部路径永不作为解压目标。全部可解码才同时提交。 */
    fun <T> restore(
        input: InputStream, directory: File, validate: (File) -> Unit,
        valid: () -> Boolean = { true }, waves: WaveCache? = null, commit: (SongPackage, List<File>) -> T
    ): T {
        check(directory.isDirectory || directory.mkdirs()) { "无法打开本机曲库。" }
        val staging = mutableListOf<File>()
        val voices = linkedMapOf<File,File>()
        val newVoices = mutableListOf<File>()
        val hashes = mutableListOf<String>()
        val additions = mutableListOf<File>()
        var saved = false
        try {
            val manifest = ZipInputStream(BufferedInputStream(input)).use { zip ->
                require(zip.nextEntry?.name == INDEX) { "请选择一休尼帮多导出的曲目包。" }
                val header = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                copyBounded(zip, header, MANIFEST_LIMIT.toLong(), buffer, valid)
                val data = json.decodeFromString(SongPackage.serializer(), header.toString("UTF-8")).checked()
                require(data.tracks.sumOf { it.bytes } + 4_194_304 < directory.usableSpace) { "手机空间不足，无法导入全部分轨。" }
                data.tracks.forEachIndexed { i, track ->
                    require(zip.nextEntry?.name == "media/$i") { "曲目缺少分轨。" }
                    val temp = File.createTempFile("song-", ".part", directory)
                    staging.add(temp)
                    hashes += writeHashed(temp) { output ->
                        val length = copyBounded(zip, output, track.bytes, buffer, valid)
                        require(length == track.bytes) { "分轨不完整，请重新导入。" }
                    }
                    require(track.sha256 == null || track.sha256 == hashes.last()) { "分轨内容和清单不符。" }
                    validate(temp)
                }
                data.song.lanes.voices().forEach { (hash,size) ->
                    require(zip.nextEntry?.name == "cue/$hash") { "曲目缺少提示语音。" }
                    val temp = File.createTempFile("cue-", ".part", directory)
                    voices[temp] = directory.voice(hash)
                    require(writeHashed(temp) { output ->
                        require(copyBounded(zip, output, size, buffer, valid) == size)
                    } == hash) { "提示语音校验失败。" }
                }
                require(zip.nextEntry == null) { "曲目包包含未登记的文件。" }
                data
            }
            check(valid()) { "操作已取消。" }
            staging.forEachIndexed { i, temp ->
                val original = File(directory, manifest.tracks[i].name)
                var target = original
                var suffix = 2
                val ext = original.extension.let { if (it.isEmpty()) "" else ".$it" }
                while (target.exists()) {
                    target = File(directory, "${original.nameWithoutExtension} (${suffix++})$ext")
                }
                Files.move(temp.toPath(), target.toPath())
                additions.add(target)
            }
            check(valid()) { "操作已取消。" }
            voices.forEach { (temp, file) ->
                file.parentFile!!.mkdirs()
                if (!file.exists()) {
                    Files.move(temp.toPath(), file.toPath())
                    newVoices += file
                } else require(file.readBytes().contentEquals(temp.readBytes()))
            }
            val result = commit(manifest, additions.toList())
            saved = true
            additions.forEachIndexed { i, file -> waves?.register(file, hashes[i]) }
            return result
        } finally {
            voices.keys.forEach { it.delete() }
            if (!saved) newVoices.forEach { it.delete() }
            staging.forEach { it.delete() }
            if (!saved) additions.forEach { it.delete() }
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long, buffer: ByteArray, valid: () -> Boolean): Long {
        var total = 0L
        while (true) {
            check(valid()) { "操作已取消。" }
            val length = input.read(buffer)
            if (length < 0) return total
            total += length
            require(total <= limit) { "曲目包与分轨清单不符。" }
            output.write(buffer, 0, length)
        }
    }
}
