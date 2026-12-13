package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.Grid
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.floor

class PreviewGeometryTest {
    @Test fun twiceTheRangeKeepsTheMiddlePrecise() {
        for (w in listOf(240f, 320f, 360f, 412f, 640f, 720f)) {
            val old = (w / 40).toInt().coerceIn(5, 18)
            val lens = BeatLens(visibleHalf(w))
            assertEquals(2 * old, lens.half)
            assertTrue(w * (lens.tick(1) - lens.tick(0)) >= 23)
            assertTrue(w * (lens.tick(lens.half) - lens.tick(lens.half - 1)) > 3.5)
        }
    }

    @Test fun sidesAreDenserAndSymmetricAtEveryDockWidth() {
        for (n in 5..36) {
            val lens = BeatLens(n)
            assertEquals(.5, lens.tick(0), 0.0)
            var last = 1.0
            for (i in 1..n) {
                val spacing = lens.tick(i) - lens.tick(i - 1)
                assertTrue(spacing > 0 && spacing < last)
                assertEquals(1.0, lens.tick(i) + lens.tick(-i), 1e-12)
                last = spacing
            }
            assertEquals(0.0, lens.fraction(-lens.count * .5), 1e-12)
            assertEquals(1.0, lens.fraction(lens.count * .5), 1e-12)
        }
    }

    @Test fun tapsAndCursorAgreeAtTheEdgesAndBetweenBeats() {
        for (n in 5..36) {
            val lens = BeatLens(n)
            for (i in -n..n) assertEquals(i, lens.nearest(lens.tick(i)))
            for (pixel in 0..873) {
                val x = pixel / 873.0
                assertEquals(x, lens.fraction(lens.beatAt(x)), 1e-12)
                val picked = abs(lens.tick(lens.nearest(x)) - x)
                assertTrue((-n..n).all { abs(lens.tick(it) - x) >= picked - 1e-12 })
            }
            assertEquals(-n, lens.nearest(-.4))
            assertEquals(n, lens.nearest(1.4))
        }
    }

    @Test fun waveformPeaksAlignWithTicksAcrossPagesAndTrackOffsets() {
        val grid = Grid(anchorUs = 30_000_000).withAutoTempo(11973)
        val lens = BeatLens(9)
        val columns = 168
        for (page in listOf(-19L, 0L, 19L)) {
            for (offset in listOf(-2330, 0, 1740)) {
                for (i in listOf(-9, -8, -1, 0, 1, 8, 9)) {
                    val peaks = FloatArray(6000)
                    val bin = floor((grid.beatTimeUs(page + i) + offset * 1000L) / PEAK_US).toInt()
                    peaks[bin] = 1f
                    val wave = projectWave(peaks, grid, offset, page, lens, columns)
                    val col = (lens.tick(i) * columns).toInt()
                    assertEquals(1f, wave[col], 0f)
                    assertTrue(wave.indices.filter { wave[it] > 0f }.all { abs(it - col) <= 1 })
                }
            }
        }
        val blank = projectWave(FloatArray(0), grid, -2000, -80L, lens, columns)
        assertTrue(blank.all { it == 0f })
    }

    @Test fun narrowWideAndLargeTextLeaveRoomForControls() {
        val phone = PreviewSizing(332f, 720f, 1f)
        assertFalse(phone.split)
        assertFalse(phone.inlineControls)
        assertEquals(160f, phone.dockHeight(616f), .01f)
        val short = PreviewSizing(562f, 275f, 1f)
        assertFalse(short.split)
        assertTrue(short.inlineControls)
        assertEquals(100f, short.dockHeight(220f), .01f)
        val wide = PreviewSizing(720f, 338f, 1f)
        assertTrue(wide.split)
        assertTrue(wide.inlineControls)
        assertEquals(118f, wide.dockHeight(282f), .01f)
        val large = PreviewSizing(720f, 330f, 1.3f)
        assertFalse(large.split)
        assertTrue(large.inlineControls)
        assertTrue(PreviewSizing(292f, 510f, 1.6f).compactControls)
        assertTrue(PreviewSizing(292f, 510f, 1.6f).compactTitle)
    }
}
