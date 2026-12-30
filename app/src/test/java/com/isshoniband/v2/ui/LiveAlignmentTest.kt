package com.isshoniband.v2.ui

import com.isshoniband.v2.audio.ClickCursor
import com.isshoniband.v2.analysis.BarHint
import com.isshoniband.v2.sync.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.floor
import org.junit.Assert.*
import org.junit.Test

class LiveAlignmentTest {
    private val samples = TempoSamples.four + listOf(Grid(bpm = 172), Grid().withAutoTempo(18190))

    @Test fun tapKeepsTheCurrentMeasureEvenWithAFileStartingMidBar() {
        for (s in samples) for (meter in 1..12) for (rate in listOf(.963, 1.0, 1.045)) {
            val g = s.copy(anchorUs = 712345, beatsPerBar = meter, previewBeat = meter, previewRate = rate)
            val mark = PreviewMark(g, 9, meter)
            val k = (33 - 9L) * meter - (meter - 1)
            val boundary = floor(g.beatTimeUs(k)).toLong()
            assertEquals(32, mark.tap(boundary - 1).bar)
            assertEquals(ScorePoint(boundary, 33, meter), mark.tap(boundary))
            val heard = (g.beatTimeUs(k) + .68 * g.beatUs).toLong()
            val tapped = mark.tap(heard)
            assertEquals(ScorePoint(heard, 33, meter), tapped)
            val next = g.copy(anchorUs = heard, previewBeat = 1)
            assertEquals(34, PreviewMark(next, 33, 1).tap(floor(next.beatTimeUs(meter.toLong())).toLong()).bar)
            assertEquals(s.tempoLabel, next.tempoLabel)
        }
    }

    @Test fun silentOrLiveMarkRetainsTheSelectedBeatWithoutChangingTheRoom() {
        val at = 9_307_000L
        for (g in samples) for (meter in 1..12) {
            val wanted = minOf(3, meter)
            val local = g.copy(anchorUs = at, beatsPerBar = meter, previewBeat = wanted)
            val point = PreviewMark(local, 6, wanted).tap(at)
            assertEquals(ScorePoint(at, 6, wanted), point)
            assertEquals(at.toDouble(), point.timing(local).at(point.scoreUs(local).toDouble()), .0001)
            val moved = point.copy(bar = 9, beat = 1)
            assertEquals(at, moved.fileUs)
            assertEquals(0L, g.anchorUs)
            assertEquals(g.effectiveBpm, local.effectiveBpm, 0.0)
        }
    }

    @Test fun repeatedAccentsOnlyOfferUnambiguousSameTempoChoices() {
        for (sample in samples) {
            val bpm = sample.tempoCenti()
            val hit = BarHint(bpm, 9000)
            assertEquals(3, suggestedMeter(mapOf(3 to hit, 4 to BarHint(bpm + 1, 2000)), bpm))
            assertNull(suggestedMeter(mapOf(3 to hit, 6 to hit), bpm))
            assertNull(suggestedMeter(mapOf(3 to hit), bpm + 1))
            assertNull(suggestedMeter(emptyMap(), bpm))
        }
    }

    @Test fun retimeKeepsClockCursorAndMediaEntryAtAllOutputDelays() {
        for (s in samples) for (delay in listOf(0, 300, 600, 2500)) {
            val g = s.copy(anchorUs = 2_330_000, countInBars = 2, active = false, countOnly = true)
            val p = previewPlan(g).fromCursor(3_000_000).copy(epoch = 12, startAtHostUs = 8_500_000L + delay * 1000)
            val now = p.startAtHostUs + 32_100_000.0
            val heard = p.timelineAtHostUs(now).toLong()
            val moved = p.regrid(g.copy(anchorUs = heard), true)
            val fine = moved.regrid(g.copy(anchorUs = heard + 41_000), false)
            for (v in listOf(moved, fine)) {
                assertEquals(p.copy(grid = v.grid, clicksFromUs = v.clicksFromUs), v)
                assertEquals(p.timelineAtHostUs(now + 89123), v.timelineAtHostUs(now + 89123), 0.0)
                assertEquals(g.tempoLabel, v.grid.tempoLabel)
                assertEquals(0, v.grid.totalCountInBeats)
                assertFalse(Json.encodeToString(v).contains("previewStrike"))
                assertTrue(v.clickAllowed(v.grid.beatTimeUs(0)))
                assertFalse(v.clickAllowed(v.grid.beatTimeUs(-1)))
            }
            assertTrue(g.countOnly)
            assertFalse(g.active)
        }
    }

    @Test fun tapInMiddleOfABeatResetsAccentWithoutReplayingPreviousClick() {
        for (g in samples) {
            val cursor = ClickCursor()
            val before = previewPlan(g)
            val t = (g.beatUs * 4.64).toLong()
            val after = before.regrid(g.copy(anchorUs = t), true)
            val hits = mutableListOf<Long>()
            cursor.render(before, 0, true, g.beatTimeUs(4), g.beatTimeUs(4) + 5000, false) { _, _ -> }
            for (i in 0..(g.beatUs * 4.3 / 5000).toInt()) {
                val at = t + 15000.0 + i * 5000
                cursor.render(after, 0, false, at, at + 5000, false) { k, _ -> hits.add(k) }
            }
            assertEquals((0L..4L).toList(), hits)
            assertTrue(after.grid.isDownbeat(hits.first()))
        }
    }

    @Test fun repeatedTweaksAndBufferedTapsDoNotProduceFlams() {
        for (g in samples) for (lead in listOf(0, 20, 120, 300, 600, 2500)) {
            val cursor = ClickCursor()
            var plan = previewPlan(g)
            val hits = mutableListOf<Double>()
            for (i in 0..2500) {
                val at = i * 5000.0
                if (i == 540 || i == 931 || i == 1543)
                    plan = plan.regrid(g.copy(anchorUs = at.toLong() - lead * 1000L), true)
                if (i in 600..800 && i % 10 == 0)
                    plan = plan.regrid(plan.grid.copy(anchorUs = plan.grid.anchorUs + 10_000), false)
                cursor.render(plan, 0, i == 0, at, at + 5000, false) { _, bt -> hits.add(maxOf(at, bt)) }
            }
            assertTrue(hits.size >= 4)
            assertTrue(hits.zipWithNext().all { (a,b) -> b - a >= g.beatUs * .47 })
        }
    }

    @Test fun chorusAnchorDoesNotMuteTheVerseOrCreateAPreRoll() {
        for (sample in samples) {
            val grid = sample.copy(anchorUs = 300_000_000, previewBeat = 3, countInBars = 2)
            val preview = previewPlan(grid, 33).fromCursor(0)
            assertFalse(preview.clickAllowed(grid.beatTimeUs(-131)))
            assertTrue(preview.clickAllowed(grid.beatTimeUs(-130)))
            assertTrue(preview.clickAllowed(grid.beatTimeUs(-2)))
            assertTrue(grid.isDownbeat(-2))
            assertEquals(0, preview.grid.totalCountInBeats)
        }
    }

    @Test fun fineAdjustmentsRetainMicrosecondsAndRespectBothFileBounds() {
        val original = 2_330_487L
        var us = original
        for (step in listOf(50, -10, 1)) us = fineShiftUs(us, step, 9_000_000, false)
        assertEquals(original + 41_000, us)
        assertEquals(0, fineShiftUs(300, -1, 100000, true))
        assertEquals(-30_000_000, fineShiftUs(-29_999_900, -1, 100000, false))
        assertEquals(99999, fineShiftUs(99800, 1, 100000, false))
    }
}
