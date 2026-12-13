package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import kotlin.math.floor

/** 本机文件的一个拍点。房间永远以第 1 小节第 1 拍为零，文件坐标不在设备间传递。 */
@Serializable
data class ScorePoint(val fileUs: Long = 0, val bar: Int = 1, val beat: Int = 1) {
    fun beatIn(grid: Grid): Int = beat.coerceIn(1, grid.beatsPerBar.coerceAtLeast(1))

    fun scoreUs(grid: Grid): Long {
        val k = (bar.coerceAtLeast(1) - 1L) * grid.beatsPerBar.coerceAtLeast(1) + beatIn(grid) - 1
        return grid.scoreTimeUs(k)
    }

    // 正值跳过片头，负值先等待。一次计算直接从原始小节与拍数换算，避免反复舍入。
    fun offsetUs(grid: Grid): Long = fileUs - scoreUs(grid)
    fun endUs(durationUs: Long, grid: Grid): Long = (durationUs - offsetUs(grid)).coerceAtLeast(0)
}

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
