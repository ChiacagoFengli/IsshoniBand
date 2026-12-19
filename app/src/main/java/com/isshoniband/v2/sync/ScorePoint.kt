package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.roundToLong

@Serializable
data class SecondPoint(val fileUs: Long, val bar: Int, val beat: Int) {
    fun point() = ScorePoint(fileUs, bar, beat)
}

/** 文件时钟 / 乐谱时钟。只给本机媒体变换坐标，节拍、书签和成员状态均用乐谱时钟。 */
data class TrackTiming(val fileUs: Long = 0, val scoreUs: Long = 0, val rate: Double = 1.0) {
    fun at(score: Double) = fileUs + (score - scoreUs) * rate
    fun scoreAt(file: Long) = scoreUs + (file - fileUs).toDouble() / rate
    fun endUs(duration: Long) = if (duration > 0L) scoreAt(duration).roundToLong().coerceAtLeast(0L) else 0L

}

/** 本机文件的一个拍点。房间永远以第 1 小节第 1 拍为零，文件坐标不在设备间传递。 */
@Serializable
data class ScorePoint(
    val fileUs: Long = 0, val bar: Int = 1, val beat: Int = 1, val second: SecondPoint? = null,
    val savedBeatsPerBar: Int? = null
) {
    // 单拍界面只显示第几拍。第 9 拍进三拍曲应是第 3 小节第 3 拍，不是第 9 小节。
    // 普通曲目间仍沿用原谱的小节坐标；旧数据没有来源拍数时沿用原行为。
    fun inGrid(grid: Grid): ScorePoint {
        val from = savedBeatsPerBar ?: return this
        val to = grid.beatsPerBar.coerceAtLeast(1)
        if (from !in BeatsPerBarRange || from == to || (from != 1 && to != 1)) return this
        fun mapped(time: Long, b: Int, n: Int): SecondPoint {
            val k = (b - 1L).coerceAtLeast(0) * from + n.coerceIn(1, from) - 1
            return SecondPoint(time, (k / to + 1).toInt(), (k % to + 1).toInt())
        }
        val first = mapped(fileUs, bar, beat)
        return first.point().copy(second = second?.let { mapped(it.fileUs, it.bar, it.beat) })
    }

    fun beatIn(grid: Grid): Int = inGrid(grid).beat.coerceIn(1, grid.beatsPerBar.coerceAtLeast(1))

    fun scoreUs(grid: Grid): Long {
        val resolved = inGrid(grid)
        if (resolved !== this) return resolved.scoreUs(grid)
        val k = (bar.coerceAtLeast(1) - 1L) * grid.beatsPerBar.coerceAtLeast(1) + beatIn(grid) - 1
        return grid.scoreTimeUs(k)
    }

    // 正值跳过片头，负值先等待。一次计算直接从原始小节与拍数换算，避免反复舍入。
    fun offsetUs(grid: Grid): Long = fileUs - scoreUs(grid)
    fun correctionError(grid: Grid): String? {
        val resolved = inGrid(grid)
        if (resolved !== this) return resolved.correctionError(grid)
        val b = second ?: return null
        val meter = grid.beatsPerBar.coerceAtLeast(1)
        val beats = (b.bar.toLong() - bar) * meter + b.beat - beat
        if (beat !in 1..meter || b.beat !in 1..meter) return "每小节拍数变了，请核对两处定位。"
        if (b.fileUs <= fileUs || beats <= 0) return "第二点要在第一点之后，请核对时间和小节。"
        if (beats < grid.minCorrectionBeats) return "两点请至少隔开 ${grid.minCorrectionBeats} 拍，尽量选靠后的段落。"
        val factor = (b.fileUs - fileUs).toDouble() / (b.point().scoreUs(grid) - scoreUs(grid))
        return if (factor !in 0.95..1.05) "速度相差超过 5%，请核对小节和 BPM。" else null
    }

    fun timing(grid: Grid, followCenti: Int? = null): TrackTiming {
        val resolved = inGrid(grid)
        if (resolved !== this) return resolved.timing(grid, followCenti)
        val origin = scoreUs(grid)
        val factor = when {
            second != null && correctionError(grid) == null ->
                (second.fileUs - fileUs).toDouble() / (second.point().scoreUs(grid) - origin)
            else -> tempoRatio(grid, followCenti) ?: 1.0
        }
        return TrackTiming(fileUs, origin, factor)
    }

    fun endUs(durationUs: Long, grid: Grid): Long = timing(grid).endUs(durationUs)

    /** 从已有点向后推算一个方便试听的位置，由用户按实际波形微调后才保存。 */
    fun suggestLater(grid: Grid, durationUs: Long): ScorePoint? {
        val resolved = inGrid(grid)
        if (resolved !== this) return resolved.suggestLater(grid, durationUs)
        val meter = grid.beatsPerBar.coerceAtLeast(1)
        val last = floor((durationUs - 1 - fileUs) / grid.beatUs).toLong()
        if (last < grid.minCorrectionBeats) return null
        val steps = ((last * 3 / 4 / meter) * meter).coerceIn(grid.minCorrectionBeats.toLong(), last)
        val k = (bar - 1L) * meter + beatIn(grid) - 1 + steps
        val next = grid.scoreTimeUs(k) - scoreUs(grid) + fileUs
        if (next !in 0L until durationUs || k / meter >= 999999) return null
        return ScorePoint(next, (k / meter + 1).toInt(), (k % meter + 1).toInt())
    }
}

internal fun tempoRatio(grid: Grid, sourceCenti: Int?): Double? {
    if (sourceCenti == null || sourceCenti !in 3000..32500) return null
    return (grid.effectiveBpm * 100.0 / sourceCenti).takeIf { it in 0.95..1.05 }
}

// 短小节可以直接选下一小节。长小节仍接受旧版已校好的两点，不使它们失效。
internal val Grid.minCorrectionBeats: Int get() = if (singleBeat) 4 else beatsPerBar.coerceIn(2, 4)

internal fun Grid.tempoCenti() = autoBpmCenti ?: bpm * 100

internal fun Grid.scoreTimeUs(k: Long): Long = floor(k * beatUs).toLong()

/** 小节起点向下取整到微秒。按相同规则比较，避免 119.73 BPM 的书签恰好落入上一小节。 */
internal fun Grid.barStartUs(positionUs: Long): Long {
    val t = positionUs.coerceAtLeast(0L)
    val bar = floor(t / barUs).toLong()
    // bar*barUs 与 (bar*meter)*beatUs 的舍入次序可能差一微秒，最终按拍序号判定。
    val meter = beatsPerBar.coerceAtLeast(1)
    val next = scoreTimeUs((bar + 1) * meter)
    val here = scoreTimeUs(bar * meter)
    return when {
        next <= t -> next
        here <= t -> here
        else -> scoreTimeUs((bar - 1) * meter).coerceAtLeast(0L)
    }
}
