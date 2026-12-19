package com.isshoniband.v2.sync

import org.junit.Assert.*
import org.junit.Test
import com.isshoniband.v2.net.MemberInfo

class StartWindowTest {
    @Test fun leadIncludesAllDevicesWithoutSummingParallelOutputs() {
        assertEquals(300, outputLeadMs(50, true, -300))
        assertEquals(50, outputLeadMs(50, true, 300))
        assertEquals(50, outputLeadMs(50, false, -300))
        assertEquals(600_000L, startLeadUs(300, 0))
        assertEquals(800_000L, startLeadUs(20, 600))
        assertEquals(1_000_000L, startLeadUs(300, 800))
        assertEquals(1_000_000L, startLeadUs(800, 20))
        assertEquals(4_200_000L, startLeadUs(300, Int.MAX_VALUE))
        for (sample in TempoSamples.four + Grid(bpm = 181)) {
            val grid = sample.copy(beatsPerBar = 4, countInBars = 1)
            for (lag in listOf(0, 300, 600, 800, 2500)) {
                val lead = startLeadUs(0, outputLeadMs(lag, true, -300))
                val play = PlanMath.planPlay(0, grid, lead, 1L)
                val first = grid.beatTimeUs(-4)
                assertTrue(play.clickAllowed(first))
                assertTrue(play.hostUsAtTimeline(first) - lag * 1000 >= 199_999.0)
                assertEquals(0L, play.targetUs)
                assertEquals(4, (-6L..1L).count { k -> k < 0 && play.clickAllowed(grid.beatTimeUs(k)) })
                val direct = PlanMath.startAt(45_000_000, grid, null, lead, 2L, true)
                assertEquals(45_000L, RoomBookmarks().capture(direct, 10L).mark.positionMs)
            }
        }
    }

    @Test fun longestMemberCoversBookmarksAndDoesNotShrinkWhilePlaying() {
        val short = MemberInfo("host", "鼓", endUs = 180_000_000)
        val long = MemberInfo("client", "吉他", endUs = 300_000_000)
        val room = SessionState(selfName = "drums", members = listOf(short, long))
        assertTrue(299_000_000L.insideSong(room.roomEndUs))
        assertFalse(301_000_000L.insideSong(room.roomEndUs))
        val lost = room.withMembers(listOf(short), true)
        assertEquals(300_000_000L, lost.roomEndUs)
        assertEquals(180_000_000L, lost.withMembers(listOf(short), false).roomEndUs)
        assertEquals(310_000_000L, lost.withMembers(listOf(short), true, 310_000_000L).roomEndUs)
        assertTrue(900_000_000L.insideSong(0))
    }
}
