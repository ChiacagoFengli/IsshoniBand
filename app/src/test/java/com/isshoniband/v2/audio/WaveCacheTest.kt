package com.isshoniband.v2.audio

import com.isshoniband.v2.ui.scanReference
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = File(temp.root, "waveforms")
    private val waves get() = WaveCache(root)
    private val peaks = floatArrayOf(0f, .25f, .5f, 1f)
    private fun digest(data: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(data).joinToString("") { "%02x".format(it) }

    @Test fun headerContainsFullSourceHashAndSeparateFilesShareUntilLastDeletion() {
        val source = temp.newFile("鼓.mp4")
        val payload = ByteArray(300_000) { (it % 199).toByte() }
        val hash = writeHashed(source) { it.write(payload) }
        assertEquals(digest(payload), hash)
        waves.register(source, hash)
        waves.save(source, hash, 40_000L, peaks)
        val built = File(root, "$hash.wave")
        assertTrue(built.readBytes().toString(Charsets.ISO_8859_1).contains(hash))
        val copy = File(temp.root, "副本.mp4")
        source.copyTo(copy)
        assertEquals(hash, waves.identify(copy))
        val renamed = File(temp.root, "改名.mp4")
        val known = waves.known(copy)
        assertTrue(copy.renameTo(renamed))
        waves.renamed(copy, renamed, known)
        assertEquals(hash, waves.known(renamed))
        assertTrue(source.delete())
        waves.removed(source)
        assertArrayEquals(peaks, waves.load(hash)!!.peaks, 0f)
        assertEquals(1, root.listFiles()!!.count { it.extension == "wave" })
        assertTrue(renamed.delete())
        waves.removed(renamed)
        assertNull(waves.load(hash))
        waves.save(renamed, hash, 40_000L, peaks)
        assertFalse(built.exists())
    }

    @Test fun sameNameAndSizeDoNotOverrideImportedDigestAndCancelledIndexIsNotStored() {
        val source = temp.newFile("同名.flac")
        source.writeText("abc")
        assertNull(waves.identify(source) { false })
        assertNull(waves.known(source))
        val first = waves.identify(source)!!
        val time = source.lastModified()
        waves.save(source, first, 40_000L, peaks)
        val changed = writeHashed(source) { it.write("xyz".toByteArray()) }
        source.setLastModified(time)
        waves.register(source, changed)
        assertNotEquals(first, waves.identify(source))
        assertNull(waves.load(changed))
        source.appendText("x")
        assertNull(waves.known(source))
        assertEquals(digest("xyzx".toByteArray()), waves.identify(source))
    }

    @Test fun checksumInvalidHeaderAndCancelledPublishAllFallBackSafely() {
        val source = temp.newFile("intro.m4a").apply { writeText("payload") }
        val sha = waves.identify(source)!!
        val built = File(root, "$sha.wave")
        var polls = 0
        waves.save(source, sha, 40_000L, peaks) { ++polls < 3 }
        assertFalse(built.exists())
        assertTrue(root.listFiles()!!.none { it.extension == "part" })
        waves.save(source, sha, 40_000L, peaks)
        val valid = built.readBytes()
        for (offset in listOf(4, 11, 85, 92, valid.lastIndex)) {
            built.writeBytes(valid.copyOf().apply { this[offset] = (this[offset].toInt() xor 1).toByte() })
            assertNull(waves.load(sha))
        }
        RandomAccessFile(built, "rw").use { it.setLength(10L) }
        assertNull(waves.load(sha))
        waves.save(source, sha, 40_000L, peaks)
        assertEquals(40_000L, waves.load(sha)!!.durationUs)
        val index = File(root, "index").listFiles()!!.single()
        index.writeText("bad index")
        assertNull(waves.known(source))
        assertEquals(sha, waves.identify(source))
    }

    @Test fun reopeningUsesCacheWithoutCallingAndroidDecoder() = runBlocking {
        val source = temp.newFile("定位.mp3").apply { writeText("dummy") }
        val sha = waves.identify(source)!!
        waves.save(source, sha, 40_000L, peaks)
        var result: FloatArray? = null
        var duration = 0L
        assertNull(scanReference(source, waves, { false }, { result = it }, { fail() },
            { duration = it }, { fail("不应重新扫描音频") }))
        assertArrayEquals(peaks, result!!, 0f)
        assertEquals(40_000L, duration)
    }
}
