package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.RoomBpmRange
import com.isshoniband.v2.sync.TempoSamples
import com.isshoniband.v2.sync.stepTempo
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Assert.*
import org.junit.Test

class TempoInputTest {
    @Test fun acceptsOnlyWholeNumbersInsideRoomRange() {
        val low = RoomBpmRange.first
        val high = RoomBpmRange.last
        for (invalid in listOf("", "-$low", "+$low", "$low.0", "1e2", "999999999999",
            (low - 1).toString(), (high + 1).toString())) {
            assertNull(manualTempoOrNull(invalid))
        }
        for (sample in TempoSamples.four) {
            if (sample.autoBpmCenti != null) assertNull(manualTempoOrNull(sample.tempoLabel))
            val source = sample.copy(anchorUs = 2_330_000L, previewBeat = 3, countInBars = 1)
            for (target in listOf(low, sample.bpm, high)) {
                val value = requireNotNull(manualTempoOrNull(target.toString()))
                assertEquals(source.copy(bpm = target, autoBpmCenti = null), source.withManualTempo(value))
            }
        }
    }

    @Test fun singleStepsRoundInDirectionAndHoldingStopsAtLimits() {
        for (sample in TempoSamples.four) {
            val source = sample.copy(anchorUs = -250_000L, previewBeat = 2)
            for (delta in listOf(-1, 1)) {
                val start = if (delta > 0) floor(source.effectiveBpm) else ceil(source.effectiveBpm)
                val target = (start.toInt() + delta).coerceIn(RoomBpmRange)
                assertEquals(source.copy(bpm = target, autoBpmCenti = null), source.stepTempo(delta))
                var grid = source
                repeat(RoomBpmRange.count() + 1) { grid = grid.stepTempo(delta) }
                val limit = if (delta > 0) RoomBpmRange.last else RoomBpmRange.first
                assertEquals(source.copy(bpm = limit, autoBpmCenti = null), grid)
            }
        }
    }

    @Test fun repeatsAccelerateThenStayBounded() {
        val delays = (0..200).map(::tempoRepeatDelayMs)
        assertTrue(delays.zipWithNext().all { (a, b) -> a >= b })
        assertTrue(delays[0] > delays[5] && delays[5] > delays[15])
        assertEquals(delays[15], delays.last())
        assertTrue(delays.last() > 0)
    }
}
