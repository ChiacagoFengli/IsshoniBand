package com.isshoniband.v2.analysis

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BeatAnalyzerTest {
    private fun track(bpm: Double, intro: Double = 2.33, next: Double = bpm): BeatEstimate {
        val rate = 8000
        val analyzer = BeatAnalyzer(rate, 2)
        var beat = intro
        val random = Random(3)
        val block = ShortArray(1031)
        repeat(rate * 2 * 60 / block.size) { n ->
            for (i in block.indices) {
                val s = n * block.size + i
                val t = (s / 2).toDouble() / rate
                if (t >= beat + 60 / (if (beat < 30) bpm else next))
                    beat += 60 / (if (beat < 30) bpm else next)
                val age = t - beat
                val drum = if (age < 0) 0.0 else
                    exp(-age * 35) * (18000 * sin(390 * age) + random.nextInt(-7000, 7000))
                val mix = drum + 1700 * sin(1370 * t)
                block[i] = (if (s % 2 == 0) mix else -mix).toInt().toShort()
            }
            analyzer.add(block)
        }
        return requireNotNull(analyzer.finish()).also { println(it) }
    }

    @Test fun fractionalTempoWithIntro() {
        val e = track(119.73, 12.33)
        assertTrue(e.reliable)
        assertEquals(11973, e.bpmCenti)
        assertEquals(12330000.0, e.beatUs.toDouble(), 12000.0)
    }

    @Test fun fastTempo() {
        val e = track(181.0)
        assertTrue(e.reliable)
        assertEquals(18100, e.bpmCenti)
        assertEquals(2330000.0, e.beatUs.toDouble(), 12000.0)
    }

    @Test fun changingTempo() {
        assertFalse(track(119.73, next = 151.0).reliable)
    }

    @Test fun silenceAndNoise() {
        val a = BeatAnalyzer(8000, 1)
        a.add(ShortArray(80000))
        assertNull(a.finish())
        val random = Random(3)
        a.add(ShortArray(240000) { random.nextInt().toShort() })
        assertFalse(a.finish()?.reliable == true)
    }
}
