package com.isshoniband.v2.sync

import org.junit.Assert.*
import org.junit.Test

class ClickPolicyTest {
    @Test fun firstBeatResumeLoopAndLocalPreferenceUseSameEntry() {
        for ((tempo, meter) in TempoSamples.four.zip(listOf(3, 4, 4, 7))) {
            val grid = tempo.copy(beatsPerBar = meter, countInBars = 1)
            val a = grid.scoreTimeUs(9L * meter)
            val loop = PracticeLoop("a", "b", a, a + 12_000_000)
            for (base in listOf(PlanMath.planPlay(0, grid, 0, 1),
                PlanMath.planPlay(a + 12345, grid, 0, 2), PlanMath.loopPlay(grid, loop, 0, 3))) {
                val restricted = base.copy(grid = grid.copy(countOnly = true))
                for (turn in if (base.loop != null) 0L..2L else 0L..0L) {
                    val target = base.nominalEntry(turn)
                    val first = grid.beatIndexAtOrAfter(target.toDouble())
                    val points = (first - meter - 1..first + 1).map(grid::beatTimeUs)
                    assertEquals(meter, points.count { restricted.clickAllowed(it, turn) })
                    assertEquals(meter, points.count { base.clickAllowed(it, turn, true) })
                    assertFalse(restricted.clickAllowed(grid.beatTimeUs(first), turn))
                    assertTrue(base.clickAllowed(grid.beatTimeUs(first), turn))
                    assertEquals(base.musicEntry(turn), restricted.musicEntry(turn))
                }
            }
        }
    }
    @Test fun seekAndZeroCountInAreSilentForCountOnly() {
        val g = Grid(countOnly = true)
        assertFalse(PlanMath.planPlay(0, g, 0, 1).clickAllowed(0.0))
        val seek = PlanMath.startAt(300_000, g.copy(countInBars = 2), null, 0, 2, true)
        assertFalse(seek.clickAllowed(500_000.0))
    }
}
