package com.isshoniband.v2.sync

import com.isshoniband.v2.ui.previewPlan
import com.isshoniband.v2.audio.FrameStepper
import com.isshoniband.v2.audio.PcmRingBuffer
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToLong

class DriftCorrectionTest {
    @Test fun legacyFileAndLateEntry() {
        val g = Grid()
        val point = Json.decodeFromString(ScorePoint.serializer(), """{"fileUs":2000000,"bar":9}""")
        assertNull(point.second)
        assertEquals(-14_000_000.0, point.timing(g).at(0.0), 0.0)
        assertEquals(14_000_000.0, point.timing(g).scoreAt(0), 0.0)
        assertEquals(84_000_000L, point.endUs(70_000_000L, g))
    }

    @Test fun twoAnchorsAndTimelineRoundTripAtDifferentTempos() {
        for (tempo in TempoSamples.four) for (meter in listOf(3, 4, 7)) {
            val g = tempo.copy(beatsPerBar = meter, countInBars = 1)
            val first = ScorePoint(3_500_000, 9, 2)
            val later = ScorePoint(0, 73, 3)
            for (rate in listOf(.99567, 1.00007, 1.0135)) {
                val f2 = first.fileUs + ((later.scoreUs(g) - first.scoreUs(g)) * rate).roundToLong()
                val p = first.copy(second = SecondPoint(f2, later.bar, later.beat))
                val saved = Json.encodeToString(ScorePoint.serializer(), p)
                assertEquals(p, Json.decodeFromString(ScorePoint.serializer(), saved))
                val map = p.timing(g)
                assertEquals(rate, map.rate, .0000001)
                assertEquals(first.fileUs.toDouble(), map.at(first.scoreUs(g).toDouble()), .0001)
                assertEquals(f2.toDouble(), map.at(later.scoreUs(g).toDouble()), .0001)
                assertEquals(later.scoreUs(g), p.endUs(f2, g))
                assertEquals(200_000_000.0, map.scoreAt(map.at(200_000_000.0).roundToLong()), 1.0)
                val audition = previewPlan(g.copy(anchorUs = first.fileUs, previewRate = map.rate))
                assertEquals(0, audition.grid.countInBars)
                assertEquals(f2.toDouble(), audition.grid.beatTimeUs(64L * meter + 1), 1.1)
                assertEquals(g.beatUs, Json.decodeFromString(Grid.serializer(),
                    Json.encodeToString(Grid.serializer(), g.copy(previewRate = map.rate))).beatUs, 0.0)
            }
        }
    }

    @Test fun smallFractionSurvivesBlockRounding() {
        for (rate in listOf(1.00007, .99991)) for (sr in listOf(44100, 48000)) {
            val phase = FrameStepper()
            val block = sr / 200
            val n = 300 * sr / block
            var read = 0L
            repeat(n) { read += phase.advance(block, rate) }
            assertEquals(block * n * rate, read + phase.fraction, .00001)
            assertEquals((block * n * rate).roundToLong(), (read + phase.fraction).roundToLong())
        }
    }

    @Test fun interpolationKeepsLookaheadAcrossRingWrap() {
        val ring = PcmRingBuffer(5, 1)
        ring.write(shortArrayOf(1, 2, 3, 4, 5), 0, 5)
        val out = ShortArray(4)
        assertEquals(4, ring.read(out, 4, 3))
        assertEquals(2, ring.available())
        ring.write(shortArrayOf(6, 7, 8), 0, 3)
        assertEquals(4, ring.read(out, 4, 3))
        assertArrayEquals(shortArrayOf(4, 5, 6, 7), out)
        assertEquals(2, ring.read(out, 4))
        assertEquals(7, out[0].toInt())
        assertEquals(8, out[1].toInt())
    }

    @Test fun refuseBadPointsAndUseUnmodifiedFirstWhenGridChanges() {
        val g = Grid()
        val first = ScorePoint(0, 1, 1)
        val next = first.suggestLater(g, 120_000_000)!!
        assertEquals(45, next.bar)
        assertTrue(first.suggestLater(g, 1_000_000) == null)
        val p = first.copy(second = SecondPoint(next.fileUs + 27_000, next.bar, 1))
        assertNull(p.correctionError(g))
        assertNotNull(p.correctionError(g.withManualTempo(180)))
        assertEquals(1.0, p.timing(g.withManualTempo(180)).rate, 0.0)
        assertNotNull(first.copy(second = SecondPoint(1_000_000, 1, 3)).correctionError(g))
        assertNotNull(first.copy(second = SecondPoint(-50, 2, 1)).correctionError(g))
        assertNotNull(first.copy(second = SecondPoint(1_000_000, 1, 1)).correctionError(g))
    }
}
