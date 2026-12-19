package com.isshoniband.v2.audio

import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.PlanMath
import com.isshoniband.v2.sync.PracticeLoop
import com.isshoniband.v2.sync.TempoSamples
import com.isshoniband.v2.sync.startLeadUs
import com.isshoniband.v2.sync.outputLeadMs
import com.isshoniband.v2.sync.BeatsPerBarRange
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderTimingTest {
    @Test fun leadCoversBufferedAudioAndReproducesPreviousMissingClick() {
        val lag = 300
        val pending = 350
        for (tempo in listOf(Grid(bpm = 172), Grid(bpm = 182)) + TempoSamples.four) {
            val grid = tempo.copy(countInBars = 2)
            fun firstTicks(lead: Long): List<Long> {
                val plan = PlanMath.planPlay(0, grid, lead, 1)
                val cursor = ClickCursor()
                val beats = mutableListOf<Long>()
                var host = (pending + lag) * 1000.0
                var start = true
                while (host < lead + grid.countInUs) {
                    val t0 = plan.timelineAtHostUs(host)
                    cursor.render(plan, 0, start, t0, t0 + 5000.0, true) { k, _ -> beats.add(k) }
                    host += 5000
                    start = false
                }
                return beats
            }
            // 3.4.5 仅考虑补偿值，第一块晚 50 ms，越过 20 ms 补响窗。
            assertEquals((-7L..-1L).toList(), firstTicks(600_000L))
            val device = outputLeadMs(lag, true, -300, pending)
            assertEquals(850_000L, startLeadUs(device, 0))
            assertEquals((-8L..-1L).toList(), firstTicks(startLeadUs(device, 0)))
            assertEquals((-8L..-1L).toList(), firstTicks(startLeadUs(350, device)))
        }
    }

    @Test fun countInMatrixIncludesIntegerAndFractionalTemposForEveryBarLength() {
        val seed = TempoSamples.seed xor 346L
        val random = Random(seed)
        val tempos = (TempoSamples.four + listOf(172, 182, 181, 30, 60, 90, 120, 150, 240, 300, 325)
            .map { Grid(bpm = it) } + listOf(3001, 5994, 11973, 18190, 29997, 32499).map { Grid().withAutoTempo(it) } +
            List(12) { Grid(bpm = random.nextInt(30, 326)) } +
            List(12) { Grid().withAutoTempo(random.nextInt(30, 325) * 100 + random.nextInt(1, 100)) })
            .distinctBy { it.effectiveBpm }
        var cases = 0
        val clock = RenderClock()
        val cursor = ClickCursor()
        var timeNs = 0L
        for (tempo in tempos) for (count in BeatsPerBarRange) for (rate in listOf(44100, 48000)) {
            val grid = tempo.copy(countInBars = 2, beatsPerBar = count)
            val total = count * 2
            val dt = (rate / 200) * 1e6 / rate
            val expect = (-total.toLong()..-1L).toList()
            val lag = listOf(0, 100, 300, 600, 900, 2500).random(random)
            val pending = random.nextInt(50, 751)
            val lead = startLeadUs(350, outputLeadMs(lag, true, -300, maxOf(350, pending)))
            val first = PlanMath.planPlay(0, grid, lead, 1)
            repeat(2) { replay ->
                val plan = if (replay == 0) first else PlanMath.planPlay(PlanMath.planStop(first, 2).positionUs, grid, lead, 3)
                val got = mutableListOf<Long>()
                val hits = mutableListOf<Long>()
                var start = (lag + pending) * 1000.0 + random.nextInt(0, 80_000)
                val stepAt = lead - random.nextInt(0, 12_000)
                val jump = random.nextInt(25_000, 100_000)
                var i = 0
                while (start < lead + grid.countInUs + 200_000L) {
                    val shift = when {
                        start < stepAt -> 0
                        start < stepAt + 110_000 -> jump
                        start < stepAt + 220_000 -> -jump / 2
                        else -> 0
                    }
                    timeNs += (dt * 1000).roundToInt()
                    val estimate = start + shift + random.nextInt(-900, 901)
                    val host = clock.blockStart(plan, estimate, dt, timeNs)
                    val t = plan.timelineAtHostUs(host)
                    cursor.render(plan, 0, i == 0, t, t + dt, true) { k, _ ->
                        got.add(k)
                        if (grid.isDownbeat(k)) hits.add(k)
                    }
                    i++
                    start += dt
                }
                val label = "seed=$seed bpm=${grid.tempoLabel} count=$count rate=$rate rewind=$replay"
                assertEquals(label, expect, got)
                assertEquals(label, if (count == 1) emptyList() else listOf(-total.toLong(), -count.toLong()), hits)
                cases++
            }
        }
        println("COUNT_IN seed=$seed cases=$cases tempos=${tempos.size} BPM=" + tempos.joinToString { it.tempoLabel })
    }

    @Test fun twoBarsSurviveForwardAndBackwardTimestampStepsAndRewind() {
        val clock = RenderClock()
        val cursor = ClickCursor()
        var epoch = 0L
        for (tempo in TempoSamples.four + listOf(Grid(bpm = 172), Grid(bpm = 182))) {
            val grid = tempo.copy(countInBars = 2, beatsPerBar = 4)
            for (rate in listOf(44100, 48000)) {
                val block = (rate / 200) * 1e6 / rate
                repeat(2) {
                    val plan = PlanMath.planPlay(0, grid, 1_000_000L, ++epoch)
                    val first = plan.hostUsAtTimeline(grid.beatTimeUs(-8))
                    val emitted = mutableListOf<Long>()
                    var i = -20
                    // 上一块尾距首拍 1ms。原始硬件时钟一次跳过首拍，再向后校时。
                    while (i * block < grid.countInUs + 100_000) {
                        val shift = when {
                            i < 0 -> 0.0
                            i < 15 -> 65_000.0
                            i < 42 -> -30_000.0
                            else -> 0.0
                        }
                        val estimate = first - 1000 + i * block + shift
                        val start = clock.blockStart(plan, estimate, block, (i + 20) * 5_000_000L)
                        val t0 = plan.timelineAtHostUs(start)
                        cursor.render(plan, 0, i == -20, t0, t0 + block, true) { k, _ -> emitted.add(k) }
                        i++
                    }
                    assertEquals((-8L..-1L).toList(), emitted)
                }
            }
        }
    }

    @Test fun loopCorrectionCannotRollBackAcrossBOrDoubleTrigger() {
        val grid = Grid(bpm = 182, countInBars = 2)
        val plan = PlanMath.loopPlay(grid, PracticeLoop("a", "b", 0, 3_000_000), 0, 1)
        val clock = RenderClock()
        val cursor = ClickCursor()
        for (turn in 1L..3L) {
            val boundary = plan.hostUsAtTimeline(plan.turnStart(turn).toDouble(), turn)
            val now = turn * 6_000_000_000L
            clock.blockStart(plan, boundary - 4_000, 5_000.0, now)
            val next = clock.blockStart(plan, boundary - 50_000, 5_000.0, now + 5_000_000L)
            assertEquals(turn, plan.turnAt(next))
            val start = plan.timelineAtHostUs(next)
            var events = 0
            repeat(2) { pass ->
                cursor.render(plan, turn, pass == 0, start, start + 5_000, true) { k, _ ->
                    assertEquals(-8L, k)
                    events++
                }
            }
            assertEquals(1, events)
        }
    }

    @Test fun joiningLateSkipsHistoryAndOutputRestartResetsTheClock() {
        val plan = PlanMath.planPlay(0, Grid(bpm = 172, countInBars = 2), 0, 1)
        val clock = RenderClock()
        clock.blockStart(plan, 0.0, 5000.0, 0L)
        clock.reset()
        val late = clock.blockStart(plan, 90_000.0, 5000.0, 1L)
        assertEquals(90_000.0, late, 0.0)
        val start = plan.timelineAtHostUs(late)
        ClickCursor().render(plan, 0, true, start, start + 5000, true) { _, _ -> error("历史拍被补响") }
        assertEquals(1e6, clock.blockStart(plan, 1e6, 5000.0, 1_000_000_000L), 0.0)
    }

    @Test fun queueEstimateIncludesColdStartAndDoesNotShrinkBetweenReplays() {
        val cold = initialQueueMs(3840, 48000)
        assertTrue(cold >= 350)
        assertTrue(initialQueueMs(24000, 48000) >= 650)
        val peak = queuePeakMs(cold, 453_000.0)
        assertEquals(500, peak)
        assertEquals(peak, queuePeakMs(peak, 84_000.0))
    }
}
