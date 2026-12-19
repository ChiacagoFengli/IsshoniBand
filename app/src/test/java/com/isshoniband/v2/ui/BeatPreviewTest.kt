package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.*
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class BeatPreviewTest {
    @Test fun switchingPulseRatesKeepsTheCursorAndScoreBeat() {
        for (sample in TempoSamples.four) {
            val source = sample.copy(anchorUs = 2_330_000L, previewBeat = 3, countInBars = 1)
            val primary = (sample.effectiveBpm * 100).roundToInt()
            val other = if (primary * 2 <= 32500) primary * 2 else (primary + 1) / 2
            val position = 31_720_123L
            val first = source.withAutoTempo(primary)
            val alternate = first.withAutoTempo(other)
            for (grid in listOf(first, alternate, alternate.withAutoTempo(primary))) {
                val plan = previewPlan(grid).fromCursor(position)
                assertEquals(position, plan.positionUs)
                assertEquals(position, plan.musicFromUs)
                assertEquals(position, plan.clicksFromUs)
                assertEquals(source.anchorUs, plan.grid.anchorUs)
                assertEquals(source.previewBeat, plan.grid.previewBeat)
                assertEquals(grid.autoBpmCenti, plan.grid.autoBpmCenti)
            }
            assertEquals(first, alternate.withAutoTempo(primary))
            assertEquals(sample.autoBpmCenti, source.autoBpmCenti)
        }
    }

    @Test fun onlyTheFormalBeatStartsThePreviewClick() {
        for (bars in listOf(0, 1, 2, 4)) {
            val grid = Grid(181, 4, 2_330_000L, countInBars = bars)
            val plan = previewPlan(grid)
            assertEquals(1_330_000L, plan.positionUs)
            assertEquals(1_330_000L, plan.musicFromUs)
            assertEquals(grid.anchorUs, plan.clicksFromUs)
            for (k in -16L..-1L) assertFalse(plan.clickAllowed(grid.beatTimeUs(k)))
            assertTrue(plan.clickAllowed(grid.beatTimeUs(0)))
            assertTrue(plan.clickAllowed(grid.beatTimeUs(1)))
            assertEquals(bars, grid.countInBars)
        }
    }

    @Test fun previewDoesNotChangeSongOrAutoTempo() {
        val song = Grid(anchorUs = 2_330_000L, countInBars = 1, active = false).withAutoTempo(11973)
        val plan = previewPlan(song)
        assertEquals(song.copy(active = true, countInBars = 0), plan.grid)
        assertFalse(song.active)
        assertEquals(1, song.countInBars)
        assertEquals(song.beatTimeUs(200), plan.grid.beatTimeUs(200), 0.0)
        val enabled = song.copy(active = true)
        val room = PlanMath.planPlay(0L, enabled, 0L, 1L)
        assertTrue(room.clickAllowed(room.grid.beatTimeUs(-4)))
        assertFalse(plan.clickAllowed(enabled.beatTimeUs(-4)))
    }

    @Test fun shortIntroStartsAtFileBeginning() {
        for (anchor in listOf(0L, 1L, 500_000L, 1_000_000L)) {
            val plan = previewPlan(Grid(anchorUs = anchor, countInBars = 2))
            assertEquals(0L, plan.positionUs)
            assertEquals(0L, plan.musicFromUs)
            assertEquals(anchor, plan.clicksFromUs)
        }
    }

    @Test fun negativeAnchorKeepsTheRealBeatAndWaitsForTheFile() {
        val grid = Grid(anchorUs = -725_000L, countInBars = 2)
        val plan = previewPlan(grid)
        assertEquals(grid.anchorUs, plan.positionUs)
        assertEquals(0L, plan.fromCursor(plan.positionUs).musicFromUs)
        assertFalse(plan.clickAllowed(grid.beatTimeUs(-1)))
        assertTrue(plan.clickAllowed(grid.beatTimeUs(0)))
    }

    @Test fun seekingAndReplayingNeverReintroduceACountIn() {
        val plan = previewPlan(Grid(anchorUs = 330_000_000L, countInBars = 1))
        val earlier = plan.fromCursor(5_000_000L)
        assertEquals(5_000_000L, earlier.musicFromUs)
        assertEquals(330_000_000L, earlier.clicksFromUs)
        val later = plan.fromCursor(334_300_000L)
        assertEquals(334_300_000L, later.musicFromUs)
        assertEquals(334_300_000L, later.clicksFromUs)
        val replay = plan.fromCursor(plan.positionUs)
        assertEquals(329_000_000L, replay.musicFromUs)
        assertEquals(330_000_000L, replay.clicksFromUs)
    }
}
