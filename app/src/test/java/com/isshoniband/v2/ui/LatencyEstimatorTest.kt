package com.isshoniband.v2.ui

import org.junit.Assert.*
import org.junit.Test

class LatencyEstimatorTest {
    private fun LatencyEstimator.series(offset: Int, skip: Int = 0) {
        val period = 60_000 / bpm
        repeat(LatencyEstimator.WARMUP + LatencyEstimator.REQUIRED) {
            tap(offset + (it + skip) * period)
        }
    }

    @Test fun wholeBeatOffsetsAndLateStarts() {
        for (delay in listOf(0, 300, 749, 750, 999, 1000, 1500, 2250, 2500)) {
            val estimator = LatencyEstimator()
            estimator.series(delay, 4)
            assertEquals(2, estimator.round)
            assertNull(estimator.estimate)
            estimator.series(delay, 2)
            assertEquals(delay, estimator.estimate?.offsetMs)
        }
    }

    @Test fun missesDuplicatesAndStrayTapsDoNotShiftBeats() {
        val estimator = LatencyEstimator()
        for (period in listOf(750, 1000)) {
            estimator.tap(-500)
            estimator.tap(75)
            listOf(0, 1, 2, 4, 5, 6, 8, 9, 10).forEachIndexed { index, beat ->
                val t = beat * period + 300 + listOf(50, 40, 25, -35, 20, -5, 5, -20, 35)[index]
                estimator.tap(t)
                if (index == 2) estimator.tap(t + 210)
                if (index == 4) estimator.tap(t + 30)
            }
        }
        assertEquals(300, estimator.estimate?.offsetMs)
    }

    @Test fun earlyTapsAroundZeroRetainTheirSign() {
        val estimator = LatencyEstimator()
        for (period in listOf(750, 1000)) {
            repeat(9) { estimator.tap(it * period + if (it % 2 == 0) -40 else 40) }
        }
        assertEquals(0, estimator.estimate?.offsetMs)
    }

    @Test fun notEnoughStableBeatsAndDoubleTimeDoNotPass() {
        val estimator = LatencyEstimator()
        repeat(8) { estimator.tap(it * 750) }
        assertEquals(1, estimator.round)
        assertNull(estimator.estimate)
        val fast = LatencyEstimator()
        repeat(30) { fast.tap(it * 375) }
        assertEquals(1, fast.round)
    }

    @Test fun conflictingRoundsDoNotGuess() {
        val estimator = LatencyEstimator()
        estimator.series(300)
        estimator.series(425)
        assertTrue(estimator.complete)
        assertNull(estimator.estimate)
    }
}
