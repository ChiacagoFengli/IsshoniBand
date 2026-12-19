package com.isshoniband.v2.ui

/** 左右两栏从同一块可用空间计算，窗口变窄或字体加大时退回单栏。 */
internal data class HomeGeometry(val dual: Boolean, val column: Float, val gap: Float, val top: Float)

internal fun homeGeometry(width: Float, height: Float, font: Float): HomeGeometry {
    val scale = font.coerceAtLeast(1f)
    val gap = 28f
    val side = if (width < 360f) 16f else 20f
    val available = (width - 2 * side).coerceAtLeast(1f)
    val dual = available >= 2 * 312f * scale + gap
    val column = minOf(480f, if (dual) (available - gap) / 2 else available)
    val top = if (height < 500f) 12f else 20f + (height - 656f * scale).coerceAtLeast(0f) * .38f
    return HomeGeometry(dual, column, gap, top)
}
