package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.ScorePoint
import kotlin.math.floor

// 与乐谱时间取整规则一致。比如 181.90 BPM 的第 33 小节整点不能掉进第 32 小节。
internal fun Grid.previewIndex(cursorUs: Long): Long {
    val k = beatIndexAtOrBefore(cursorUs.toDouble())
    return if (floor(beatTimeUs(k + 1)) <= cursorUs) k + 1 else k
}

internal fun Grid.previewBarAt(anchorBar: Int, cursorUs: Long): Int {
    if (arrangement != null) {
        val preview = previewAt(anchorBar)
        return barOf(preview.previewIndex(cursorUs) + preview.previewOrigin).coerceIn(1L,999999L).toInt()
    }
    val beat = previewIndex(cursorUs)
    val bars = Math.floorDiv(beat + previewBeat - 1, beatsPerBar.coerceAtLeast(1).toLong())
    return (anchorBar + bars).coerceIn(1L, 999999L).toInt()
}

internal data class PreviewMark(val grid: Grid, val bar: Int, val beat: Int) {
    fun tap(heardUs: Long): ScorePoint {
        val b = grid.previewBarAt(bar, heardUs)
        return ScorePoint(heardUs, b, beat.coerceIn(1, grid.countAt(grid.firstOf(b.toLong()))))
    }
}

// 只保存微调起点，避免累计舍入误差。撤销始终能回到原始微秒。
internal fun fineShiftUs(at: Long, deltaMs: Int, duration: Long, second: Boolean): Long =
    (at + deltaMs * 1000L).coerceIn(if (second) 0L else -30_000_000L, duration - 1)

// 仅在同速只有一种稳定重音周期时提供手动试听选项。不推断拍号分母。
internal fun suggestedMeter(hints: Map<Int, com.isshoniband.v2.analysis.BarHint>, tempo: Int): Int? =
    hints.entries.singleOrNull { (count, hint) -> count in 2..12 && hint.bpmCenti == tempo }?.key
