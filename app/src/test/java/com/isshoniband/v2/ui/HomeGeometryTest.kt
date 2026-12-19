package com.isshoniband.v2.ui

import org.junit.Assert.*
import org.junit.Test

class HomeGeometryTest {
    @Test fun accommodateWidthAndLargeText() {
        for (scale in listOf(1f, 1.2f, 1.5f)) for (width in listOf(292f, 360f, 580f, 690f, 692f, 760f, 840f, 1280f)) {
            val layout = homeGeometry(width, 600f, scale)
            val occupied = if (layout.dual) layout.column * 2 + layout.gap else layout.column
            assertTrue(occupied <= width - 32)
            if (layout.dual) assertTrue(layout.column >= 312f * scale)
            assertEquals(width >= 68 + 624 * scale, layout.dual)
        }
        assertTrue(homeGeometry(800f, 420f, 1f).dual)
        assertFalse(homeGeometry(800f, 420f, 1.4f).dual)
        val preview = PreviewSizing(682f, 365f, 1f)
        assertTrue(preview.split)
        assertTrue((682f - 21) * (1 - preview.leftFraction) >= 249.99f)
    }
}
