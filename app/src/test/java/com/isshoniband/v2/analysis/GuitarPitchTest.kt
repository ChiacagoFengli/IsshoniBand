package com.isshoniband.v2.analysis

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GuitarPitchTest {
    private val random = Random(350)
    private fun tone(rate: Int, hz: Double, partials: List<Double>, noise: Double): FloatArray =
        FloatArray(rate / 10) { i ->
            val t = i.toDouble() / rate
            val signal = partials.mapIndexed { index, weight ->
                weight * sin(2 * PI * hz * (index + 1) * t + index * .33)
            }.sum()
            (.12 + .32 * exp(-t * 3.4) * signal + noise * (random.nextDouble() - .5)).toFloat()
        }

    @Test fun sixStringsBothSampleRatesDetuningAndHarmonics() {
        var maxError = 0.0
        var count = 0
        for (rate in listOf(12000, 11025)) {
            val detector = GuitarPitch(rate)
            for (string in GuitarString.entries) for (cents in listOf(-65, -20, -3, 0, 3, 20, 65)) {
                val hz = string.hz * 2.0.pow(cents / 1200.0)
                for (harmonics in listOf(listOf(1.0), listOf(1.0, .4, .33, .2),
                    listOf(.2, 1.0, .08), listOf(.21, .08, 1.0))) {
                    val input = tone(rate, hz, harmonics, .012)
                    val found = detector.estimate(input)
                    val tag = "$rate $string $cents $harmonics $found"
                    assertNotNull(tag, found)
                    val error = abs(1200.0 * log2(found!! / hz))
                    assertTrue(tag, error < 2.0)
                    assertEquals(tag, string, GuitarString.nearest(found))
                    maxError = maxOf(error, maxError)
                    count++
                }
            }
        }
        println("TUNER samples=$count maxErrorCents=$maxError")
    }

    @Test fun noReadingForSilenceDcNoiseOrInvalidSamples() {
        val detector = GuitarPitch(12000)
        for (value in listOf(0f, .3f, Float.NaN)) assertNull(detector.estimate(FloatArray(1200) { value }))
        repeat(30) { assertNull(detector.estimate(FloatArray(1200) { random.nextFloat() - .5f })) }
        assertNull(detector.estimate(tone(12000, 880.0, listOf(1.0), 0.0)))
        assertNull(detector.estimate(tone(12000, 880.0, listOf(1.0), 0.0).map { it * .0001f }.toFloatArray()))
    }

    @Test fun needleClearsOnSilenceAndRequiresStableSamplesAfterChangingString() {
        val s = PitchStability()
        assertNull(s.update(110.0))
        assertEquals(110.0, s.update(110.0)!!, 0.01)
        assertNull(s.update(82.41))
        assertEquals(82.41, s.update(82.41)!!, 0.01)
        assertNull(s.update(null))
        assertNull(s.update(110.0))
        assertTrue(GuitarReading(GuitarString.A, 110.0).tuned)
        assertTrue(GuitarReading(GuitarString.A, 108.0).cents < 0)
        assertTrue(GuitarReading(GuitarString.A, 112.0).cents > 0)
        assertEquals(GuitarString.LOW_E, GuitarString.nearest(82.4))
        assertEquals(GuitarString.HIGH_E, GuitarString.nearest(329.6))
    }
}
