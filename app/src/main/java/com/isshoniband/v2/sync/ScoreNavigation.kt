package com.isshoniband.v2.sync

import kotlin.math.floor
import kotlin.math.roundToLong

internal enum class VideoMode(val label: String, val shortLabel: String) {
    FREE("自由播放", "自由"), BEAT("整拍对齐", "对拍"), SYNC("严格同步", "同步")
}

internal enum class BackStep {
    BEAT, BAR, FOUR_BARS;

    fun beats(grid: Grid): Long = when (this) {
        BEAT -> 1L
        BAR -> grid.beatsPerBar.toLong()
        FOUR_BARS -> 4L * grid.beatsPerBar
    }
}

/** 用乐谱写入时的微秒舍入规则比较。边界内 1 微秒退到该拍，正好压线退到前一拍。 */
internal fun Grid.beatAt(us: Long): Long {
    val guess = floor(fractionalBeat(us.toDouble())).toLong()
    return when {
        anchorUs + scoreTimeUs(guess + 1) <= us -> guess + 1
        anchorUs + scoreTimeUs(guess) > us -> guess - 1
        else -> guess
    }
}

internal fun Grid.previousLine(us: Long, step: BackStep, minimumUs: Long = 0L): Long {
    if (us <= minimumUs) return minimumUs
    val before = beatAt(us - 1L)
    val bar = barOf(before)
    val k = when (step) {
        BackStep.BEAT -> before
        BackStep.BAR -> firstOf(bar)
        BackStep.FOUR_BARS -> firstOf(bar - 3)
    }
    return (anchorUs + scoreTimeUs(k)).coerceAtLeast(minimumUs)
}

/** 播放时相邻拍/小节的开头，暂停时仍可退到刚经过的拍线。 */
internal fun Grid.stepTarget(
    us: Long, step: BackStep, forward: Boolean, playing: Boolean,
    minimumUs: Long = 0, maximumUs: Long = Long.MAX_VALUE
): Long {
    val upper = maximumUs.coerceAtLeast(minimumUs)
    if (!playing && !forward) return previousLine(us, step, minimumUs).coerceAtMost(upper)
    val index = beatAt(us)
    val direction = if (forward) 1L else -1L
    val k = if (step == BackStep.BEAT) index + direction else firstOf(barOf(index) + direction * (if (step == BackStep.BAR) 1 else 4))
    return (anchorUs + scoreTimeUs(k)).coerceIn(minimumUs, upper)
}

/** 独立模式的时间都用文件微秒。原谱速度、拍数和两点校正只在切开时换算一次。 */
internal fun videoFileGrid(source: Grid?, point: ScorePoint?, room: Grid,
                           strict: TrackTiming = point?.timing(room) ?: TrackTiming()): Grid {
    val meter = source?.beatsPerBar ?: point?.savedBeatsPerBar ?: room.beatsPerBar
    val native = (source ?: room).withBeats(meter).copy(anchorUs = 0, countInBars = 0, countInBeats = null,
        previewBeat = 1, previewRate = 1.0, active = false, countOnly = false)
    if (room.variableTempo) {
        // 单拍房间可以看四拍谱。按累计拍数投影变速点，避免按另一套小节编号重算变速时间。
        val changes = if (meter == room.beatsPerBar) room.changes else
            room.arrangement!!.speedChanges.map { p ->
                SongBookmark("tempo-${p.beat}", 0L, bar = (p.beat / meter + 1).toInt(),
                    beat = (p.beat % meter + 1).toInt(), tempoChange = p.centi, rampBeats = p.span)
            }
        return native.copy(bpm = room.bpm, autoBpmCenti = room.autoBpmCenti, changes = changes,
            previewRate = strict.rate, anchorUs = strict.at(0.0).roundToLong())
    }
    val base = if (room.arrangement != null && room.beatsPerBar == meter)
        native.copy(changes = room.changes) else native
    if (point == null) return base
    val resolved = point.inGrid(base)
    val scaled = base.copy(previewRate = resolved.timing(base).rate)
    return scaled.copy(anchorUs = resolved.fileUs - resolved.scoreUs(scaled))
}

/** 房间只读书签。音乐位置按视频原谱解析，时间书签按本机在房间里的对齐关系投影。 */
internal fun SongBookmark.videoUs(room: Grid, video: Grid, mapping: TrackTiming): Long {
    if (room.variableTempo) return mapping.at(exactUs(room).toDouble()).roundToLong()
    val k = resolve(video, room).gridIndex(video)
    return if (k != null) video.anchorUs + video.scoreTimeUs(k) + shiftUs
    else mapping.at(exactUs(room).toDouble()).roundToLong()
}

/** 视频第 1 拍可能早于文件开头，不能把越界的按拍书签当作文件第 0 秒。 */
internal fun SongBookmark.fileUs(grid: Grid) =
    gridIndex(grid)?.let { grid.anchorUs + grid.scoreTimeUs(it) + shiftUs } ?: exactUs(grid)

internal fun SongBookmark.inVideoGrid(fromMeter: Int, grid: Grid): SongBookmark {
    if (!followsGrid) return this
    val mapped = resolve(grid, grid.withBeats(fromMeter))
    return mapped.copy(positionMs = mapped.fileUs(grid).coerceAtLeast(0L) / 1000L)
}


/** 房间步进与本机视频移拍分开。播放时不能让抵达曲尾的前进操作变成全队暂停。 */
internal sealed interface RoomStep {
    data object Inactive : RoomStep
    data object End : RoomStep
    data class Move(val targetUs: Long) : RoomStep
}

internal fun RoomPlan.roomStep(
    positionUs: Long, step: BackStep, forward: Boolean, endUs: Long, practice: PracticeLoop?
): RoomStep {
    if (endUs <= 0) return RoomStep.Inactive
    val target = grid.stepTarget(positionUs.coerceAtMost(endUs), step, forward, isPlaying,
        practice?.startUs ?: 0L, practice?.let { it.endUs - 1 } ?: endUs)
    if (isPlaying && forward && practice == null && target >= endUs) return RoomStep.End
    if (if (forward) target <= positionUs else target >= positionUs) return RoomStep.Inactive
    return RoomStep.Move(target)
}
