package com.isshoniband.v2.sync

import com.isshoniband.v2.prefs.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class Offset357Test {
    private val a = SongBookmark("a", 0, bar = 3, beat = 2, offsetMs = -150)
    @Test fun shiftSurvivesTempoChangesAndProjections() {
        val seed = System.nanoTime()
        val r = Random(seed)
        val tempos = List(2) { r.nextInt(60,221)*100 } + List(2) { r.nextInt(60,221)*100+r.nextInt(1,100) }
        println("seed=$seed centi=$tempos")
        for (bpm in tempos) {
            val g = Grid(autoBpmCenti = bpm)
            val target = g.scoreTimeUs(9) - 150000L
            val b = a.copy(id = "b",bar = 4,offsetMs = 90)
            val updated = a.resolve(g).resolve(g)
            assertEquals(target, updated.exactUs(g))
            assertEquals(target, updated.fileUs(g))
            assertEquals(target, updated.videoUs(g,g,TrackTiming()))
            val loop = PracticeLoop.between(updated,b,g,0)!!
            assertEquals(target,loop.startUs)
            assertEquals(g.scoreTimeUs(13)+90000L,loop.endUs)
        }
    }

    @Test fun archiveAndLegacy() {
        val song = TrackPreset("demo",bookmarks = listOf(a))
        val bundle = SongPackage(song.formatVersion(),song,emptyList()).checked()
        assertEquals(3,bundle.format)
        assertEquals(a,Json.decodeFromString<SongPackage>(Json.encodeToString(bundle)).checked().song.bookmarks.single())
        assertEquals(0,Json.decodeFromString<SongBookmark>("""{"id":"old","positionMs":1000}""").offsetMs)
        assertFalse(a.copy(meterChange = 3).validOffset)
        assertNotNull(a.copy(bar=1,beat=1).issue(Grid()))
        assertTrue(runCatching { bundle.copy(format=2).checked() }.isFailure)
    }
}
