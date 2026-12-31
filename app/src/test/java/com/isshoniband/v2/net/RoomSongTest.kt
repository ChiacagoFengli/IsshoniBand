package com.isshoniband.v2.net

import com.isshoniband.v2.audio.WaveCache
import com.isshoniband.v2.prefs.*
import com.isshoniband.v2.sync.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RoomSongTest {
    private val root = Files.createTempDirectory("band-share").toFile()
    private val waves = WaveCache(File(root, "waves"))
    private val target = File(root, "tracks")
    private val server = FileServer()
    private val sender = listOf(File(root, "鼓.mp4").apply { writeBytes(ByteArray(320000) { (it % 179).toByte() }) },
        File(root, "吉他.flac").apply { writeText("audio") })

    @org.junit.After fun close() {
        server.withdraw()
        root.deleteRecursively()
    }

    private fun publish(song: Boolean = false): ShareListing {
        val id = UUID.randomUUID().toString()
        val port = server.publish(FileServer.Offer(id, sender, song))
        val data = SongPackage(1, TrackPreset("测试"), sender.map { file ->
            PackedTrack(file.name, file.length(), ScorePoint(230000, 9), 18190, true, waves.identify(file))
        }, 1)
        return ShareListing(if (song) "host" else "c2", "成员", "127.0.0.1", port, id, song, data)
    }
    private fun request(item: ShareListing, command: String, index: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        Socket("127.0.0.1", item.port).use { link ->
            link.soTimeout = 2500
            transferOffer(link, command, sender[index].length(), out, { true }) {}
        }
        return out.toByteArray()
    }

    @Test fun protocolOnlyRequestsAndRevocationDoesNotDeleteOriginals() {
        val a = publish(true)
        val b = publish()
        assertEquals(a.port, b.port)
        assertArrayEquals(sender[0].readBytes(), request(a, a.request(0)))
        assertArrayEquals(sender[1].readBytes(), request(b, b.request(1), 1))
        assertEquals("GET/13 ${b.token}/1", b.request(1))
        assertEquals("SONG/13 ${a.token}/0", a.request(0))
        for (bad in listOf("GET/11/3.5.0 ${b.token}/0", "GET/12/3.5.1 ${b.token}/0",
            "GET/10 ${b.token}/0", "GET/12 ${b.token}/0",
            b.request(0) + "/0", b.request(7), b.request(-1), FILE_REQUEST + sender[0].name,
            b.request(0).replace("GET/", "SONG/"))) {
            assertTrue(bad, runCatching { request(b, bad) }.isFailure)
        }
        server.withdraw(false)
        assertTrue(runCatching { request(b, b.request(0)) }.isFailure)
        assertArrayEquals(sender[0].readBytes(), request(a, a.request(0)))
        val c = publish(true)
        assertTrue(runCatching { request(a, a.request(0)) }.isFailure)
        assertArrayEquals(sender[0].readBytes(), request(c, c.request(0)))
        server.withdraw()
        assertTrue(sender.all { it.isFile && it.length() > 0 })
    }

    @Test fun memberListingSubsetAndOriginalSpeedSurviveSerialization() {
        val item = publish()
        val msg = item.message("current")
        val round = Json.decodeFromString(Msg.serializer(), Json.encodeToString(Msg.serializer(), msg))
        assertEquals(item, round.share?.validated())
        val one = item.subset(listOf(1))
        assertEquals(0, one.chosen)
        assertEquals(18190, one.tracks.single().sourceCenti)
        assertNull(item.subset(listOf(0)).chosen)
        assertTrue(item.subset(emptyList()).tracks.isEmpty())
        assertTrue(runCatching { item.subset(listOf(1, 1)) }.isFailure)
        assertNull(item.copy(song = true).validated())
        assertNull(item.copy(token = "bad").validated())
        assertNull(item.copy(data = item.data.copy(tracks = listOf(item.data.tracks.first().copy(name = "../x")))).validated())
        val song = publish(true)
        val all = listOf(song, item)
        assertEquals(listOf(song), all.replacing(item.owner, false, null))
        val existing = SongLibrary(listOf(TrackPreset("旧曲")), SongFiles(presets = mapOf("x" to "旧曲")))
        val (next, name) = existing.restore(one, listOf("x"))
        assertEquals(setOf("旧曲", name), next.files.owners("x"))
        assertEquals(18190, next.files.grids.getValue("x").tempoCenti())
    }

    @Test fun interruptedBatchRollsBackRetryReusesContentAndDoesNotTrustName() {
        val item = publish()
        target.mkdirs()
        val unrelated = File(target, sender[0].name).apply { writeText("keep") }
        val client = IncomingParts(target, waves)
        val indices = listOf(0, 1)
        try {
            val result = runCatching {
                client.fetch(item, item.address, indices, { _, _ -> true }, { true }, {}) { order, percent ->
                    if (order == 0 && percent > 0) { server.interrupt(); client.cancel() }
                }
            }
            assertTrue(result.isFailure)
        } finally { client.discard() }
        assertEquals(listOf(unrelated), target.listFiles()!!.toList())
        val edited = item.copy(data = item.data.copy(tracks = item.data.tracks.map { it.copy(sha256 = "0".repeat(64)) }))
        val bad = IncomingParts(target, waves)
        try {
            assertTrue(runCatching { bad.fetch(edited, item.address, indices, { _, _ -> true }, { true }, {}) { _, _ -> } }.isFailure)
        } finally { bad.discard() }
        val next = IncomingParts(target, waves)
        val saved = try {
            next.fetch(item, item.address, indices, { _, _ -> true }, { true }, {}) { _, _ -> }
            next.commit(item.data, { true }) { _, added -> assertEquals(2, added.size) }
        } finally { next.discard() }
        assertTrue(saved.first() != unrelated)
        assertEquals("keep", unrelated.readText())
        assertArrayEquals(sender[0].readBytes(), saved[0].readBytes())
        server.withdraw()
        val reused = IncomingParts(target, waves)
        try {
            reused.fetch(item, item.address, indices, { _, _ -> true }, { true }, {}) { _, _ -> }
            assertEquals(saved, reused.commit(item.data, { true }) { _, added -> assertTrue(added.isEmpty()) })
        } finally { reused.discard() }
        assertFalse(target.listFiles()!!.any { it.name.endsWith(".part") })
    }

    @Test fun rollbackAllIfCommitFails() {
        val item = publish(true)
        val batch = IncomingParts(target, waves)
        try {
            batch.fetch(item, item.address, listOf(0,1), { _, _ -> true }, { true }, {}) { _, _ -> }
            assertTrue(runCatching { batch.commit(item.data, { true }) { _, _ -> error("cancelled") } }.isFailure)
        } finally { batch.discard() }
        assertTrue(target.listFiles()!!.isEmpty())
        assertTrue(sender.all { it.isFile })
    }

    @Test fun voiceOnlyShareAndTrackSelectionAreIsolated() {
        val src = File(root,"outgoing/tracks").apply { mkdirs() }
        val pcm = byteArrayOf(4,5,6,7)
        val cue = com.isshoniband.v2.audio.storeVoice(src,Cue(SongBookmark("q",1)),pcm)
        val lane = CueLane("a","A",cues=listOf(cue))
        val token = UUID.randomUUID().toString()
        val port = server.publish(FileServer.Offer(token, listOf(src.voice(cue.audio))))
        val pkg = SongPackage(2,TrackPreset("personal",lanes=listOf(lane)),emptyList())
        val offer = ShareListing("c3","member","127.0.0.1",port,token,false,pkg)
        val fetcher = IncomingParts(target,waves)
        fetcher.fetch(offer,offer.address,emptyList(),{_,_->false},{true}) { _,_-> }
        fetcher.commit(pkg,{true}) { files,_ -> assertTrue(files.isEmpty()) }
        fetcher.discard()
        assertArrayEquals(pcm,target.voice(cue.audio).readBytes())
        val a = publish(true)
        val linked = a.copy(data = a.data.copy(format=2, song=a.data.song.copy(lanes=listOf(
            lane.copy(media=sender[0].name),lane.copy(id="b",media=sender[1].name)))))
        val selection = linked.subset(listOf(1))
        assertEquals(listOf("b"),selection.song.lanes.map { it.id })
        val db = SongLibrary().restore(selection,listOf("copy.flac")).first
        assertEquals("copy.flac",db.tracks.single().lanes.single().media)
        val duplicate = db.duplicateOrRename("测试","B",false)
        assertEquals(setOf(cue.audio),duplicate.without("测试").audioKeys())
        assertTrue(duplicate.without("测试").without("B").audioKeys().isEmpty())
    }
}
