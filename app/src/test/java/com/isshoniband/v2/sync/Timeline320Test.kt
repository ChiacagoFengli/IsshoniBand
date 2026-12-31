package com.isshoniband.v2.sync

import org.junit.Assert.*
import org.junit.Test

class Timeline320Test {
    private val grid = Grid(181, 4, 2_330_000, countInBars = 1)

    @Test fun countInAt181WithBluetooth() {
        val p = PlanMath.planPlay(0, grid, 1_000_000, 7)
        assertEquals(1_004_033L, p.clicksFromUs + grid.anchorUs)
        val first = p.grid.beatTimeUs(-4)
        assertTrue(p.clickAllowed(first))
        assertFalse(p.clickAllowed(p.grid.beatTimeUs(-5)))
        for (compensationMs in listOf(0, 300)) {
            val speaker = p.hostUsAtTimeline(first) - compensationMs * 1000
            assertEquals(first, p.timelineAtHostUs(speaker + compensationMs * 1000), 1e-6)
        }
    }

    @Test fun countInStartsOnGridEvenAfterRounding() {
        for (tempo in TempoSamples.four) {
            val g = tempo.copy(anchorUs = grid.anchorUs, countInBars = 1)
            for (k in 0..256L) {
                val beat = g.beatTimeUs(k).toLong()
                for (entry in listOf(beat, beat + 1, beat + 12345)) {
                    val start = g.countInStartUs(entry)
                    val first = g.beatIndexAtOrAfter(start.toDouble())
                    assertEquals(4L, g.beatIndexAtOrAfter(entry.toDouble()) - first)
                    assertTrue(g.beatTimeUs(first) >= start)
                }
            }
        }
    }

    @Test fun autoUsesCentiAndManualIsInteger() {
        val g = grid.withAutoTempo(11973)
        assertEquals("119.73", g.tempoLabel)
        assertEquals(60_000_000.0 * 480 / 119.73, g.beatTimeUs(480) - g.anchorUs, 1e-6)
        assertEquals("120", g.stepTempo(1).tempoLabel)
        assertEquals("119", g.stepTempo(-1).tempoLabel)
        assertNull(g.withManualTempo(140).autoBpmCenti)
    }

    @Test fun bookmarksAndLoopFollowRealBeats() {
        val g = grid.withAutoTempo(11973)
        val fixed = SongBookmark("a", 9_000)
        val musical = SongBookmark("b", 0, bar = 8, beat = 4).resolve(g)
        assertEquals(31L, musical.gridIndex(g))
        assertEquals(fixed, fixed.resolve(grid))
        assertNotEquals(musical.positionMs, musical.resolve(grid).positionMs)
        val three = g.copy(beatsPerBar = 3)
        val retained = musical.resolve(three)
        assertNull(retained.gridIndex(three))
        assertNotNull(retained.issue(three))
        assertEquals(4, retained.beat)
        assertEquals(musical, retained.resolve(g))
        val loop = PracticeLoop.between(fixed, musical, g, 90_000_000)!!
        assertNull(PracticeLoop.between(musical, fixed, g, 0))
        val p = PlanMath.loopPlay(g, loop, 100_000, 7)
        for (turn in listOf(0L, 1L, 20L, 10000L)) {
            val at = p.hostUsAtTimeline(p.positionUs.toDouble(), turn)
            assertEquals(turn, p.turnAt(at))
            assertEquals(p.positionUs.toDouble(), p.timelineAtHostUs(at), 0.0001)
            assertEquals(p.positionUs.toDouble(), p.videoTimeUs(at), 0.0001)
            assertEquals(loop.startUs, p.nominalEntry(turn))
            val last = p.hostUsAtTimeline(loop.endUs - 1.0, turn)
            assertEquals(loop.endUs - 1.0, p.timelineAtHostUs(last), 0.0001)
            assertEquals(p.positionUs.toDouble(), p.timelineAtHostUs(last + 1), 0.0001)
        }
        assertFalse(p.clickAllowed(loop.endUs.toDouble()))
        assertNull(PlanMath.planStop(p, 9).loop)
        assertNull(PlanMath.planBookmark(p, fixed, 8).loop)
        assertEquals(loop.startUs, PlanMath.loopPlay(g.copy(countInBars = 0), loop, 0, 7).positionUs)
    }
}
