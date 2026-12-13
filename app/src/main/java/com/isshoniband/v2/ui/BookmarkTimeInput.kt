package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.MaxBookmarkMs

/** 允许输入的中间状态（例如刚清空秒），合法时才换算为房间时间。 */
internal data class BookmarkTimeInput(
    val minutes: String,
    val seconds: String,
    val millis: String
) {
    fun toMillisOrNull(): Long? {
        val m = minutes.toLongOrNull()?.takeIf { it in 0L..(MaxBookmarkMs / 60_000) } ?: return null
        val s = seconds.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        val ms = millis.toIntOrNull()?.takeIf { it in 0..999 } ?: return null
        return (m * 60_000 + s * 1000 + ms).takeIf { it <= MaxBookmarkMs }
    }

    fun shifted(deltaMs: Int): BookmarkTimeInput {
        val value = toMillisOrNull() ?: return this
        return from((value + deltaMs).coerceIn(0L, MaxBookmarkMs))
    }

    companion object {
        fun from(ms: Long) = BookmarkTimeInput(
            (ms / 60_000).toString(),
            (ms / 1000 % 60).toString().padStart(2, '0'),
            (ms % 1000).toString().padStart(3, '0')
        )
    }
}
