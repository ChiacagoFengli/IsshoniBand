package com.isshoniband.v2.audio

// 解码器允许 192 kHz。忽略无法换算为帧数的畸形元数据。
internal const val MAX_MEDIA_US = Long.MAX_VALUE / 192_000L
internal fun Long.validDuration(): Long = takeIf { it in 1..MAX_MEDIA_US } ?: 0L

/** 以首个音频采样的时间戳为零，与 ScoreDecoder 使用同一原点。 */
internal fun mediaEndUs(audioUs: Long, audioStart: Long, videoUs: Long, videoStart: Long?, fallback: Long): Long {
    val videoEnd = if (videoUs.validDuration() == 0L) 0L else {
        val delta = if (videoStart != null && videoStart in -MAX_MEDIA_US..MAX_MEDIA_US &&
            audioStart in -MAX_MEDIA_US..MAX_MEDIA_US) videoStart - audioStart else 0L
        (videoUs + delta).validDuration()
    }
    return maxOf(audioUs.validDuration(), videoEnd, fallback.validDuration())
}
