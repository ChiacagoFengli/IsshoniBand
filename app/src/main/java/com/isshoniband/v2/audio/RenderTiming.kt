package com.isshoniband.v2.audio

import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.RoomPlan
import kotlin.math.ceil

/** 单条 AudioTrack 生命周期内的排队峰值。还没拿到硬件时间戳时给系统混音和设备留余量。 */
internal fun initialQueueMs(bufferFrames: Int, sampleRate: Int): Int =
    maxOf(350, ceil(bufferFrames * 1000.0 / sampleRate).toInt() + 150)

internal fun queuePeakMs(previous: Int, pendingUs: Double): Int =
    maxOf(previous, ceil(pendingUs.coerceIn(0.0, 5_000_000.0) / 25_000.0).toInt() * 25 + 25)

/**
 * 由实际提交的 PCM 帧数推进。同一计划内，切到硬件时间戳和后续校时都分块收敛，
 * 防止一块跨过整颗拍点。音乐和节拍共用这个时钟。真正停写后重新对时，不补历史。
 */
internal class RenderClock {
    private var epoch = Long.MIN_VALUE
    private var nextUs = 0.0
    private var previousNs = 0L

    fun reset() { epoch = Long.MIN_VALUE }

    fun blockStart(plan: RoomPlan, estimateUs: Double, durationUs: Double, nowNs: Long): Double {
        var start = estimateUs
        if (epoch == plan.epoch && nowNs - previousNs < 500_000_000L) {
            val limit = minOf(durationUs * 0.4, 2_000.0)
            start = nextUs + (estimateUs - nextUs).coerceIn(-limit, limit)
            // 上块尾部若已进入下一轮，回调时钟也不能回到 B 前再触发一次换轮。
            if (plan.loop != null && start < nextUs && plan.turnAt(start) < plan.turnAt(nextUs)) {
                start = nextUs
            }
        }
        epoch = plan.epoch
        previousNs = nowNs
        nextUs = start + durationUs
        return start
    }
}

/** 每个计划、每一轮各自去重。即便静音或该拍没有音色，也推进指针。 */
internal class ClickCursor {
    var lastClickK = Long.MIN_VALUE
    private var previousGrid: Grid? = null
    private var lastSoundUs = Double.NEGATIVE_INFINITY
    private var guardUntilUs = Double.NEGATIVE_INFINITY

    inline fun render(plan: RoomPlan, turn: Long, restart: Boolean, t0: Double, t1: Double,
                      countOnly: Boolean, emit: (Long, Double) -> Unit) {
        val grid = plan.grid
        val recent = grid.beatIndexAtOrAfter(t0 - 20_000.0)
        val previous = previousGrid
        previousGrid = grid
        if (restart || previous == null) {
            lastClickK = recent - 1
            lastSoundUs = Double.NEGATIVE_INFINITY
            guardUntilUs = Double.NEGATIVE_INFINITY
        } else if (grid.previewStrike != null && previous !== grid && previous != grid) {
            // 换拍网格后旧拍号不再有效。只能写尚未入队的 PCM，不追补蓝牙队列里过期的拍声。
            lastClickK = recent - 1
            guardUntilUs = lastSoundUs + grid.beatUs * .48
            if (grid.previewStrike == true && grid.active && grid.anchorUs <= t0 &&
                t0 - grid.anchorUs < grid.beatUs * .5 && t0 >= guardUntilUs &&
                plan.clickAllowed(grid.anchorUs.toDouble(), turn, countOnly)) {
                emit(0L, t0)
                lastSoundUs = t0
                lastClickK = 0L
            }
        }
        if (!grid.active) return
        var k = maxOf(recent, lastClickK + 1)
        while (true) {
            val beat = grid.beatTimeUs(k)
            if (beat >= t1) return
            lastClickK = k
            if (beat >= guardUntilUs && plan.clickAllowed(beat, turn, countOnly)) {
                emit(k, beat)
                lastSoundUs = maxOf(beat, t0)
            }
            k++
        }
    }
}
