package com.isshoniband.v2.ui

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class LatencyEstimate(val offsetMs: Int, val jitterMs: Int)

/**
 * 单一速度只能测到相位。750 和 1000 ms 每 3000 ms 才会重合一次，
 * 在 0..2500 ms 内可唯一核对整拍数，不依赖用户从哪一拍开始。
 */
internal class LatencyEstimator {
    companion object {
        const val WARMUP = 3
        const val REQUIRED = 6
        private const val WINDOW = 14
    }

    private val taps = mutableListOf<Int>()
    private var first: Cluster? = null
    val bpm get() = if (first == null) 80 else 60
    val round get() = if (first == null) 1 else 2
    var progress = 0
        private set
    var complete = false
        private set
    var estimate: LatencyEstimate? = null
        private set

    private data class Cluster(val phase: Int, val jitter: Int, val size: Int)

    /** 相对于本轮计划首拍的按下时间。每个实际拍位只取最靠近一致相位的一次。 */
    fun tap(elapsedMs: Int) {
        if (complete || elapsedMs < -100 || elapsedMs > 30_000) return
        if (taps.isNotEmpty() && elapsedMs - taps.last() < 120) return
        taps.add(elapsedMs)
        if (taps.size > WINDOW) taps.removeAt(0)
        val period = 60_000 / bpm
        val best = taps.map { center ->
            val phases = taps.groupBy { ((it - center).toDouble() / period).roundToInt() }
                .mapNotNull { (beat, group) ->
                    group.map { it - beat * period }.minByOrNull { abs(it - center) }
                        ?.takeIf { abs(it - center) <= 80 }
                }
            val samples = if (phases.size > WARMUP) phases.drop(WARMUP) else phases
            val phase = samples.median()
            Cluster(phase, samples.map { abs(it - phase) }.median(), phases.size)
        }.maxWithOrNull(compareBy<Cluster> { it.size }.thenBy { -it.jitter }) ?: return

        // 拍位的一致性不足或抖动太大时继续滑窗采样，避免将乱点和半拍当成结果。
        progress = if (best.size * 3 >= taps.size * 2 && best.jitter <= 40) {
            (best.size - WARMUP).coerceIn(0, REQUIRED)
        } else 0
        if (progress < REQUIRED) return
        val previous = first
        if (previous == null) {
            first = best
            taps.clear()
            progress = 0
            return
        }
        complete = true
        fun candidates(phase: Int, period: Int): List<Int> {
            val start = Math.floorMod(phase + 100, period) - 100
            return (start..2600 step period).toList()
        }
        estimate = candidates(previous.phase, 750).flatMap { a ->
            candidates(best.phase, 1000).mapNotNull { b ->
                if (abs(a - b) > 90) null else LatencyEstimate(
                    ((a + b) / 2.0).roundToInt().coerceIn(0, 2500),
                    maxOf(previous.jitter, best.jitter, abs(a - b) / 2)
                )
            }
        }.singleOrNull()
    }

    private fun List<Int>.median(): Int {
        val values = sorted()
        return (values[(size - 1) / 2] + values[size / 2]) / 2
    }
}
