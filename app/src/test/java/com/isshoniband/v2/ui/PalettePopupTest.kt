package com.isshoniband.v2.ui

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertTrue
import org.junit.Test

class PalettePopupTest {
    @Test
    fun 面板避开左右边缘并根据上下空间翻转() {
        val provider = PalettePopupPosition(8, 4)
        for (window in listOf(IntSize(320, 670), IntSize(720, 320))) {
            for (popup in listOf(IntSize(110, 60), IntSize(160, 60), IntSize(160, 110))) {
                for (x in listOf(0, window.width / 2 - 24, window.width - 48)) {
                    for (y in listOf(4, window.height - 52)) {
                        val anchor = IntRect(x, y, x + 48, y + 48)
                        val pos = provider.calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
                        assertTrue(pos.x >= 8 && pos.x + popup.width <= window.width - 8)
                        assertTrue(pos.y >= 8 && pos.y + popup.height <= window.height - 8)
                        assertTrue(if (y == 4) pos.y >= anchor.bottom + 4 else pos.y + popup.height <= anchor.top - 4)
                    }
                }
            }
        }
    }
}
