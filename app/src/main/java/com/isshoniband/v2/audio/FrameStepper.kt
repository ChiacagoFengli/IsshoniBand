package com.isshoniband.v2.audio

import kotlin.math.roundToLong

/** 音频线程独占。每块只消耗整帧，下一块从剩余的小数相位连续插值。 */
internal class FrameStepper {
    private var remainder = 0L
    val fraction: Double get() = remainder / SCALE.toDouble()

    fun reset() { remainder = 0L }

    fun advance(frames: Int, rate: Double): Int {
        val phase = remainder + frames * (rate * SCALE).roundToLong()
        remainder = phase % SCALE
        return (phase / SCALE).toInt()
    }

    private companion object { const val SCALE = 1_000_000_000_000L }
}
