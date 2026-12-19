package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.Grid
import kotlin.math.asinh
import kotlin.math.sinh
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

internal fun visibleHalf(widthDp: Float) = (widthDp / 40).toInt().coerceIn(5, 18) * 2

/** 横坐标按可见宽度归一化。中心每拍留出更多空间，往两端平滑压缩。
 *  波形分箱用反变换；游标、刻线与手指命中用同一条曲线。 */
internal class BeatLens(val half: Int) {
    val count = half * 2 + 1
    private val radius = count * .5
    // 反投影用三次曲线。中心仍留出约 30 dp/拍，两翼多容纳一倍拍数，末端保有约 4 dp/拍。
    private val a = .29
    private val b = 1 - a
    private val s = sqrt(a / (3 * b))
    private val ticks = DoubleArray(count) { fraction((it - half).toDouble()) }

    fun fraction(beat: Double): Double {
        val t = beat / radius
        // t = a*x + b*x³ 的唯一实根，避免每帧查找或迭代。
        return .5 + s * sinh(asinh(1.5 * t / (a * s)) / 3)
    }

    fun beatAt(fraction: Double): Double {
        val x = 2 * fraction.coerceIn(0.0, 1.0) - 1
        return radius * x * (a + b * x * x)
    }

    fun tick(index: Int) = ticks[half + index]

    // 取画面上距离指尖最近的一根线，避免左右两侧压缩后发生偏选。
    fun nearest(fraction: Double): Int {
        val left = floor(beatAt(fraction)).toInt()
        if (left < -half) return -half
        if (left >= half) return half
        return if (fraction < (tick(left) + tick(left + 1)) * .5) left else left + 1
    }
}

/** 宽高均采用扣除系统栏和页面边距后的可用 dp。高度不够时只压缩图形，正文可滚动。 */
internal class PreviewSizing(width: Float, height: Float, textScale: Float) {
    private val scale = textScale.coerceAtLeast(1f)
    val split = width >= 632f * scale
    val inlineControls = height < 440f && width >= 508f * scale
    val leftFraction = if (split) minOf(.62f, 1f - (250f * scale / (width - 21f))) else 1f
    val compactControls = width < 322f * scale
    val compactTitle = width < 236f * scale

    fun dockHeight(bodyHeight: Float): Float {
        val controls = if (split) 164f else 456f
        val textExtra = (scale - 1) * if (split) 56f else 138f
        return (bodyHeight - controls - textExtra).coerceIn(100f, if (split) 184f else 160f)
    }
}

/** 每列按它覆盖的真实时间取峰值，边缘挤密的瞬态也不会丢失。 */
internal fun projectWave(
    peaks: FloatArray, grid: Grid, offsetMs: Int, window: Long, lens: BeatLens, columns: Int
): FloatArray {
    val centerUs = grid.beatTimeUs(window) + offsetMs * 1000L
    fun bin(edge: Int) = (centerUs + lens.beatAt(edge.toDouble() / columns) * grid.beatUs) / PEAK_US
    return FloatArray(columns) { i ->
        val from = floor(bin(i)).toInt().coerceAtLeast(0)
        val to = ceil(bin(i + 1)).toInt().coerceAtMost(peaks.size)
        var peak = 0f
        for (j in from until to) peak = maxOf(peak, peaks[j])
        sqrt(peak)
    }
}
