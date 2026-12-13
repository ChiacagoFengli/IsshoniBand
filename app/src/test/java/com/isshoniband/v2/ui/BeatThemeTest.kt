package com.isshoniband.v2.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatThemeTest {
    @Test
    fun 所有色卡在两种主题中保持原色且前景字清晰() {
        val all = ClassicPalettes + SwatchRows.flatMap { it.shades }
        for (base in all) {
            val selection = PaletteSelection.restore(base.id)
            for (p in selection.options(base.id)) {
                val light = schemeOf(p, dark = false)
                val dark = schemeOf(p, dark = true)
                assertNotEquals(light.surface, dark.surface)
                assertNotEquals(light.outlineVariant, dark.outlineVariant)
                for (colors in listOf(light, dark)) {
                    assertEquals(p.swatch, colors.primary)
                    assertEquals(p.companion, colors.secondary)
                    assertEquals(p.swatch, colors.primaryContainer)
                    assertEquals(p.companion, colors.secondaryContainer)
                    for ((fill, fg) in listOf(colors.primary to colors.onPrimary, colors.secondary to colors.onSecondary)) {
                        assertTrue(fg == Color.White || fg == Color.Black)
                        assertTrue(contrast(fg, fill) >= 4.5f)
                        val label = colors.legible(fill)
                        assertTrue(label == fill || label == colors.onSurface)
                        assertTrue(contrast(label, colors.surface) >= 4.5f)
                        if (contrast(fill, colors.surface) < 3f) assertTrue(colors.needsEdge(fill))
                    }
                    assertTrue(contrast(colors.onSurfaceVariant, colors.surfaceVariant) >= 4.5f)
                }
            }
        }
    }

    @Test
    fun 奶油黄在浅色和深色中都不会压成棕色() {
        val yellow = Color(0xFFFFDD88)
        val blue = Color(0xFF3388BB)
        val id = "g08_4"
        val selected = PaletteSelection.restore(id)
        for (dark in listOf(false, true)) {
            val original = schemeOf(selected.current, dark)
            assertEquals(yellow, original.primary)
            assertEquals(blue, original.secondary)
            assertEquals(Color.Black, original.onPrimary)
            val swapped = schemeOf(selected.choose(id, 1).current, dark)
            assertEquals(blue, swapped.primary)
            assertEquals(yellow, swapped.secondary)
            val solo = schemeOf(selected.choose(id, 2).current, dark)
            assertEquals(yellow, solo.primary)
            assertEquals(yellow, solo.secondary)
        }
    }
}
