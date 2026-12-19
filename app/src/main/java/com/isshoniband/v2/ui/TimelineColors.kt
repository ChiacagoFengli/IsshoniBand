package com.isshoniband.v2.ui

import androidx.compose.ui.graphics.Color

internal class TimelineColors(private val primary: Color, private val secondary: Color) {
    fun fill(intro: Boolean, played: Boolean): Color {
        val color = if (intro) secondary else primary
        return if (played) color else color.copy(alpha = .38f)
    }

    // 单色仅改变线粗，横向长度始终由房间时间决定。
    fun thickness(intro: Boolean): Int = if (intro && primary == secondary) 6 else 3
}
