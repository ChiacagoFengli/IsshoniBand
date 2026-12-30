package com.isshoniband.v2.ui

import kotlin.math.*

/** 宽高均采用扣除系统栏和页面边距后的可用 dp。高度不够时只压缩图形，正文可滚动。 */
internal class PreviewSizing(width: Float, height: Float, textScale: Float) {
    private val scale = textScale.coerceAtLeast(1f)
    val split = width >= 632f * scale
    val inlineControls = height < 440f && width >= 508f * scale
    val leftFraction = if (split) minOf(.62f, 1f - (250f * scale / (width - 21f))) else 1f
    val compactControls = width < 322f * scale
    val compactTitle = width < 236f * scale

    // 紧凑窗口让波形跟着内容滚动，播放与标记始终可用。
    val pinWave = height >= (if (inlineControls) 332 else 448) * scale
    // 以含两位小数的速度和「取消识别 100%」留足一行，避免识别过程中来回换行。
    fun stackTempo(contentWidth: Float) = contentWidth < 252f * scale
    val waveHeight = ((height - 360f * scale) * .23f).coerceIn(52f, 102f)
}

internal fun progressOnFile(at: Long, end: Long) =
    if (end <= 0) 0f else (at.toDouble() / end).coerceIn(0.0, 1.0).toFloat()

// 缓存只含已解码的峰值。按文件总长度取样，绘制进度不会改变已出现波峰的位置。
internal fun projectWave(peaks: FloatArray, durationUs: Long, columns: Int): FloatArray {
    if (durationUs <= 0 || columns <= 0) return FloatArray(0)
    val bins = durationUs.toDouble() / PEAK_US / columns
    return FloatArray(columns) { i ->
        val from = floor(i * bins).toInt()
        val to = min(ceil((i + 1) * bins).toInt(), peaks.size)
        var peak = 0f
        for (j in from until to) peak = max(peak, peaks[j])
        sqrt(peak.coerceIn(0f, 1f))
    }
}
