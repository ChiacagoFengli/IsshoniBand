package com.isshoniband.v2.analysis

import com.isshoniband.v2.sync.TempoSamples
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BeatAnalyzerTest {
    @Test fun lighterOffbeatsOfferBothPulseRates() {
        for (bpm in listOf(79.0, 103.73)) {
            val rate = 8000
            val analyzer = BeatAnalyzer(rate, 1)
            val step = 30.0 / bpm
            analyzer.add(ShortArray(rate * 40) { i ->
                val t = i.toDouble() / rate
                val index = floor(t / step).toInt()
                val age = t - index * step
                val burst = if (index % 2 == 0) 19000 * sin(2 * PI * 110 * age)
                    else 4200 * sin(2 * PI * 2600 * age)
                (burst * exp(-age * 60)).roundToInt().toShort()
            })
            val estimate = requireNotNull(analyzer.finish())
            assertNull(estimate.barHints[3])
            val pair = listOf(estimate.bpmCenti, requireNotNull(estimate.alternateBpmCenti)).sorted()
            assertEquals(bpm * 100, pair.first().toDouble(), 4.0)
            assertEquals(bpm * 200, pair.last().toDouble(), 8.0)
            assertTrue(abs(pair.first() * 2 - pair.last()) <= 1)
        }
    }

    @Test fun cancellationStopsAnalysisBeforeSelection() {
        val analyzer = BeatAnalyzer(8000, 1)
        analyzer.add(ShortArray(80000) { (if (it % 4000 < 40) 12000 else 0).toShort() })
        var checks = 0
        assertNull(analyzer.finish { ++checks < 2 })
        assertEquals(2, checks)
    }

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
        val result = track(119.73, next = 151.0)
        assertFalse(result.reliable)
        assertTrue(result.barHints.isEmpty())
    }

    @Test fun silenceAndNoise() {
        val a = BeatAnalyzer(8000, 1)
        a.add(ShortArray(80000))
        assertNull(a.finish())
        val random = Random(3)
        a.add(ShortArray(240000) { random.nextInt().toShort() })
        val result = a.finish()
        assertFalse(result?.reliable == true)
        assertTrue(result?.barHints.isNullOrEmpty())
    }

    // 先放一拍弱起，确保返回的是强拍位置，不能机械沿用首个起音。
    private fun pulses(bpm: Double, levels: List<Int>, later: Double = bpm): BeatEstimate {
        val rate = 8000
        val analyzer = BeatAnalyzer(rate, 1)
        var at = .43
        // 高速时延长样本，避免短片段的 5 ms 帧量化误差主导速度拟合。
        val half = if (bpm >= 200) 96 else 48
        val pcm = ShortArray(((at + half * 60 / bpm + half * 60 / later) * rate).roundToInt())
        repeat(2 * half) { i ->
            val start = (at * rate).roundToInt()
            val strength = levels[(i + levels.size - 1) % levels.size]
            for (j in 0 until 400) {
                val t = j.toDouble() / rate
                pcm[start + j] = (strength * sin(2 * PI * 128 * t) * exp(-70 * t)).roundToInt().toShort()
            }
            at += 60 / (if (i < half) bpm else later)
        }
        analyzer.add(pcm)
        return requireNotNull(analyzer.finish())
    }

    private fun checkBeats(bpm: Double, levels: List<Int>) {
        val e = pulses(bpm, levels)
        val description = "BPM=$bpm levels=$levels estimate=$e"
        val hint = e.barHints[levels.size]
        assertNotNull(description, hint)
        assertEquals(description, bpm * 100, hint!!.bpmCenti.toDouble(), 6.0)
        assertEquals(description, 430000.0 + 60e6 / bpm, hint.timeUs.toDouble(), 15000.0)
    }

    @Test fun locatesDownbeatAfterPickupAtDifferentTempos() {
        for (grid in TempoSamples.four) {
            checkBeats(grid.effectiveBpm, listOf(19000, 5500, 5500))
        }
    }

    @Test fun regularAccentsRespectSelectedBarLength() {
        checkBeats(221.37, listOf(21000, 5000, 5000, 13500, 5000, 5000))
        for (count in 2..12) {
            checkBeats(if (count > 8) 234.91 else 161.0, List(count) { if (it == 0) 20000 else 5500 })
        }
    }

    @Test fun otherAccentPatternsAndChangingTriplesAreNotTripleEvidence() {
        for (levels in listOf(listOf(12000), listOf(20000, 5000), listOf(20000, 5000, 13000, 5000))) {
            val e = pulses(147.53, levels)
            assertNull(e.toString(), e.barHints[3])
            assertNull(e.toString(), e.barHints[1])
        }
        val varying = pulses(119.73, listOf(20000, 5000, 5000), later = 151.0)
        assertNull(varying.barHints[3])
    }
}
