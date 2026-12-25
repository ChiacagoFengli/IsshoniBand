package com.isshoniband.v2.transfer

import com.isshoniband.v2.net.APP_VERSION
import com.isshoniband.v2.net.PROTOCOL_VERSION
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

class FilePipeTest {
    @get:Rule val temp = TemporaryFolder()
    private val box by lazy { Inbox(temp.newFolder("inbox")) }
    private val local = InetAddress.getLoopbackAddress()
    private val silent = Progress { _, _ -> }
    private val target = "isshoni-receiver"
    private fun offer(items: List<FileInfo>) = Offer("小鼓手", items, target, APP_VERSION, PROTOCOL_VERSION)

    private fun <T> connected(receiver: (Socket) -> Receipt?, sender: (Socket) -> T): Pair<T,Receipt?> {
        val pool = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 2, local).use { server ->
                server.soTimeout = 4000
                val reply = pool.submit(Callable { server.accept().use(receiver) })
                val sent = Socket(local, server.localPort).use(sender)
                return sent to reply.get(6, TimeUnit.SECONDS)
            }
        } finally { pool.shutdownNow() }
    }

    private fun document(name: String, bytes: ByteArray) =
        SourceFile(FileInfo(name, bytes.size.toLong())) { bytes.inputStream() }

    @Test fun realBatchKeepsNamesContentAndDuplicatesSeparate() {
        val video = ByteArray(4 * 1024 * 1024 + 17) { it.toByte() }
        val files = listOf(document("排练.ver.2.mp4", video), document("排练.ver.2.mp4", byteArrayOf(8)),
            document("和弦谱.pdf", byteArrayOf(23, 24)), document("重复.mp4", video),
            document("空文件.txt", byteArrayOf()), document("曲目.isshoni.zip", byteArrayOf(1)),
            document("曲目.isshoni.zip", byteArrayOf(42)))
        val (sent, received) = connected({ socket ->
            FilePipe.receive(socket, target, box, { request ->
                assertEquals(files.map { it.info }, request.files)
                assertEquals("小鼓手", request.sender)
                true
            }, silent)
        }) { socket -> FilePipe.send(socket, target, "小鼓手", files, silent) }
        assertEquals(Receipt(7, 1), sent)
        assertEquals(sent, received)
        val reopened = Inbox(File(temp.root, "inbox"))
        val items = reopened.list().associateBy { it.file.name }
        assertEquals(6, items.size)
        assertArrayEquals(video, reopened.content(items.getValue("排练.ver.2.mp4")).readBytes())
        assertArrayEquals(byteArrayOf(8), reopened.content(items.getValue("排练.ver.2 (2).mp4")).readBytes())
        assertFalse(items.getValue("和弦谱.pdf").file.isMedia)
        assertTrue(items.getValue("曲目 (2).isshoni.zip").file.isSong)
        assertEquals(0L, reopened.content(items.getValue("空文件.txt")).length())
        assertTrue(items.values.all { it.sender == "小鼓手" })
        reopened.delete(items.getValue("和弦谱.pdf"))
        assertEquals(5, box.list().size)
        assertTrue(reopened.content(items.getValue("排练.ver.2.mp4")).exists())
    }

    @Test fun declineBusyOrStaleTargetNeverOpensAFile() {
        listOf(false, null, true).forEach { choice ->
            val opened = AtomicBoolean()
            val data = SourceFile(FileInfo("吉他.wav", 100)) { opened.set(true); error("no") }
            val (failure, result) = connected({ socket ->
                FilePipe.receive(socket, if (choice == true) "someone-else" else target, box,
                    { assertNotEquals(true, choice); choice }, silent)
            }) { socket -> runCatching { FilePipe.send(socket, target, "吉他", listOf(data), silent) }.exceptionOrNull() }
            assertNotNull(failure)
            assertNull(result)
            assertFalse(opened.get())
            assertTrue(box.list().isEmpty())
        }
    }

    @Test fun cancelledSecondFileKeepsFirstAndDropsPartial() {
        val data = listOf(document("图.png", byteArrayOf(2,3)),
            SourceFile(FileInfo("缺帧.mp4", 500000)) { ByteArray(65537).inputStream() })
        val (failed, _) = connected({ peer ->
            val incoming = runCatching { FilePipe.receive(peer, target, box, { true }, silent) }
            assertTrue(incoming.isFailure)
            null
        }) { socket -> runCatching { FilePipe.send(socket, target, "键盘", data, silent) }.isFailure }
        assertTrue(failed)
        assertEquals("图.png", box.list().single().file.name)
        assertEquals(1, File(temp.root, "inbox").listFiles()!!.size)
    }

    private fun raw(out: DataOutputStream, offer: Offer) {
        val header = Json.encodeToString(Offer.serializer(), offer).toByteArray()
        out.writeInt(0x49424631)
        out.writeInt(header.size)
        out.write(header)
        out.flush()
    }

    @Test fun invalidDigestOrIncompatibleVersionNeverCommitted() {
        val good = offer(listOf(FileInfo("视频.mp4", 3)))
        for (request in listOf(good, good.copy(protocol = 10), good.copy(version = "3.4.8"),
            good.copy(protocol = 11, version = "3.5.0"), good.copy(version = "3.5.0"),
            good.copy(protocol = 13, version = "3.6.0"))) {
            connected({ peer ->
                val result = runCatching { FilePipe.receive(peer, target, box, { assertEquals(good, it); true }, silent) }
                if (good == request) assertTrue(result.isFailure) else assertNull(result.getOrThrow())
                null
            }) { socket ->
                val out = DataOutputStream(socket.getOutputStream())
                raw(out, request)
                val response = socket.getInputStream().read()
                if (good == request) {
                    assertEquals(1, response)
                    out.write(ByteArray(35))
                    out.flush()
                    assertEquals(9, socket.getInputStream().read())
                } else assertEquals(5, response)
            }
            assertTrue(box.list().isEmpty())
            assertEquals(0, File(temp.root, "inbox").listFiles()!!.size)
        }
    }

    @Test fun compatibleFutureSenderCanAddOptionalMetadata() {
        val bytes = "instrumental".toByteArray()
        val request = offer(listOf(FileInfo("琴.wav", bytes.size.toLong()))).copy(version = "3.6.0")
        val (_, result) = connected({ peer ->
            FilePipe.receive(peer, target, box, { assertEquals(request, it); true }, silent)
        }) { socket ->
            val header = (Json.encodeToString(Offer.serializer(), request).dropLast(1) +
                ""","optionalField":true}""").toByteArray()
            val out = DataOutputStream(socket.getOutputStream())
            out.writeInt(0x49424631)
            out.writeInt(header.size)
            out.write(header)
            out.flush()
            assertEquals(1, socket.getInputStream().read())
            out.write(bytes)
            out.write(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
            out.flush()
            assertEquals(7, socket.getInputStream().read())
        }
        assertEquals(Receipt(1, 0), result)
        assertArrayEquals(bytes, box.content(box.list().single()).readBytes())
    }

    @Test fun namesCountsAndBytesAreBounded() {
        for (bad in listOf("", ".", "..", "../file", "C:\\a", "x\u202Etxt", "音".repeat(100), "x\u0000.mp3")) {
            assertFalse(FileInfo(bad, 1).valid())
        }
        assertTrue(runCatching { offer(emptyList()).checked(target) }.isFailure)
        assertTrue(runCatching { offer(List(33) { FileInfo("x", 0) }).checked(target) }.isFailure)
        assertTrue(runCatching { offer(List(2) { FileInfo("x", MAX_FILE_BYTES) }).checked(target) }.isFailure)
        assertTrue(runCatching { offer(listOf(FileInfo("x", -1))).checked(target) }.isFailure)
    }

    @Test fun importDoesNotOverwriteOrDeleteExistingTrack() {
        val tracks = temp.newFolder("tracks")
        val original = File(tracks, "鼓.flac").apply { writeText("old") }
        fun send() {
            connected({ socket -> FilePipe.receive(socket, target, box, { true }, silent) }) { socket ->
                FilePipe.send(socket, target, "键盘", listOf(document("鼓.flac", "new".toByteArray())), silent)
            }
        }
        send()
        val saved = box.moveToTracks(box.list().single(), tracks, null)
        assertEquals("鼓 (2).flac", saved.name)
        assertEquals("new", saved.readText())
        assertEquals("old", original.readText())
        assertTrue(box.list().isEmpty())
        send()
        assertEquals(saved, box.moveToTracks(box.list().single(), tracks, saved))
        assertEquals(2, tracks.listFiles()!!.size)
        assertTrue(box.list().isEmpty())
    }

    @Test fun restartCleansOnlyUnfinishedTransfers() {
        val stage = box.stage()
        val orphan = File(temp.root, "inbox/pending-${java.util.UUID.randomUUID()}").apply { mkdir() }
        File(orphan, "data").writeText("incomplete")
        val unrelated = File(temp.root, "inbox/photo.txt").apply { writeText("ok") }
        box.recover()
        assertFalse(orphan.exists())
        assertTrue(requireNotNull(stage.parentFile).exists())
        assertTrue(unrelated.exists())
        box.discard(stage)
        assertFalse(requireNotNull(stage.parentFile).exists())
    }
}
