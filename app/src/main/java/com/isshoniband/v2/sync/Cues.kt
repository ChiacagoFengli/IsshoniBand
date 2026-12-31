package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class Cue(val mark: SongBookmark, val text: String = "", val offsetMs: Int = 0,
               val audio: String = "", val bytes: Long = 0,
               val take: CueTake? = null, val phase: Double = 0.0,
               val captionLength: Int = 2, val captionBeats: Boolean = false) {
    fun anchor(grid: Grid): Long {
        val k = mark.gridIndex(grid)
        return if (k == null || phase == 0.0) mark.exactUs(grid)
            else grid.anchorUs + grid.durationToBeat(k + phase).toLong()
    }
    fun time(grid: Grid): Long? = if (mark.issue(grid) != null) null else anchor(grid) + offsetMs * 1000L
}

@Serializable
data class CueLane(val id: String, val name: String, val media: String = "",
                   val enabled: Boolean = true, val cues: List<Cue> = emptyList())

internal fun List<CueLane>.moveMedia(old: String, new: String) =
    map { if (it.media == old) it.copy(media = new) else it }

internal fun List<CueLane>.remapMedia(names: Map<String,String>) =
    map { it.copy(media = names[it.media].orEmpty()) }

internal fun List<CueLane>.voices() = flatMap { it.cues }.filter { it.audio.isNotEmpty() }.associate { it.audio to it.bytes }

internal fun File.voice(hash: String): File {
    require(hash.matches(Regex("[0-9a-f]{64}")))
    return File(File(parentFile, "cue-voices"), hash)
}

internal fun List<CueLane>.validateLanes(files: Set<String>) {
    require(size <= 128 && distinctBy { it.id }.size == size)
    val sizes = voices()
    require(sizes.values.sum() <= 24L * 1024 * 1024 && sumOf { it.cues.size } <= 4096)
    for (lane in this) {
        require(lane.name.isNotBlank() && lane.name.length <= 100 && lane.id.length in 1..120)
        require(lane.media.isEmpty() || lane.media in files)
        require(lane.cues.distinctBy { it.mark.id }.size == lane.cues.size)
        for (cue in lane.cues) {
            val m = cue.mark
            require(m.offsetMs == 0 && !m.structural && m.id.length in 1..120 && m.name.length <= BookmarkNameLimit)
            require(m.positionMs in 0..BookmarkArchiveLimitMs && (m.bar == null && m.beat == null ||
                m.bar != null && m.bar in 1..1000000 && m.beat != null && m.beat in 1..12))
            require(cue.text.length <= 256 && cue.offsetMs in -60000..60000)
            require(cue.captionLength in CaptionLengthRange)
            require(cue.phase >= 0.0 && cue.phase < 1.0 && (cue.phase == 0.0 || m.followsGrid))
            if (cue.take != null) {
                require(cue.audio.isNotEmpty())
                cue.take.checkBounds()
            }
            if (cue.audio.isEmpty()) require(cue.bytes == 0L)
            else require(cue.audio.matches(Regex("[0-9a-f]{64}")) && cue.bytes in 2..480000 &&
                cue.bytes % 2 == 0L && sizes[cue.audio] == cue.bytes)
        }
    }
}

/** 只在确认保存时选择本机目标。空主轨只匹配空提示轨，原有静音选择始终保留。 */
internal fun List<CueLane>.withPersonalCue(media: String, cue: Cue): List<CueLane> {
    val lane = firstOrNull { it.enabled && it.media == media }
    if (lane != null) return map { if (it === lane) lane.copy(cues = lane.cues + cue) else it }
    val name = media.substringBeforeLast('.').take(90).takeIf { it.isNotBlank() }?.let { it + " · 提示" }
        ?: "提示轨 " + (size + 1)
    return this + CueLane(java.util.UUID.randomUUID().toString(), name, media, cues = listOf(cue))
}
