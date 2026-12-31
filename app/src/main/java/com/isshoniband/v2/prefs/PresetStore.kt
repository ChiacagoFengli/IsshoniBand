package com.isshoniband.v2.prefs
import com.isshoniband.v2.sync.*

import android.content.Context
import com.isshoniband.v2.sync.withArrangement
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.tempoCenti
import com.isshoniband.v2.sync.inVideoGrid
import com.isshoniband.v2.sync.SongBookmark
import com.isshoniband.v2.sync.ScorePoint
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
private data class VideoBook(val beatsPerBar: Int, val marks: List<SongBookmark>)

internal fun partSettingKey(kind: String, song: String, file: String, bytes: Long, modified: Long): String {
    val prefix = if (song.isEmpty() && kind == "point") "point.330" else "$kind.343:${song.length}:$song"
    return "$prefix:$bytes:$modified:$file"
}

internal fun renamedPart(old: String, raw: String): String? {
    val base = raw.trim()
    if (base.isBlank() || base == "." || base == ".." || base.any { it == '/' || it == '\\' || it.isISOControl() }) return null
    val ext = File(old).extension
    val name = if (ext.isBlank() || base.endsWith(".$ext", true)) base else "$base.$ext"
    return name.takeIf { it != old && !it.endsWith(".part", true) && it.toByteArray().size <= 235 }
}

/** 设备预设：跟耳机/输出链路绑定，换歌不影响 */
@Serializable
data class DevicePreset(
    val name: String,
    val audioOffsetMs: Int = 0,
    val hapticOffsetMs: Int = 0
)

/**
 * 曲目预设：跟这首歌绑定，BPM / 拍号 / 预备拍。旧首拍只用于升级迁移。
 * audioVolume 是旧版遗留字段（2.2.0 起音量是个人设置，不再随预设套用），保留只为兼容旧数据。
 */
@Serializable
data class TrackPreset(
    val name: String,
    val anchorUs: Long = 0L,
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val audioVolume: Int = 100,
    val countInBars: Int = 0,
    val bookmarks: List<SongBookmark> = emptyList(),
    val autoBpmCenti: Int? = null,
    val clickEnabled: Boolean = true,
    val countOnly: Boolean = false,
    val countInBeats: Int? = null,
    val lanes: List<CueLane> = emptyList()
) {
    fun grid(active: Boolean = clickEnabled) = Grid(bpm, beatsPerBar, anchorUs, active, countInBars, autoBpmCenti, countOnly = countOnly, countInBeats = countInBeats).withArrangement(bookmarks)
}

/** 音轨对齐：记录「本机分轨文件相对歌曲起点的偏移」，只有自己用得上 */
@Serializable
data class AlignmentPreset(
    val name: String,
    val trackStartOffsetMs: Int = 0
)

/**
 * 两套预设分开存：
 * - 设备预设：只影响本机，谁都能存
 * - 曲目预设和排练书签：保存在主机，成员只接收房间内的快照
 */
class PresetStore(context: Context) {

