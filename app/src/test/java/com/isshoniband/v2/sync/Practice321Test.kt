package com.isshoniband.v2.sync

import org.junit.Assert.*
import org.junit.Test

class Practice321Test {
    private val g = Grid(bpm = 120, countInBars = 1)
    private val range = PracticeLoop("a", "b", 60_000_000, 90_000_000)

    @Test fun partialFirstPassThenFullCountIns() {
        val s = 10_000_000L
        val p = PlanMath.startAt(75_000_000, g, range, s, 3L, true)
        assertEquals(75_000_000L, p.musicEntry(0))
        assertFalse(p.clickAllowed(74_500_000.0, 0))
        assertTrue(p.clickAllowed(75_000_000.0, 0))
        val wrap = s + 15_000_000.0
        for (i in 1L..3L) {
            val t = wrap + (i - 1) * 32_000_000L
            assertEquals(89_999_999.0, p.timelineAtHostUs(t - 1), 0.0)
            assertEquals(i, p.turnAt(t))
            assertEquals(58_000_000.0, p.timelineAtHostUs(t), 0.0)
            assertEquals(t, p.hostUsAtTimeline(58_000_000.0, i), 0.0)
            assertEquals(58_100_000.0, p.videoTimeUs(t + 100_000), 0.0)
            assertTrue(p.clickAllowed(58_000_000.0, i))
            assertFalse(p.clickAllowed(90_000_000.0, i))
            assertEquals(60_000_000L, PlanMath.planPause(p, t.toLong() + 500_000, 4).positionUs)
            assertEquals(63_000_000L, PlanMath.planPause(p, t.toLong() + 5_000_000, 4).positionUs)
        }
    }

    @Test fun loopStaysLockedUntilDisabled() {
        for (t in listOf(0L, 59_999_999L, 90_000_000L, 120_000_000L)) {
            val locked = PlanMath.startAt(t, g, range, 1, 2, true)
            assertEquals(range, locked.loop)
            assertEquals(if (t < range.startUs) range.startUs else range.endUs - 1, locked.positionUs)
            assertTrue(PlanMath.skipTarget(locked, 1, 15_000_000, 120_000_000) in range)
            val free = PlanMath.startAt(t, g, null, 1, 2, true)
            assertNull(free.loop)
            assertEquals(t, free.positionUs)
        }
        val p = PlanMath.startAt(range.startUs, g, range, 1, 3, false)
        assertEquals(58_000_000L, p.positionUs)
        val paused = PlanMath.planPause(p, 6_000_001L, 4)
        val again = PlanMath.startAt(paused.positionUs, g, range, 7_000_000, 5, false)
        assertEquals(range, again.loop)
        assertEquals(64_000_000L, again.targetUs)
        assertEquals(62_000_000L, again.positionUs)
        assertEquals(62_000_000L, again.musicFromUs)
        val noCount = PlanMath.startAt(64_000_000, g.copy(countInBars = 0), range, 0, 6, true)
        assertEquals(60_000_000.0, noCount.timelineAtHostUs(26_000_000.0), 0.0)
    }

    @Test fun seekBeforeLaunchDoesNotLoseLeadOrRunPastEnd() {
        val p = PlanMath.startAt(45_000_000, g, null, 2_000_000, 1, true)
        val t = PlanMath.skipTarget(p, 1_500_000, -15_000_000, 66_000_000)
        assertEquals(30_000_000L, t)
        val p2 = PlanMath.startAt(t, g, null, 2_100_000, 2, true)
        assertEquals(15_000_000L, PlanMath.skipTarget(p2, 1_600_000, -15_000_000, 66_000_000))
        assertEquals(66_000_000L, PlanMath.skipTarget(p, 20_000_000, 15_000_000, 66_000_000))
        assertEquals(0L, PlanMath.skipTarget(RoomPlan(), 0, -15_000_000, 66_000_000))
    }
}
