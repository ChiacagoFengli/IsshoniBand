package com.isshoniband.v2.ui

internal enum class ScreenMode(val label: String) {
    FOREGROUND("前台常亮"), PLAYING("仅播放时常亮"), SYSTEM("跟随系统");

    fun keepsAwake(visible: Boolean, playing: Boolean) =
        visible && (this == FOREGROUND || this == PLAYING && playing)
}

internal fun <T> Set<T>.toggleGesture(value: T, enabled: Boolean): Set<T> =
    if (enabled) this + value else this - value
