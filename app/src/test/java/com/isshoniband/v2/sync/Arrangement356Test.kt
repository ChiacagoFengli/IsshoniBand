package com.isshoniband.v2.sync

import com.isshoniband.v2.prefs.*
import com.isshoniband.v2.audio.*
import com.isshoniband.v2.ui.previewPlan
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files
import kotlin.random.Random

class Arrangement356Test {
    private fun meter(b:Int,n:Int,once:Boolean = true) =
        SongBookmark("m$b",0,bar=b,beat=1,meterChange=n,oneBar=once)
    private fun speed(b:Int,c:Int,n:Int=0) =
        SongBookmark("t$b",0,bar=b,beat=1,tempoChange=c,rampBeats=n)

    @Test fun changingOnlyBar17PreservesFixedPoints() {
        val g = Grid().withArrangement(listOf(meter(17,3)))
        assertEquals(37500000L,SongBookmark("k",0,bar=20,beat=1).exactUs(g))
        assertEquals(18L,g.barOf(g.beatAt(33500000)))
        assertEquals(1,g.posInBar(g.beatAt(38000000)))
        assertNull(SongBookmark("f",33500).issue(g))
        assertEquals(39000000.0,TrackTiming(1500000).at(37500000.0), 0.0)
        val pair = ScorePoint(0,1,1,SecondPoint(64000000,33,1))
        val two = g.withArrangement(g.changes+meter(25,5))
        assertNull(pair.correctionError(two))
        assertEquals(1.0,pair.timing(two).rate,0.0)
        val preview = previewPlan(g.copy(anchorUs=39000000),20)
        assertEquals(1500000L,preview.clicksFromUs)
        assertEquals(39000000.0,preview.grid.beatTimeUs(0),0.001)
        assertTrue(preview.grid.isDownbeat(-8))
    }

    @Test fun restoreEarlierPersistentMeterAndCountIn() {
        val g = Grid(countInBars=2).withArrangement(listOf(meter(9,3,false),meter(17,2)))
        assertEquals(56L,g.firstOf(17))
        assertEquals(58L,g.firstOf(18))
        assertEquals(3,g.countAt(58))
        assertEquals(26500000L,g.countInStartUs(29000000))
        assertEquals(28000000L,g.stepTarget(29100000, BackStep.BAR,false,true))
        val loop = PracticeLoop("a","b",26500000,30500000)
        val p = PlanMath.loopPlay(g, loop, 500000,5)
        for (turn in listOf(0L,1L,1000L)) {
            val us = p.hostUsAtTimeline(28000000.0,turn)
            assertEquals(2,g.countAt(g.beatAt(p.timelineAtHostUs(us).toLong())))
        }
    }

    @Test fun brokenCoordinatesAreRecoverable() {
        val removed = SongBookmark("four",33500,bar=17,beat=4)
        val tempo = removed.copy(id="tempo",tempoChange=9000)
        val g = Grid().withArrangement(listOf(meter(17,3),tempo))
        assertNotNull(tempo.issue(g))
        assertNull(Cue(removed).time(g))
        assertEquals(33500000L,Cue(removed).time(Grid()))
        assertNotNull(ScorePoint(0,17,4).correctionError(g))
        assertNull(tempo.issue(Grid().withArrangement(listOf(tempo))))
        assertEquals(37900000L,Cue(SongBookmark("x",0,bar=20,beat=1),offsetMs=-100).time(Grid()))
        assertNotNull(Grid().withArrangement(listOf(speed(1,12300),speed(1,9000).copy(id="conflict"))).arrangement!!.errors["t1"])
    }

    @Test fun tempoBoundariesAndRandomRoundTrips() {
        val immediate = Grid().withArrangement(listOf(speed(5,9000)))
        assertEquals(8000000L,immediate.scoreTimeUs(16))
        assertEquals(10666666L,immediate.scoreTimeUs(20))
        val seed = System.nanoTime()
        val r = Random(seed)
        val bpm = (50..260).shuffled(r).take(4).mapIndexed { i,v -> v*100 + if (i < 2) 0 else r.nextInt(1,100) }
        println("seed=$seed, centi=$bpm")
        for (c in bpm) {
            val g = Grid().withAutoTempo(c).withArrangement(listOf(meter(9,3,false),meter(17,2),
                speed(5,32000,19),speed(16,4000,22),speed(50,9000)))
            for (k in -12L..550L) {
                assertEquals("seed=$seed bpm=$c",k,g.beatAt(g.scoreTimeUs(k)))
                assertEquals(k.toDouble(),g.fractionalBeat(g.beatTimeUs(k)),1e-7)
                assertTrue(g.scoreTimeUs(k+1)>g.scoreTimeUs(k))
                if (k >= 0) assertEquals(g.scoreTimeUs(g.firstOf(g.barOf(k))),g.barStartUs(g.scoreTimeUs(k)))
            }
            assertEquals(320.0,g.speedAt(35),1e-9)
            assertEquals(40.0,g.speedAt(80),1e-9)
        }
    }

