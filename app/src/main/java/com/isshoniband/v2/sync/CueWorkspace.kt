package com.isshoniband.v2.sync

import kotlin.math.ceil
import kotlin.math.roundToLong

/** 音轨标签只在各自的轨内保证 ID 唯一。显示时不能占用曲目标签的 ID。 */
internal data class CueRow(val lane: CueLane, val cue: Cue) {
    val key get() = "${lane.id.length}:${lane.id}${cue.mark.id}"
    val title get() = cue.displayTitle()
}

internal fun Cue.displayTitle(hasVoice: Boolean = audio.isNotEmpty()): String =
    mark.name.ifBlank { text.ifBlank { if (hasVoice) "语音提示" else "音轨标签" } }

/** 改名、修改文字或微调提示时，不能把录音的拍内坐标重新量化到拍头。 */
internal fun Cue.withLabelEdits(edited: SongBookmark, caption: String, shift: Int): Cue {
    val sameBeat = edited.followsGrid && edited.bar == mark.bar && edited.beat == mark.beat
    val next = if (sameBeat) mark.copy(name = edited.name) else edited
    return copy(mark = next, phase = if (sameBeat) phase else 0.0,
        text = if (caption == text) text else caption.trim(), offsetMs = shift)
}

internal fun List<CueLane>.rows(grid: Grid): List<CueRow> =
    flatMap { lane -> lane.cues.map { CueRow(lane, it) } }.sortedBy { it.cue.anchor(grid) }

/** 提交前核对原记录。重录只替换同一条，暂不改其他音轨的开关。 */
internal fun List<CueLane>.editCue(original: CueRow?, next: Cue?, media: String, destination: String? = null): List<CueLane>? {
    if (original == null && destination == null) return next?.let { withPersonalCue(media, it) }
    val lane = firstOrNull { it.id == (original?.lane?.id ?: destination) } ?: return null
    val before = original?.cue
    if (before != null && before !in lane.cues) return null
    if (before != null && next != null && next.mark.id != before.mark.id) return null
    if (before == null && (next == null || lane.cues.any { it.mark.id == next.mark.id })) return null
    val cues = if (before == null) lane.cues + listOfNotNull(next)
        else lane.cues.mapNotNull { if (it.mark.id == before.mark.id) next else it }
    return map { if (it.id == lane.id) it.copy(cues = cues) else it }
}

internal const val VOICE_SAMPLE_RATE = 16_000
internal const val VOICE_MAX_FRAMES = VOICE_SAMPLE_RATE * 15

/** 一次试听只听正在编辑的这一句。时间轴零点为乐谱首拍，提前量只挪动触发时刻。 */
internal data class CueWindow(val start: Long, val insert: Long, val voiceEnd: Long, val stop: Long)

internal fun Grid.relativeBeats(from: Long, delta: Double): Long =
    anchorUs + (durationToBeat(fractionalBeat(from.toDouble()) + previewOrigin + delta) -
        durationToBeat(previewOrigin.toDouble())).roundToLong()

internal fun Cue.audition(grid: Grid, mediaEnd: Long, byteCount: Long = bytes): CueWindow? {
    val insert = time(grid) ?: return null
    if (insert < 0 || byteCount !in 2L..VOICE_MAX_FRAMES * 2L || byteCount % 2L != 0L) return null
    val length = byteCount * 1e6 / (2 * VOICE_SAMPLE_RATE)
    // 按混音器实际的变速映射反求最后一个样本的位置。含渐变、突变和非整数拍。
    val played = take?.let {
        val warp = CueWarp(grid, anchor(grid), it)
        var low = 0.0
        var high = length * 16
        repeat(36) {
            val mid = (low + high) / 2
            if (warp.originalUs(mid) < length) low = mid else high = mid
        }
        high
    } ?: length
    val voiceEnd = insert + ceil(played - 1e-4).toLong()
    val tail = grid.relativeBeats(voiceEnd, 2.0)
    val stop = if (mediaEnd > 0L) tail.coerceAtMost(maxOf(mediaEnd, voiceEnd)) else tail
    return CueWindow(grid.relativeBeats(insert, -2.0).coerceAtLeast(0), insert, voiceEnd, stop)
}

/** 工作区没有循环和自动退到小节头。只有从曲首点播放才带真实预备拍。 */
internal fun Grid.monitorPlan(from: Long, startUs: Long, epoch: Long, leadIn: Boolean): RoomPlan {
    val position = if (leadIn && from == 0L) countInStartUs(0L) else from
    return RoomPlan(epoch, PlanState.PLAYING, position, startUs, position, position, this, targetUs = from)
}

internal fun RoomPlan.monitorPosition(nowUs: Long, end: Long): Long =
    videoTimeUs(nowUs.toDouble()).roundToLong().coerceAtMost(end)

/** 输出补偿已用于渲染。此处只把采集时间放回同一单调时钟。 */
internal fun RoomPlan.captureAt(firstSampleUs: Long): CueMoment {
    val at = videoTimeUs(firstSampleUs.toDouble())
    return CueMoment(grid, at, isPlaying, 1.0)
}