    internal val gp = com.isshoniband.v2.gp.GpFiles(context)
    private val directory = File(context.applicationContext.filesDir, "tracks")
    private val waves = com.isshoniband.v2.audio.waveformCache(context.applicationContext)
    private val oldFrames = context.applicationContext.getSharedPreferences("video_framing", Context.MODE_PRIVATE)
    private val sp = context.applicationContext
        .getSharedPreferences("isshoni_presets", Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val deviceSerializer = ListSerializer(DevicePreset.serializer())
    private val trackSerializer = ListSerializer(TrackPreset.serializer())
    private val alignmentSerializer = ListSerializer(AlignmentPreset.serializer())

    // 新定位和裁切属于分轨。旧曲目中存在差异的记录保留至用户主动重新定位。
    private fun pointKey(file: File, song: String = "") =
        partSettingKey("point", song, file.name, file.length(), file.lastModified())
    private fun frameKey(file: File, song: String = "") =
        partSettingKey("frame", song, file.name, file.length(), file.lastModified())

    private fun speedKey(file: File, song: String) =
        partSettingKey("rate", song, file.name, file.length(), file.lastModified())

    fun point(file: File, song: String = ""): ScorePoint? {
        val raw = sp.getString(pointKey(file, song), null)
            ?: sp.getString(pointKey(file), null) ?: return null
        return runCatching { json.decodeFromString(ScorePoint.serializer(), raw) }.getOrNull()
    }

    fun hasLegacyPoint(file: File): Boolean = readLibrary().files.owners(file.name).any {
        sp.contains(pointKey(file, it)) && point(file, it) != point(file)
    }

    fun setPoint(file: File, point: ScorePoint?) {
        val edit = sp.edit().putString(pointKey(file), point?.let { json.encodeToString(ScorePoint.serializer(), it) })
        readLibrary().files.owners(file.name).forEach { edit.remove(pointKey(file, it)) }
        edit.apply()
    }

    fun frame(file: File, song: String) = sp.getString(frameKey(file, song), null) ?: sp.getString(frameKey(file), null)
    fun setFrame(file: File, encoded: String) {
        val edit = sp.edit().putString(frameKey(file), encoded)
        readLibrary().files.owners(file.name).forEach { edit.remove(frameKey(file, it)) }
        edit.apply()
    }

    internal fun sourceGrid(file: File): Grid? = readLibrary().files.grids[file.name]
    // 保存本机视频的看谱拍数和书签，跟随文件改名、删除。与房间和其他曲目彻底分开。
    private fun videoKey(file: File, kind: String) =
        partSettingKey(kind, "", file.name, file.length(), file.lastModified())

    internal fun videoSource(file: File, room: Grid): Grid? {
        val source = sourceGrid(file)
        val beats = sp.getString(videoKey(file, "videoMeter"), null)?.toIntOrNull()
        return if (beats == null) source else (source ?: room).withBeats(beats)
    }

    internal fun setVideoMeter(file: File, room: Grid, beats: Int): Grid {
        val grid = (sourceGrid(file) ?: room).withBeats(beats)
        sp.edit().putString(videoKey(file, "videoMeter"), grid.beatsPerBar.toString()).apply()
        return grid
    }

    internal fun videoMarks(file: File, grid: Grid): List<SongBookmark> {
        val raw = sp.getString(videoKey(file, "videoMarks"), null) ?: return emptyList()
        val saved = runCatching { json.decodeFromString(VideoBook.serializer(), raw) }.getOrNull()
            ?: return emptyList()
        return saved.marks.map { it.inVideoGrid(saved.beatsPerBar, grid) }
    }
    internal fun setVideoMarks(file: File, grid: Grid, marks: List<SongBookmark>) {
        val book = VideoBook(grid.beatsPerBar, marks)
        sp.edit().putString(videoKey(file, "videoMarks"),
            if (marks.isEmpty()) null else json.encodeToString(VideoBook.serializer(), book)).apply()
    }

    internal fun speedChoice(file: File, song: String): Boolean? =
        sp.getString(speedKey(file, song), null)?.toBooleanStrictOrNull()
    internal fun setSpeed(file: File, song: String, follow: Boolean?) {
        sp.edit().putString(speedKey(file, song), follow?.toString()).apply()
    }
    internal fun packed(file: File, song: String, hash: String? = null): PackedTrack {
        val source = sourceGrid(file)
        return PackedTrack(file.name, file.length(), point(file, song), source?.tempoCenti(),
            speedChoice(file, song), hash, source?.beatsPerBar)
    }

    private fun android.content.SharedPreferences.Editor.copySettings(file: File, from: String, to: String) {
        if (from.isEmpty()) return
        putString(pointKey(file, to), sp.getString(pointKey(file, from), null))
        putString(frameKey(file, to), sp.getString(frameKey(file, from), null))
        putString(speedKey(file, to), sp.getString(speedKey(file, from), null))
    }

    private fun fileSettings(file: File, files: SongFiles) =
        (files.owners(file.name) + "").flatMap { listOf(pointKey(file, it), frameKey(file, it), speedKey(file, it)) } +
            listOf(videoKey(file, "videoMeter"), videoKey(file, "videoMarks"))


    internal fun removeGp(score: com.isshoniband.v2.gp.GpFile): Boolean {
        if (!gp.remove(score)) return false
        val old = readLibrary().files
        val key = gpDraftKey(score.id)
        val next = old.copy(cueDrafts = old.cueDrafts - key, drafts = old.drafts - key, grids = old.grids - key,
            loopMarks = old.loopMarks - "file:$key")
        if (old != next) saveLibrary(readLibrary().copy(files = next), selectedTrack())
        return true
    }

    fun removeFile(file: File): Boolean = synchronized(IMPORT_LOCK) {
        if (file.parentFile != directory || !file.isFile) return@synchronized false
        val original = readLibrary()
        val old = original.files
        val keys = fileSettings(file, old)
        if (!file.delete()) return@synchronized false
        waves.removed(file)
        val files = old.copy(
            drafts = old.drafts - file.name,
            presets = old.presets - file.name, extraSongs = old.extraSongs - file.name,
            chosen = old.chosen.filterValues { it != file.name },
            personalChosen = old.personalChosen.filterValues { it != file.name },
            cueDrafts = (old.cueDrafts - file.name).mapValues { it.value.moveMedia(file.name, "") },
            grids = old.grids - file.name,
            loopMarks = old.loopMarks - "file:${file.name}"
        )
        val tracks = readLibrary().tracks.map { it.copy(lanes = it.lanes.moveMedia(file.name, "")) }
        sp.edit().also { edit -> keys.forEach { edit.remove(it) } }
            .putString(KEY_TRACKS, json.encodeToString(trackSerializer, tracks))
            .putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), files)).apply()
        releaseVoices(original, SongLibrary(tracks,files))
        true
    }

    internal fun renameFile(file: File, base: String): File? = synchronized(IMPORT_LOCK) {
        val name = renamedPart(file.name, base) ?: return@synchronized null
        val target = File(directory, name)
        if (file.parentFile != directory || !file.isFile || target.exists()) return@synchronized null
        val previous = readLibrary().files
        val next = previous.moveFile(file.name, name)
        val old = fileSettings(file, previous).associateWith { sp.getString(it, null) }
        val hash = waves.known(file)
        if (!file.renameTo(target)) return@synchronized null
        val newKeys = fileSettings(target, next)
        val edit = sp.edit()
        old.keys.zip(newKeys).forEach { (before, after) ->
            edit.putString(after, old[before]).remove(before)
        }
        val originals = readLibrary().tracks
        edit.putString(KEY_TRACKS, json.encodeToString(trackSerializer, originals.map { it.copy(lanes = it.lanes.moveMedia(file.name, name)) }))
        if (!edit.putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), next)).commit()) {
            if (target.renameTo(file)) {
                val restore = sp.edit().putString(KEY_TRACKS, json.encodeToString(trackSerializer, originals))
                old.forEach { (key, value) -> restore.putString(key, value) }
                newKeys.forEach { restore.remove(it) }
                restore.putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), previous)).apply()
            }
            return@synchronized null
        }
        waves.renamed(file, target, hash)
        target
    }

    /** 只读一次旧版按文件保存的定位和画面，同名文件重新导入不套用旧记录。 */
    internal fun migratePoints(directory: File) {
        if (sp.getBoolean(KEY_UNIFIED, false)) return
        if (sp.getBoolean(KEY_SCOPED, false)) {
            val db = readLibrary()
            val change = sp.edit()
            for (file in directory.listFiles().orEmpty().filter { it.isFile && !it.name.endsWith(".part") }) {
                val owners = db.files.owners(file.name)
                for (kind in listOf("point", "frame")) {
                    fun k(song: String) = partSettingKey(kind, song, file.name, file.length(), file.lastModified())
                    val saved = owners.mapNotNull { sp.getString(k(it), null) }
                    val shared = sp.getString(k(""), null) ?: saved.firstOrNull() ?: continue
                    change.putString(k(""), shared)
                    for (name in owners) if (sp.getString(k(name), null) == shared) change.remove(k(name))
                }
            }
            change.putBoolean(KEY_UNIFIED, true).apply()
            return
        }
        val legacy = !sp.getBoolean(KEY_MIGRATED, false)
        val library = readLibrary()
        val edit = sp.edit()
        val files = if (directory.exists()) directory.listFiles() ?: return else emptyArray()
        for (file in files) {
            if (!file.isFile || file.name.endsWith(".part")) continue
            val point = sp.getString(pointKey(file), null)
                ?: if (legacy) library.legacyPoint(file.name)?.let { json.encodeToString(ScorePoint.serializer(), it) } else null
            val crop = oldFrames.getString("${file.name}:${file.length()}:${file.lastModified()}", null)
            for (song in listOf("")) {
                if (point != null) edit.putString(pointKey(file, song), point)
                if (crop != null) edit.putString(frameKey(file, song), crop)
            }
        }
        edit.putBoolean(KEY_MIGRATED, true).putBoolean(KEY_SCOPED, true).putBoolean(KEY_UNIFIED, true).apply()
    }

    // ---------- 设备预设 ----------

    fun devices(): List<DevicePreset> = readDevices()

    fun saveDevice(preset: DevicePreset) {
        val list = readDevices().filterNot { it.name == preset.name } + preset
        sp.edit()
            .putString(KEY_DEVICES, json.encodeToString(deviceSerializer, list))
            .putString(KEY_DEVICE_SELECTED, preset.name)
            .apply()
    }

    /** 编辑不会切换设备。改名跟随原选择，正在使用的预设只更新两项补偿。 */
    fun editDevice(original: DevicePreset, next: DevicePreset, prefs: LocalPrefs) {
        val list = readDevices().map { if (it.name == original.name) next else it }
        val change = sp.edit().putString(KEY_DEVICES, json.encodeToString(deviceSerializer, list))
        if (selectedDevice() == original.name) {
            change.putString(KEY_DEVICE_SELECTED, next.name)
            if (original.audioOffsetMs == prefs.audioOffsetMs && original.hapticOffsetMs == prefs.hapticOffsetMs) {
                prefs.audioOffsetMs = next.audioOffsetMs
                prefs.hapticOffsetMs = next.hapticOffsetMs
            }
        }
        change.apply()
    }

    fun deleteDevice(name: String) {
        val list = readDevices().filterNot { it.name == name }
        sp.edit()
            .putString(KEY_DEVICES, json.encodeToString(deviceSerializer, list))
            .apply()
        if (selectedDevice() == name) selectDevice("")
    }

    fun selectedDevice(): String = sp.getString(KEY_DEVICE_SELECTED, "") ?: ""

    fun selectDevice(name: String) {
        sp.edit().putString(KEY_DEVICE_SELECTED, name).apply()
    }

    // ---------- 曲目预设 ----------

    fun tracks(): List<TrackPreset> = readTracks()

    internal fun openSongBook(personal: Boolean = false) = HostSongBook(readLibrary(), personal, ::saveLibrary)

    /** 曲库试听时避免切换上次选中的歌曲。只有点「应用」才写本机曲库。 */
    internal fun previewBook(key: String, song: String = ""): HostSongBook {
        var saving = false
        val book = HostSongBook(readLibrary()) { next, _ ->
            if (saving) saveLibrary(next, selectedTrack())
        }
        if (song.isEmpty()) book.openFile(key) else book.openSong(song)
        saving = true
        return book
    }

    internal fun librarySnapshot() = readLibrary()

    internal fun sharing(songName: String, files: List<File>, personal: List<CueLane> = emptyList(), valid: () -> Boolean): SongPackage {
        val library = readLibrary()
        val arrangement = if (songName.isEmpty()) TrackPreset("独立分轨")
            else library.tracks.first { it.name == songName }.copy(anchorUs = 0, audioVolume = 100)
        val tracks = files.map { file ->
            check(valid() && file.isFile && file.parentFile == directory && !file.name.endsWith(".part", true))
            if (songName.isNotEmpty()) check(library.files.containsPart(songName, file.name))
            packed(file, songName, checkNotNull(waves.identify(file, valid)) { "读取分轨失败。" })
        }
        val share = arrangement.copy(lanes = personal)
        return SongPackage(share.formatVersion(), share, tracks,
            files.indexOfFirst { it.name == library.files.chosen[songName] }.takeIf { it >= 0 },
            if (songName.isEmpty()) emptyList() else library.files.loopMarks["preset:$songName"].orEmpty()).checked()
    }

    internal fun canReuse(file: File, item: PackedTrack) =
        (item.point == null || point(file) == item.point) &&
            (item.sourceCenti == null || sourceGrid(file)?.let { source ->
                source.tempoCenti() == item.sourceCenti &&
                    (item.sourceBeatsPerBar == null || item.sourceBeatsPerBar == source.beatsPerBar)
            } == true)

    /** 已有本地分轨绝不被改写。整个批次一次写入，接收曲目不改变当前所选。 */
    internal fun receiveParts(data: SongPackage, files: List<File>, added: Set<File>,
        asSong: Boolean, collect: String, follow: Boolean?): Pair<SongLibrary, String> = synchronized(IMPORT_LOCK) {
        var library = readLibrary()
        val editor = sp.edit()
        val name = if (asSong) {
            val restored = library.restore(data, files.map { it.name })
            library = restored.first
            restored.second
        } else collect
        if (collect.isNotEmpty()) require(library.tracks.any { it.name == collect })
        files.forEachIndexed { i, file ->
            val item = data.tracks[i]
            if (file in added) {
                item.point?.let { editor.putString(pointKey(file), json.encodeToString(ScorePoint.serializer(), it)) }
                item.sourceGrid(data.song.beatsPerBar)?.let { grid ->
                    val refs = library.files
                    library = library.copy(files = refs.copy(grids = refs.grids + (file.name to grid)))
                }
            } else check(canReuse(file, item)) { "本机定位有变化，请重新接收。" }
            if (asSong) editor.putString(speedKey(file, name), item.follow?.toString())
            if (collect.isNotEmpty()) {
                library = library.assignPart(collect, file.name, true)
                if (follow != null) editor.putString(speedKey(file, collect), follow.toString())
            }
        }
        editor.putString(KEY_TRACKS, json.encodeToString(trackSerializer, library.tracks))
            .putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), library.files)).apply()
        library to name
    }

    internal fun exportSong(name: String, directory: File, output: java.io.OutputStream, valid: () -> Boolean = { true }) {
        val book = readLibrary()
        val song = book.tracks.firstOrNull { it.name == name } ?: error("曲目已移除")
        val files = book.files.parts(name).map { key ->
            require(File(key).name == key)
            File(directory, key).also { require(it.isFile) { "分轨 $key 已移除" } }
        }
        val chosen = book.files.chosen[name]
        val manifest = SongPackage(song.formatVersion(), song.copy(anchorUs = 0, audioVolume = 100),
            files.map { packed(it, name) },
            if (chosen == null) files.indices.firstOrNull() else files.indexOfFirst { it.name == chosen }.takeIf { it >= 0 },
            book.files.loopMarks["preset:$name"].orEmpty())
        SongArchive.write(output, manifest, files, valid, directory)
    }

    internal fun importSong(input: java.io.InputStream, directory: File, valid: () -> Boolean = { true }): String =
        SongArchive.restore(input, directory, { com.isshoniband.v2.audio.AudioDecoder.validate(it) }, valid, waves) { data, files ->
            synchronized(IMPORT_LOCK) {
                check(valid()) { "操作已取消。" }
                val (next, name) = readLibrary().restore(data, files.map { it.name })
                val editor = sp.edit()
                files.forEachIndexed { i, file ->
                    editor.putString(speedKey(file, name), data.tracks[i].follow?.toString())
                    data.tracks[i].point?.let { point ->
                        val encoded = json.encodeToString(ScorePoint.serializer(), point)
                        editor.putString(pointKey(file), encoded)
                    }
                }
                check(editor.putString(KEY_TRACKS, json.encodeToString(trackSerializer, next.tracks))
                    .putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), next.files)).commit()) {
                    "曲目未能保存，请检查剩余空间。"
                }
                name
            }
        }

    private fun readLibrary(): SongLibrary {
        val raw = sp.getString(KEY_SONG_FILES, null)
        val files = if (raw.isNullOrEmpty()) SongFiles() else {
            runCatching { json.decodeFromString(SongFiles.serializer(), raw) }.getOrDefault(SongFiles())
        }
        return SongLibrary(readTracks(), files.copy(
            drafts = files.drafts.mapValues { it.value.singleFunctionMarks() },
            cueDrafts = files.cueDrafts.mapValues { it.value.singleFunctionLanes() }
        ))
    }

    private fun releaseVoices(old: SongLibrary, next: SongLibrary) {
        val obsolete = old.audioKeys() - next.audioKeys()
        if (obsolete.isEmpty()) return
        // Never remove a shared clip until the replacement library has reached disk.
        if (!sp.edit().commit()) return
        for (hash in obsolete - readLibrary().audioKeys()) {
            if (hash.matches(Regex("[a-f0-9]{64}"))) directory.voice(hash).delete()
        }
    }

    private fun saveLibrary(library: SongLibrary, selected: String) {
        val before = readLibrary()
        saveLinks(before.files, library, selected)
        releaseVoices(before, library)
    }

    private fun saveLinks(old: SongFiles, library: SongLibrary, selected: String, copyFrom: String = "") {
        val edit = sp.edit()
        val next = library.files
        if (old.presets != next.presets || old.extraSongs != next.extraSongs) {
            for (key in old.presets.keys + next.presets.keys) {
                val before = old.owners(key)
                val after = next.owners(key)
                if (before == after || File(key).name != key) continue
                val file = File(directory, key)
                for (song in after - before) edit.copySettings(file, copyFrom, song)
                for (song in before - after) edit.remove(pointKey(file, song)).remove(frameKey(file, song)).remove(speedKey(file, song))
            }
        }
        edit.putString(KEY_TRACKS, json.encodeToString(trackSerializer, library.tracks))
            .putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), next))
            .putString(KEY_TRACK_SELECTED, selected)
            .apply()
    }

    internal fun duplicateOrRename(source: String, target: String, rename: Boolean): Boolean = synchronized(IMPORT_LOCK) {
        val previous = readLibrary()
        val next = previous.duplicateOrRename(source, target, rename)
        if (next === previous) return@synchronized false
        val selected = selectedTrack()
        saveLinks(previous.files, next, if (rename && selected == source) target else selected, source)
        gp.copySong(source, target, move = rename)
        true
    }

    internal fun assignPart(name: String, key: String, add: Boolean): SongLibrary = synchronized(IMPORT_LOCK) {
        val previous = readLibrary()
        val next = previous.assignPart(name, key, add)
        if (next !== previous) saveLinks(previous.files, next, selectedTrack())
        next
    }

    fun deleteTrack(name: String) {
        val next = readLibrary().without(name)
        saveLibrary(next, selectedTrack().takeUnless { it == name }.orEmpty())
        gp.copySong(name, null, move = true)
    }

    fun selectedTrack(): String = sp.getString(KEY_TRACK_SELECTED, "") ?: ""

    // ---------- 音轨对齐 ----------

    fun alignments(): List<AlignmentPreset> = readAlignments()

    fun saveAlignment(preset: AlignmentPreset) {
        val list = readAlignments().filterNot { it.name == preset.name } + preset
        sp.edit()
            .putString(KEY_ALIGNMENTS, json.encodeToString(alignmentSerializer, list))
            .apply()
        selectAlignment(preset.name)
    }

    fun deleteAlignment(name: String) {
        val list = readAlignments().filterNot { it.name == name }
        sp.edit()
            .putString(KEY_ALIGNMENTS, json.encodeToString(alignmentSerializer, list))
            .apply()
        if (selectedAlignment() == name) selectAlignment("")
    }

    fun selectedAlignment(): String = sp.getString(KEY_ALIGNMENT_SELECTED, "") ?: ""

    fun selectAlignment(name: String) {
        sp.edit().putString(KEY_ALIGNMENT_SELECTED, name).apply()
    }

    private fun readAlignments(): List<AlignmentPreset> {
        val raw = sp.getString(KEY_ALIGNMENTS, null) ?: return emptyList()
        return try {
            json.decodeFromString(alignmentSerializer, raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readDevices(): List<DevicePreset> {
        val raw = sp.getString(KEY_DEVICES, null) ?: return emptyList()
        return try {
            json.decodeFromString(deviceSerializer, raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun readTracks(): List<TrackPreset> {
        val raw = sp.getString(KEY_TRACKS, null) ?: return emptyList()
        return try {
            json.decodeFromString(trackSerializer, raw).map { it.singleFunctionLabels() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private companion object {
        val IMPORT_LOCK = Any()
        const val KEY_UNIFIED = "unifiedMedia345"
        const val KEY_SCOPED = "scopedMedia343"
        const val KEY_MIGRATED = "scorePointMigration330"
        const val KEY_DEVICES = "devicePresets"
        const val KEY_DEVICE_SELECTED = "deviceSelected"
        const val KEY_TRACKS = "trackPresets"
        const val KEY_SONG_FILES = "songFiles"
        const val KEY_TRACK_SELECTED = "trackSelected"
        const val KEY_ALIGNMENTS = "timingPresets"
        const val KEY_ALIGNMENT_SELECTED = "timingSelected"
    }
}
