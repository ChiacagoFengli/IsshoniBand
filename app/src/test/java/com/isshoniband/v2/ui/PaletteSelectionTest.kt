package com.isshoniband.v2.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteSelectionTest {
    private val extra = SwatchRows.flatMap { it.shades }
    private val visible = ClassicPalettes + extra

    @Test
    fun 五列色卡与双人末行() {
        assertEquals(5, PaletteColumns)
        assertEquals(listOf("ocean", "mint", "amber", "sakura", "violet"), ClassicPalettes.map { it.id })
        assertEquals(List(11) { 5 } + 2, SwatchRows.map { it.shades.size })
        assertEquals(57, extra.size)
        assertEquals(51, extra.map { it.swatch }.distinct().size)
        assertEquals(62, visible.map { it.id }.distinct().size)
        val last = SwatchRows.last().shades
        assertEquals(listOf("g11_1", "g11_2"), last.map { it.id })
        assertEquals(listOf(Color(0xFFBB9955), Color(0xFF884B34)), last.map { it.swatch })
        for (palette in last) assertEquals(Color(0xFFBBFF77), palette.companion)
    }

    @Test
    fun 除蓝粉双色外每一颗的右下半圆都是该组原色() {
        SwatchRows.forEach { row ->
            row.shades.filterNot { it.id == "g05_5" }.forEach {
                assertEquals(it.id, row.legacy.swatch, it.companion)
            }
        }
        assertEquals("g05_5", SwatchRows[4].shades.last().id)
    }

    @Test
    fun 首次选择只选中_再次点击才轮换_深浅主题和色卡同步() {
        visible.forEach { base ->
            val from = if (base.id == "mint") "ocean" else "mint"
            val chosen = PaletteSelection.restore(from).tap(base.id)
            assertEquals(base.id, chosen.id)
            assertEquals(base.swatch, chosen.current.swatch)
            assertEquals(base.companion, chosen.current.companion)
            val reverse = chosen.tap(base.id)
            assertEquals(base.companion, reverse.current.swatch)
            assertEquals(base.swatch, reverse.current.companion)
            val third = reverse.tap(base.id)
            if (base in ClassicPalettes) {
                assertEquals(chosen, third)
            } else {
                assertEquals(base.swatch, third.current.swatch)
                assertEquals(base.swatch, third.current.companion)
                if (base.id != "g05_5") assertEquals(chosen, third.tap(base.id))
            }
        }
    }

    @Test
    fun 蓝粉前四档顺序不变_追加玫粉配黄和深蓝配黄() {
        val key = "g05_5"
        val blue = Color(0xFF006699)
        val pink = Color(0xFFDD33CC)
        val yellow = Color(0xFFFFDD00)
        val group = SwatchRows[4].legacy
        assertEquals(yellow, group.swatch)
        val start = PaletteSelection.restore(key)
        var state = start
        val options = listOf(blue to pink, pink to blue, blue to blue, pink to pink, pink to yellow, blue to yellow)
        for ((index, pair) in options.withIndex()) {
            val (a, b) = pair
            assertEquals(state, PaletteSelection.restore(key, setOf("$key:$index")))
            assertEquals(state, PaletteSelection.restore(key, state.savedPositions()))
            if (b == yellow) {
                assertEquals(start, state.tap("mint").tap(key))
            }
            assertEquals(a, state.current.swatch)
            assertEquals(b, state.current.companion)
            state = state.tap(key)
        }
        assertEquals(start, state)
    }

    @Test
    fun 新旧存档都只还原选中项的档位() {
        val old = setOf("mint:1", "g11_2:2", "g05_5:3")
        val restored = PaletteSelection.restore("g05_5", old)
        assertEquals(setOf("g05_5:3"), restored.savedPositions())
        assertEquals(Color(0xFFDD33CC), restored.current.swatch)
        assertEquals(Color(0xFFDD33CC), restored.current.companion)
        assertEquals(restored, PaletteSelection.restore(restored.id, restored.savedPositions()))
        assertEquals(PaletteSelection.restore("g11_2").current, restored.show(paletteById("g11_2")))
        assertEquals(PaletteSelection.restore("mint"), restored.tap("mint"))
        assertTrue(PaletteSelection.restore("g01_1", old).savedPositions().isEmpty())
        assertTrue(PaletteSelection.restore("missing", setOf("ocean:1")).savedPositions().isEmpty())
    }

    @Test
    fun 同排和跨组换色立即还原旧色卡且切回从默认开始() {
        for (base in visible) {
            val initial = PaletteSelection.restore(base.id)
            var selected = initial
            do {
                val restored = PaletteSelection.restore(selected.id, selected.savedPositions())
                assertEquals(selected, restored)
                for (next in visible.filterNot { it.id == base.id }) {
                    val changed = selected.tap(next.id)
                    assertEquals(initial.current, changed.show(base))
                    assertEquals(PaletteSelection.restore(next.id), changed)
                    assertEquals(initial, changed.tap(base.id))
                }
                selected = selected.tap(base.id)
            } while (selected != initial)
        }
    }

    @Test
    fun 兼容旧选择并忽略无效记录() {
        for (old in listOf("slate", "wine", "lime") + SwatchRows.map { it.legacy.id }) {
            assertEquals(old, PaletteSelection.restore(old).current.id)
        }
        val invalid = setOf("ocean:3", "g01_1:-1", "g05_5:6", "missing:1", "bad")
        val clean = PaletteSelection.restore("missing", invalid)
        assertEquals("ocean", clean.id)
        assertTrue(clean.savedPositions().isEmpty())
        assertEquals(clean, clean.tap("invalid"))
    }

    @Test
    fun 长按直接选取与短按轮换一致_查看和取消不影响选择() {
        val initial = PaletteSelection.restore("g05_5", setOf("g05_5:3"))
        var total = 0
        for (base in visible) {
            val options = initial.options(base.id)
            assertEquals(when {
                base in ClassicPalettes -> 2
                base.allowSecondSolo -> 6
                else -> 3
            }, options.size)
            var cycled = PaletteSelection.restore(base.id)
            for ((index, palette) in options.withIndex()) {
                val direct = initial.choose(base.id, index)
                assertEquals(palette, direct.current)
                assertEquals(cycled, direct)
                assertEquals(direct, PaletteSelection.restore(direct.id, direct.savedPositions()))
                cycled = cycled.tap(base.id)
                total++
            }
            assertEquals(initial, initial.choose(base.id, -1))
            assertEquals(initial, initial.choose(base.id, options.size))
        }
        assertEquals(184, total)
        assertEquals(setOf("g05_5:3"), initial.savedPositions())
        assertEquals(initial, initial.choose("missing", 0))
    }
}
