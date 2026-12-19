package com.isshoniband.v2.sync

import com.isshoniband.v2.ui.TempoMismatch
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToLong

class PartTempoTest {
    @Test fun independentTempoIsAnchoredAndDoesNotModifyTheGrid() {
        val example = TempoMismatch(File("v.mp4"), Grid().withAutoTempo(18190), Grid(bpm = 182))
        assertEquals(33, example.driftMs)
        assertEquals(182.0 / 181.90, example.ratio!!, 1e-12)
        for (g in TempoSamples.four + example.target) {
            val source = if (g.tempoCenti() >= 3010) g.tempoCenti() - 10 else g.tempoCenti() + 10
            val p = ScorePoint(3_500_000, 9, 1)
            val timing = p.timing(g, source)
            val origin = p.scoreUs(g).toDouble()
            assertEquals(p.fileUs.toDouble(), timing.at(origin), .0001)
            assertEquals(p.fileUs + 300_000_000.0 * (g.tempoCenti().toDouble() / source), timing.at(origin + 300_000_000), 1e-5)
            assertEquals(1.0, p.timing(g).rate, 0.0)
            assertEquals(1.0, p.timing(g, if (g.bpm < 150) 30000 else 6000).rate, 0.0)
            val second = SecondPoint(p.fileUs + (g.beatUs * 32).roundToLong(), 17, 1)
            assertEquals(1.0, p.copy(second = second).timing(g, source).rate, 1e-6)
        }
    }
}