    @Test fun voicePackageAndMix() {
        val root = Files.createTempDirectory("ib356").toFile()
        try {
            val dir = File(root,"src/tracks").apply { mkdirs() }
            val dst = File(root,"dst/tracks").apply { mkdirs() }
            val data = byteArrayOf(0,64,0,64,0,64,0,64)
            val cue = storeVoice(dir,Cue(SongBookmark("x",100),"come in"), data)
            val lane = CueLane("me","Keys",cues=listOf(cue))
            val pkg = SongPackage(2,TrackPreset("test",lanes=listOf(lane)),emptyList())
            val out = ByteArrayOutputStream()
            SongArchive.write(out,pkg,emptyList(),directory=dir)
            val copy = SongArchive.restore(ByteArrayInputStream(out.toByteArray()), dst, {}) { p,_ -> p }
            assertEquals(pkg,copy)
            val sheet = CueSheet.read(dst,copy.song.lanes,Grid())
            val mix = FloatArray(24)
            sheet.mix(mix,1,8,99875.0,62.5,0L)
            assertEquals(0f,mix[4],0f)
            assertEquals(0.34f,mix[6],0.0001f)
            val skipped = FloatArray(24)
            sheet.mix(skipped,0,8,99875.0,62.5,100001L)
            assertTrue(skipped.all { it == 0f })
            val broken = ByteArrayOutputStream()
            java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { src ->
                java.util.zip.ZipOutputStream(broken).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry(src.nextEntry.name))
                    src.copyTo(zip)
                }
            }
            var committed = false
            assertTrue(runCatching {
                SongArchive.restore(broken.toByteArray().inputStream(), dst, {}) { _,_ -> committed=true }
            }.isFailure)
            assertFalse(committed)
            assertArrayEquals(data,dst.voice(cue.audio).readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun independentAlignmentMapsWholeBeatsAndPreservesOriginalTempo() {
        val g = Grid().withArrangement(listOf(speed(3,17550,20),meter(5,3)))
        val video = Grid(anchorUs = 1500000)
        val map = TrackTiming().following(BeatMapping(video,g,-2))
        for (k in 5L..55L) {
            val t = g.beatTimeUs(k)
            assertEquals(video.beatTimeUs(k-2),map.at(t),0.001)
            assertEquals(t,map.scoreAt(map.at(t).toLong()),2.0)
        }
        assertEquals(1.0,ScorePoint(1500000).timing(g).rate,0.0)
    }

    @Test fun draftRoomPlanAndSnapshotRoundTrip() {
        var library = SongLibrary()
        val book = HostSongBook(library) { db,_ -> library=db }
        val events = listOf(meter(9,3,false),meter(17,2),speed(5,9000,4))
        book.replaceLabels(events,Grid())
        val fresh = HostSongBook(library) { _,_-> }
        val restored = fresh.savedGrid!!
        assertEquals(58L,restored.firstOf(18))
        val plan = PlanMath.planPlay(0,restored,2000000,2)
        val json = kotlinx.serialization.json.Json
        val wire = json.encodeToString(RoomPlan.serializer(),plan)
        val decoded = json.decodeFromString(RoomPlan.serializer(),wire)
        assertEquals(58L,decoded.grid.firstOf(18))
        assertEquals(90.0,decoded.grid.speedAt(22),0.0)
        assertEquals(decoded.grid,decoded.grid.withArrangement(fresh.snapshot.items))
        assertTrue(com.isshoniband.v2.ui.startHint(restored.copy(countInBars=2),restored.scoreTimeUs(58),null).contains("5 拍"))
        book.replaceLabels(emptyList(),restored)
        assertTrue(book.savedGrid!!.changes.isEmpty())
    }
}
