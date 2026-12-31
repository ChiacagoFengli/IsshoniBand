package com.isshoniband.v2.sync

import com.isshoniband.v2.audio.*
import com.isshoniband.v2.prefs.*
import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.nio.file.Files
import kotlin.math.*

class Cue358Test {
    private val mark = SongBookmark("voice",0,bar=1,beat=1)
    private fun tempo(centi: Int, ramp: Int = 0) = SongBookmark("t",0,bar=1,beat=3,tempoChange=centi,rampBeats=ramp)
    private val orig = Grid(120)
    private val take = CueTake.record(orig, 0.0, 2_000_000)
    private val changes = listOf(Grid(150),orig.withArrangement(listOf(tempo(18000))),
        orig.withArrangement(listOf(tempo(18000,2))))

    @Test fun spokenCountAcrossAnImmediateChangeOrRamp() {
        for (g in changes + TempoSamples.four) {
            val warp = CueWarp(g,0,take)
            for (k in 0L..3L) assertEquals(k * 500_000.0, warp.originalUs(g.beatTimeUs(k)), .001)
        }
        assertEquals(1_200_000.0,changes[0].beatTimeUs(3),.0001)
        assertEquals(1_333_333.333,changes[1].beatTimeUs(3),.001)
        assertEquals(1_446_287.103,changes[2].beatTimeUs(3),.001)
    }

    @Test fun recordedRampIsNotDoubledAndKeepsSubBeatAndOffsetWhenEdited() {
        for (base in TempoSamples.four) {
            val g = base.withArrangement(listOf(tempo(17634,4),
                SongBookmark("t2",0,bar=2,beat=2,tempoChange=9013,rampBeats=3)))
            val start = g.durationToBeat(2.32)
            val (anchor, phase) = CueMoment(g,start,true,1.0).markAt(mark)
            val cue = Cue(anchor,offsetMs=-110,phase=phase, take=CueTake.record(g,start,10_000_000))
            assertEquals(start-110_000,cue.time(g)!!.toDouble(),1.1)
            val warp = CueWarp(g,cue.anchor(g),cue.take!!)
            for (ms in 0..9_900 step 113) assertEquals(ms * 1000.0, warp.originalUs(ms * 1000.0), 10.0)
            assertEquals(2.32 * 500000 - 110000, cue.time(orig)!!.toDouble(),1.1)
            assertEquals(1, CueTake.record(base,1.0,15_000_000).speeds.size)
        }
    }

    @Test fun packageRoundtripAndRealMixerReadsFourPulsesAtNewTempoWithoutRewritingTheSource() {
        val tmp = Files.createTempDirectory("cue358").toFile()
        try {
            val src = File(tmp,"src/tracks").apply { mkdirs() }
            val dst = File(tmp,"dst/tracks").apply { mkdirs() }
            val data = ByteArray(64_000)
            for (k in 0..3) for (i in 0..63) data[k*16000+i*2+1] = 64
            val cue = storeVoice(src,Cue(mark,"数拍",offsetMs=37,take=take),data)
            val lane = CueLane("keys","键盘",cues=listOf(cue))
            val pkg = SongPackage(2,TrackPreset("demo",lanes=listOf(lane)),emptyList())
            val out = ByteArrayOutputStream()
            SongArchive.write(out,pkg,emptyList(),directory=src)
            val copy = SongArchive.restore(out.toByteArray().inputStream(),dst,{}) { p,_ -> p }
            assertEquals(pkg,copy)
            for (g in changes + TempoSamples.four) {
                val sheet = CueSheet.read(dst,copy.song.lanes,g)
                val peaks = mutableListOf<Double>()
                var high = false
                val buf = FloatArray(480)
                val plan = PlanMath.planPlay(0,g,0,0)
                val cursor = CueCursor()
                for (block in 0..ceil((g.beatTimeUs(3)+100000)/5000.0).toInt()) {
                    buf.fill(0f)
                    cursor.mix(sheet,buf,0,240,plan,0,null,TrackTiming(),5000.0*block,1e6/48000)
                    for (i in 0..239) {
                        val on = buf[i*2] > .12f
                        if (on && !high) peaks.add(5000.0*block + i*1e6/48000)
                        high = on
                    }
                }
                assertEquals("BPM=${g.tempoLabel} $peaks",4,peaks.size)
                peaks.forEachIndexed { k,us ->
                    // 16 kHz 原声以线性插值采样。慢放时上升沿位于前一个原始采样间隔内。
                    val sample = (1e6 / 16000) * orig.effectiveBpm / g.speedAt(k - 1L)
                    assertEquals("BPM=${g.tempoLabel} beat=$k", g.beatTimeUs(k.toLong()) + 37_000,us,
                        max(100.0, sample + 1e6/48000))
                }
            }
            assertArrayEquals(data,dst.voice(cue.audio).readBytes())
            assertTrue(runCatching { listOf(lane.copy(cues=listOf(cue.copy(
                take=CueTake(.1,listOf(CueTempo(0,0.0))))))).validateLanes(emptySet()) }.isFailure)
        } finally { tmp.deleteRecursively() }
    }

