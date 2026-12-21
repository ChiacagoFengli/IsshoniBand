package com.isshoniband.v2.analysis

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.pow

/** 标准调弦。按 6 弦到 1 弦排列，不用音名猜测八度。 */
internal enum class GuitarString(val number: Int, val note: String, midi: Int) {
    LOW_E(6, "E2", 40), A(5, "A2", 45), D(4, "D3", 50),
    G(3, "G3", 55), B(2, "B3", 59), HIGH_E(1, "E4", 64);

    val hz = 440.0 * 2.0.pow((midi - 69) / 12.0)
    fun cents(hzMeasured: Double) = 1200.0 * log2(hzMeasured / hz)

    companion object {
        fun nearest(hz: Double) = entries.minBy { abs(it.cents(hz)) }
    }
}

internal data class GuitarReading(val string: GuitarString, val hz: Double) {
    val cents = string.cents(hz)
    val tuned = abs(cents) <= 3.0
}

/**
 * 单音 YIN。只在后台采集线程使用。先把 48/44.1 kHz 的输入降到约 12 kHz。
 * 每个滞后量用等长窗口比较，避免尾部样本更少时错误选择低八度。
 */
internal class GuitarPitch(private val sampleRate: Int) {
    private val lastLag = ceil(sampleRate / 60.0).toInt()
    private val firstLag = sampleRate / 1600
    private val curve = DoubleArray(lastLag + 2)
    val frameSize = sampleRate / 10

    init { require(sampleRate in 8_000..16_000) }

    fun estimate(frame: FloatArray): Double? {
        require(frame.size == frameSize)
        var sum = 0.0
        var power = 0.0
        for (v in frame) {
            sum += v
            power += v * v
        }
        val variance = (power - sum * sum / frameSize) / frameSize
        if (!variance.isFinite() || variance < 0.00000045) return null

        val window = frameSize - lastLag - 1
        var running = 0.0
        curve[0] = 1.0
        for (lag in 1..lastLag + 1) {
            var diff = 0.0
            for (i in 0 until window) {
                val d = frame[i] - frame[i + lag]
                diff += d * d
            }
            running += diff
            curve[lag] = if (running > 0.0) diff * lag / running else 1.0
        }

        // 先比较插值后的谷底，再选接近最佳质量的最短周期。也观察调弦范围以外的
        // 高频，避免强三次泛音的第二个谷底被当成基频。
        fun minimum(lag: Int): Double {
            val a = curve[lag - 1]
            val b = curve[lag]
            val c = curve[lag + 1]
            if (b > a || b >= c) return Double.POSITIVE_INFINITY
            return maxOf(0.0, b - (a - c) * (a - c) / (8 * (a + c - 2 * b)))
        }
        var best = Double.POSITIVE_INFINITY
        for (lag in firstLag..lastLag) best = minOf(best, minimum(lag))
        if (best > .16) return null
        val threshold = minOf(.16, best * 1.3 + .009)
        val period = (firstLag..lastLag).firstOrNull { minimum(it) <= threshold } ?: return null
        val left = curve[period - 1]
        val right = curve[period + 1]
        val bend = left + right - 2 * curve[period]
        val offset = if (bend > 0) ((left - right) / (2 * bend)).coerceIn(-.5, .5) else 0.0
        val hz = sampleRate / (period + offset)
        return hz.takeIf { it in 60.0..420.0 }
    }
}

/** 连续两帧确认后才亮指针。换弦、噪声和松弦后不保留过时的绿色准音提示。 */
internal class PitchStability {
    private var previous: Double? = null
    private var stable: Double? = null

    fun update(hz: Double?): Double? {
        val last = previous
        previous = hz
        if (last == null || hz == null || abs(1200.0 * log2(hz / last)) > 45.0) {
            stable = null
            return null
        }
        val smoothed = stable?.let { it + .45 * (hz - it) } ?: ((last + hz) * .5)
        stable = smoothed
        return smoothed
    }
}
