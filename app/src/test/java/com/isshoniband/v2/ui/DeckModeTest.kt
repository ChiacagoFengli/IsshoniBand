package com.isshoniband.v2.ui

import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.*
import org.junit.Assert.*
import org.junit.Test

class DeckModeTest {
    @Test fun practiceTimeKeepsTheSameBeatAndCountIn() {
        for (sample in TempoSamples.four) {
            val grid = sample.copy(countInBars = 1, beatsPerBar = 4)
            val plan = PlanMath.planPlay(0, grid, 0, 1)
            val first = plan.positionUs.toDouble() + 10.0
            assertEquals("预备 · 4 拍", readBeat(plan, first, true).caption)
            assertEquals("练习 · 0:00", readBeat(plan, 0.0, true).caption)
            assertEquals("第 1 小节", readBeat(plan, 0.0).caption)
            val time = 65_000_000.0
            assertEquals("练习 · 1:05", readBeat(plan, time, true).caption)
            assertEquals(readBeat(plan, time).active, readBeat(plan, time, true).active)
            assertEquals("已暂停 · 1:05", readBeat(plan.copy(state = PlanState.PAUSED), time, true).caption)
        }
    }

    @Test fun morePulsesWrapOnNarrowScreensOnlyIfThereIsRoom() {
        assertEquals(1, beatPadRowCount(4, 300f, 62f))
        assertEquals(1, beatPadRowCount(6, 320f, 62f))
        assertEquals(2, beatPadRowCount(9, 248f, 62f))
        assertEquals(2, beatPadRowCount(12, 320f, 62f))
        assertEquals(1, beatPadRowCount(12, 480f, 62f))
        assertEquals(1, beatPadRowCount(12, 300f, 32f))
    }

    @Test fun narrowAndLargeWindowLayouts() {
        assertTrue(roomUsesSplit(834.dp, 1250.dp, 1f))
        assertTrue(roomUsesSplit(1340.dp, 800.dp, 1f))
        assertFalse(roomUsesSplit(350.dp, 680.dp, 1f))
        assertFalse(roomUsesSplit(580.dp, 198.dp, 1f))
    }
}
