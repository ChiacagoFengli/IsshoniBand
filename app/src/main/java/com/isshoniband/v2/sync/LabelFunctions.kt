package com.isshoniband.v2.sync

import java.util.UUID

internal val CaptionLengthRange = 1..9999

/** 文字的起止都放在本机谱位上。按秒要先回到播放器时间，避免自由播放或对拍时把秒数也拉伸。 */
internal data class CaptionWindow(val start: Long, val end: Double, val text: String) {
    fun visible(entry: Long, now: Double) = start >= entry && now >= start && now < end
}

internal fun Cue.captionWindow(grid: Grid, video: VideoAudio? = null,
                               strict: TrackTiming = TrackTiming()): CaptionWindow? {
    if (text.isBlank() || captionLength !in CaptionLengthRange) return null
    val start = time(grid) ?: return null
    val end = if (captionBeats) grid.relativeBeats(start, captionLength.toDouble()).toDouble() else {
        val duration = captionLength * 1_000_000.0
        if (video == null || video.timing == strict) start + duration else {
            val atFile = strict.at(start.toDouble())
            val playback = video.timing?.scoreAt(atFile) ?: atFile
            video.cueUs(playback + duration, strict)
        }
    }
    return CaptionWindow(start, end, text)
}

internal enum class LabelFunction { PLAIN, METER, TEMPO, AUDIO, TEXT }

internal val SongBookmark.function get() = when {
    meterChange != null -> LabelFunction.METER
    tempoChange != null -> LabelFunction.TEMPO
    else -> LabelFunction.PLAIN
}

internal val Cue.function get() = when {
    audio.isNotEmpty() -> LabelFunction.AUDIO
    text.isNotBlank() -> LabelFunction.TEXT
    else -> LabelFunction.PLAIN
}

internal fun SongBookmark.plain() = copy(meterChange = null, tempoChange = null, oneBar = false, rampBeats = 0)

internal fun Cue.withoutCaption() = copy(text = "", captionLength = 2, captionBeats = false)
internal fun Cue.withoutRecording() = copy(audio = "", bytes = 0L, take = null)

/** 旧数据一条能带两种功能。第一条沿用 ID（包括循环端点），另一条 ID 在重读、导入时必须稳定。 */
private fun MutableSet<String>.companionId(id: String): String {
    var suffix = 0
    while (true) {
        val candidate = UUID.nameUUIDFromBytes("label3510:$id:${suffix++}".toByteArray()).toString()
        if (add(candidate)) return candidate
    }
}

internal fun List<SongBookmark>.singleFunctionMarks(): List<SongBookmark> {
    if (none { it.meterChange != null && it.tempoChange != null }) return this
    val ids = mapTo(hashSetOf()) { it.id }
    var space = BookmarkCountLimit - size
    return flatMap { mark ->
        if (mark.meterChange == null || mark.tempoChange == null || space <= 0) listOf(mark) else {
            space--
            listOf(mark.copy(tempoChange = null, rampBeats = 0),
                mark.copy(id = ids.companionId(mark.id), meterChange = null, oneBar = false))
        }
    }
}

internal fun List<CueLane>.singleFunctionLanes(): List<CueLane> {
    var space = 4096 - sumOf { it.cues.size }
    if (space <= 0 || none { lane -> lane.cues.any { it.audio.isNotEmpty() && it.text.isNotBlank() } }) return this
    return map { lane ->
        val ids = lane.cues.mapTo(hashSetOf()) { it.mark.id }
        lane.copy(cues = lane.cues.flatMap { cue ->
            if (cue.audio.isEmpty() || cue.text.isBlank() || space <= 0) listOf(cue) else {
                space--
                listOf(cue.withoutCaption(), cue.withoutRecording().copy(
                    mark = cue.mark.copy(id = ids.companionId(cue.mark.id))))
            }
        })
    }
}

internal fun Cue.singleFunction() = !mark.structural && (audio.isEmpty() || text.isBlank())

/** 跨层移动沿用原 ID，只有目标中已有同名 ID 才换新，绝不能覆盖原有的另一条。 */
internal fun SongBookmark.uniqueAgainst(ids: Collection<String>): SongBookmark =
    if (id !in ids) this else copy(id = ids.toMutableSet().companionId(id))
