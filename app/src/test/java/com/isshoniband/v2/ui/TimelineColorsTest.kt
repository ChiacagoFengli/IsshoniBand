package com.isshoniband.v2.ui

import androidx.compose.ui.graphics.Color
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.PracticeLoop
import com.isshoniband.v2.sync.TempoSamples
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ceil

class TimelineColorsTest {
    @Test fun firstBeatAndSeekingShareScale() {
        for (sample in TempoSamples.four + Grid(bpm = 172)) {
            val grid = sample.copy(countInBars = 1, beatsPerBar = 4)
            val scale = SongScale(grid.countInStartUs(0), 240_000_000)
            val intro = ceil(240_000_000.0 / grid.effectiveBpm)
            assertEquals(intro / (intro + scale.endUs), scale.fraction(0.0).toDouble(), 1e-8)
            val loop = PracticeLoop("a", "b", 20_000_000, 50_000_000)
            val mark = 32_123_456L
            assertTrue(abs(scale.target(scale.fraction(mark.toDouble()), loop) - mark) <= 10L)
            assertEquals(loop.startUs, scale.target(0f, loop))
            assertEquals(0L, scale.target(0f, null))
        }
    }

    @Test fun noMinimumWidthOrPhantomIntro() {
        val grid = Grid(bpm = 325, beatsPerBar = 1, countInBars = 1)
        val end = 3_600_000_000L
        val scale = SongScale(grid.countInStartUs(0), end)
        assertEquals(184616.0 / (end + 184616), scale.fraction(0.0).toDouble(), 1e-10)
        val direct = SongScale(grid.copy(countInBars = 0).countInStartUs(0), end)
        assertEquals(0f, direct.fraction(0.0), 0f)
    }

    @Test fun originalColorsAndMonochrome() {
        val rail = TimelineColors(Color.Blue, Color.Red)
        assertEquals(Color.Red, rail.fill(true, true))
        assertEquals(Color.Blue, rail.fill(false, true))
        for (intro in listOf(true, false)) {
            val future = rail.fill(intro, false)
            assertTrue(future.alpha > 0f && future.alpha < 1f)
            assertEquals(rail.fill(intro, true), future.copy(alpha = 1f))
        }
        val mono = TimelineColors(Color.Blue, Color.Blue)
        assertEquals(mono.fill(true, true), mono.fill(false, true))
        assertTrue(mono.thickness(true) > mono.thickness(false))
    }
}