    @Test fun micStartsAtTheAudiblePositionInAllModesAndKeepsTheFractionalBeat() {
        for (grid in TempoSamples.four) {
            val strict = TrackTiming(fileUs = 1_000_000L)
            val at = grid.beatUs * 14.37
            val now = 2_000_000.0 + at
            val room = PlanMath.planPlay(0, grid, 2_000_000L, 1)
            val beat = VideoAudio(room, strict.copy(fileUs = strict.fileUs + grid.beatUs.toLong()))
            val free = VideoAudio(RoomPlan(grid = grid, state = PlanState.PAUSED, positionUs = 2_345_678L), null)
            val paused = room.copy(state = PlanState.PAUSED, positionUs = 9_000_000L)
            fun check(p: RoomPlan, video: VideoAudio?, expected: Double) {
                val stamp = cueMoment(p, video, strict, 7_000_000.0, now)
                val cue = stamp.personalCue("press")
                assertEquals(expected, stamp.position, .001)
                assertEquals(expected, cue.anchor(grid).toDouble(), 1.01)
                assertTrue(cue.mark.followsGrid)
                assertFalse(cue.mark.structural)
            }
            check(room, null, at)
            check(room, beat, at + grid.beatUs.toLong())
            check(room, free, 1_345_678.0)
            check(paused, free, 1_345_678.0)
            check(paused, null, 9_000_000.0)
        }
    }

    @Test fun quickVoiceOnlyAppendsToTheActiveMediaOrAnEmptyPersonalLane() {
        val a = Cue(SongBookmark("one", 730), text = "提示")
        val b = Cue(SongBookmark("two", 1000), text = "继续")
        val muted = CueLane("off","关闭的轨道","keys.mp4",false)
        val other = CueLane("other","鼓","drums.flac")
        val original = listOf(muted, other)
        val first = original.withPersonalCue("keys.mp4", a)
        assertEquals(original, first.take(2))
        assertEquals("keys.mp4",first.last().media)
        assertTrue(first.last().enabled)
        val next = first.withPersonalCue("keys.mp4", b)
        assertEquals(3,next.size)
        assertEquals(listOf(a,b),next.last().cues)
        assertEquals(listOf(a),first.last().cues)
        val silent = next.withPersonalCue("", a).withPersonalCue("", b)
        assertEquals(next,silent.take(3))
        assertEquals("",silent.last().media)
        assertEquals(4,silent.size)
        assertEquals(listOf(a,b),silent.last().cues)
        silent.validateLanes(setOf("keys.mp4", "drums.flac"))
    }

    @Test fun bothPersonalTracksAndTextUseTheVideoEvenWithPausedRoomAndMutedMainTrack() {
        val room = RoomPlan(grid=orig,state=PlanState.PAUSED,positionUs=9_000_000)
        val strict = TrackTiming(1_000_000)
        val free = IndependentVideo.detach(room,0.0,strict,20_000_000,orig,null)
            .seek(2_000_000,true,400_000)
        assertTrue(free.audio.cuePlaying(room))
        assertEquals(1_100_000.0,cueMoment(room,free.audio,strict,500_000.0,0.0).position,.01)
        assertFalse(free.seek(2_100_000).audio.cuePlaying(room.copy(state=PlanState.PLAYING)))
        assertEquals(9_000_000.0,cueMoment(room,null,strict,500_000.0,0.0).position,.01)
        val tmp = Files.createTempDirectory("free358").toFile()
        try {
            val dir = File(tmp,"tracks").apply { mkdirs() }
            val cue = storeVoice(dir,Cue(SongBookmark("a",1100)),ByteArray(6400) { 44 })
            val sheet = CueSheet.read(dir,listOf(CueLane("l","a",cues=listOf(cue))),orig)
            val cursor = CueCursor()
            fun heard(v:IndependentVideo,fileUs:Double):Boolean {
                val buf = FloatArray(80)
                cursor.mix(sheet,buf,0,40,v.plan,0,v.audio,strict,fileUs,1e6/48000)
                return buf.any { it != 0f }
            }
            assertTrue(heard(free,2_100_000.0))
            val paused = free.toggle(550_000,0)
            assertFalse(heard(paused,2_150_000.0))
            assertTrue(heard(paused.toggle(950_000,0),2_150_000.0))
            assertFalse(heard(free.seek(2_150_000,true),2_150_000.0))
            val back = free.seek(1_990_000,true)
            assertFalse(heard(back,1_990_000.0))
            assertTrue(heard(back,2_100_000.0))
            assertFalse(heard(back.seek(2_100_000),2_100_000.0))
        } finally { tmp.deleteRecursively() }
    }

    @Test fun skipDoesNotPlayHalfACueAndRewindAllowsANewPass() {
        val room = PlanMath.planPlay(0,orig,0,1)
        val strict = TrackTiming()
        val local = IndependentVideo.detach(room,1e6,strict,20_000_000L,orig,null)
        val ahead = local.rescue(BackStep.BEAT,true,1_000_000,room,0.0)!!.audio
        val gate = CueGate()
        assertEquals(0L,gate.at(room,0,null,strict,995000.0,1e6))
        assertEquals(1_500_000L,gate.at(room,0,ahead,strict,1.5e6,1.505e6))
        assertEquals(1_505_000L,gate.at(room,0,null,strict,1.005e6,1.010e6))
        assertEquals(1_505_000L,gate.at(room,0,null,strict,1.500e6,1.505e6))
        val back = local.rescue(BackStep.BEAT,false,1_505_000,room,0.0)!!.audio
        assertEquals(1_005_000L,gate.at(room,0,back,strict,1.005e6,1.010e6))
        assertEquals(0L,gate.at(PlanMath.planPlay(0,orig,0,3),0,null,strict,0.0,5e3))
    }
}
