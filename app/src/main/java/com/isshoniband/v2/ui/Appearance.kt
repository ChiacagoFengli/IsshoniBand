package com.isshoniband.v2.ui

import android.content.Context
import com.isshoniband.v2.prefs.LocalPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 外观模式：0=跟随系统 1=浅色 2=深色 */
object Appearance {

    const val FOLLOW_SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2

    private val _mode = MutableStateFlow(FOLLOW_SYSTEM)
    val mode: StateFlow<Int> = _mode.asStateFlow()

    private val _palette = MutableStateFlow(PaletteSelection.restore())
    internal val palette: StateFlow<PaletteSelection> = _palette.asStateFlow()

    fun init(context: Context) {
        val prefs = LocalPrefs(context.applicationContext)
        _mode.value = prefs.themeMode
        val saved = prefs.palettePositions
        val restored = PaletteSelection.restore(prefs.paletteId, saved)
        val current = restored.savedPositions()
        if (current != saved) prefs.savePalette(restored.id, current)
        _palette.value = restored
    }

    fun set(context: Context, value: Int) {
        val v = value.coerceIn(FOLLOW_SYSTEM, DARK)
        LocalPrefs(context.applicationContext).themeMode = v
        _mode.value = v
    }

    fun tapPalette(context: Context, id: String) {
        savePalette(context, _palette.value.tap(id))
    }

    internal fun choosePalette(context: Context, id: String, position: Int) {
        savePalette(context, _palette.value.choose(id, position))
    }

    private fun savePalette(context: Context, next: PaletteSelection) {
        LocalPrefs(context.applicationContext).savePalette(next.id, next.savedPositions())
        _palette.value = next
    }
}
