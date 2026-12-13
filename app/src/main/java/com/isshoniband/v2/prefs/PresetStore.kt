package com.isshoniband.v2.prefs

import android.content.Context
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.SongBookmark
import com.isshoniband.v2.sync.ScorePoint
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** 设备预设：跟耳机/输出链路绑定，换歌不影响 */
@Serializable
data class DevicePreset(
    val name: String,
    val audioOffsetMs: Int = 0,
    val hapticOffsetMs: Int = 0,
    val hapticEnabled: Boolean = true,
    val hapticStrength: Int = 60,
    val metronomeVolume: Int = 80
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
    val autoBpmCenti: Int? = null
) {
    fun grid(active: Boolean = true) = Grid(bpm, beatsPerBar, anchorUs, active, countInBars, autoBpmCenti)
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

    private val sp = context.applicationContext
        .getSharedPreferences("isshoni_presets", Context.MODE_PRIVATE)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val deviceSerializer = ListSerializer(DevicePreset.serializer())
    private val trackSerializer = ListSerializer(TrackPreset.serializer())
    private val alignmentSerializer = ListSerializer(AlignmentPreset.serializer())

    // 定位和曲目分开存。即使两条分轨用同一首歌，也绝不能共用文件起点。
    private fun pointKey(file: File) = "point.330:${file.length()}:${file.lastModified()}:${file.name}"

    fun point(file: File): ScorePoint? = sp.getString(pointKey(file), null)?.let { raw ->
        runCatching { json.decodeFromString(ScorePoint.serializer(), raw) }.getOrNull()
    }

    fun setPoint(file: File, point: ScorePoint?) {
        val key = pointKey(file)
        if (point == null) sp.edit().remove(key).apply()
        else sp.edit().putString(key, json.encodeToString(ScorePoint.serializer(), point)).apply()
    }

    fun removeFile(file: File): Boolean {
        val key = pointKey(file)
        if (!file.delete()) return false
        sp.edit().remove(key).apply()
        return true
    }

    /** 只在首次启动时迁移当时就存在的文件。之后导入同名文件不能套用旧位置。 */
    internal fun migratePoints(directory: File) {
        if (sp.getBoolean(KEY_MIGRATED, false)) return
        val library = readLibrary()
        val edit = sp.edit()
        val files = if (directory.exists()) directory.listFiles() ?: return else emptyArray()
        for (file in files) {
            if (!file.isFile || file.name.endsWith(".part")) continue
            val point = library.legacyPoint(file.name) ?: continue
            if (!sp.contains(pointKey(file))) edit.putString(pointKey(file), json.encodeToString(ScorePoint.serializer(), point))
        }
        edit.putBoolean(KEY_MIGRATED, true).apply()
    }

    // ---------- 设备预设 ----------

    fun devices(): List<DevicePreset> = readDevices()

    fun saveDevice(preset: DevicePreset) {
        val list = readDevices().filterNot { it.name == preset.name } + preset
        sp.edit()
            .putString(KEY_DEVICES, json.encodeToString(deviceSerializer, list))
            .apply()
        selectDevice(preset.name)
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

    internal fun openSongBook() = HostSongBook(readLibrary(), ::saveLibrary)

    /** 曲库试听时避免切换上次选中的歌曲。只有点「应用」才写本机曲库。 */
    internal fun previewBook(key: String): HostSongBook {
        var saving = false
        val book = HostSongBook(readLibrary()) { next, _ ->
            if (saving) saveLibrary(next, selectedTrack())
        }
        book.openFile(key)
        saving = true
        return book
    }

    private fun readLibrary(): SongLibrary {
        val raw = sp.getString(KEY_SONG_FILES, null)
        val files = if (raw.isNullOrEmpty()) SongFiles() else {
            runCatching { json.decodeFromString(SongFiles.serializer(), raw) }.getOrDefault(SongFiles())
        }
        return SongLibrary(readTracks(), files)
    }

    private fun saveLibrary(library: SongLibrary, selected: String) {
        // 草稿转成预设时，同一次写入保存书签、文件映射和选中的曲目。
        sp.edit()
            .putString(KEY_TRACKS, json.encodeToString(trackSerializer, library.tracks))
            .putString(KEY_SONG_FILES, json.encodeToString(SongFiles.serializer(), library.files))
            .putString(KEY_TRACK_SELECTED, selected)
            .apply()
    }

    fun deleteTrack(name: String) {
        val next = readLibrary().without(name)
        saveLibrary(next, selectedTrack().takeUnless { it == name }.orEmpty())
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
            json.decodeFromString(trackSerializer, raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private companion object {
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
