package com.isshoniband.v2.prefs

import com.isshoniband.v2.sync.*
import com.isshoniband.v2.audio.WaveCache
import java.io.*
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class SongArchiveTest {
    @Test fun extractedMediaIsRegisteredByContentOnlyAfterCommit() {
        val dir = Files.createTempDirectory("song-wave").toFile()
        try {
            val original = File(dir, "吉他.flac").apply { writeText("source") }
            val data = SongPackage(1, TrackPreset("练习"), listOf(PackedTrack(original.name, original.length())), 0, emptyList())
            val stream = ByteArrayOutputStream()
            val waves = WaveCache(File(dir, "waves"))
            val hash = waves.identify(original)!!
            waves.save(original, hash, 10_000L, floatArrayOf(1f))
            SongArchive.write(stream, data, listOf(original))
            val raw = stream.toByteArray()
            val received = SongArchive.restore(raw.inputStream(), dir, {}, waves = waves) { _, files ->
                assertNull(waves.known(files.single()))
                files.single()
            }
            assertEquals(hash, waves.known(received))
            assertNotEquals(original.name, received.name)
            assertArrayEquals(floatArrayOf(1f), waves.load(hash)!!.peaks, 0f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun exchangePreservesPartsAndNeverOverwrites() {
        val dir = Files.createTempDirectory("isshoni-song").toFile()
        try {
            val file = File(dir, "吉他.mp4").apply { writeText("test") }
            val song = TrackPreset("开场", bpm = 120, autoBpmCenti = 11973, countOnly = true,
                bookmarks = listOf(SongBookmark("a", 20), SongBookmark("b", 3100)))
            val data = SongPackage(1, song, listOf(PackedTrack(file.name, file.length(), ScorePoint(250000, 9, second = SecondPoint(32_260_000, 25, 1)))), 0, listOf("a","b"))
            val stream = ByteArrayOutputStream()
            SongArchive.write(stream, data, listOf(file))
            val raw = stream.toByteArray()
            SongArchive.restore(raw.inputStream(), dir, { assertEquals("test", it.readText()) }) { copy, files ->
                assertEquals(data, copy)
                assertNotEquals(file, files.single())
                val (book, newName) = SongLibrary(listOf(song)).restore(copy, files.map { it.name })
                assertEquals("开场 (2)", newName)
                assertEquals(files.single().name, book.files.chosen[newName])
                assertEquals(data.loop, book.files.loopMarks["preset:$newName"])
            }
            val names = dir.list()!!.toSet()
            assertTrue(runCatching { SongArchive.restore(raw.inputStream(), dir, { error("音频损坏") }) { _, _ -> } }.isFailure)
            assertTrue(runCatching { SongArchive.restore(raw.inputStream(), dir, {}) { _, _ -> error("提交失败") } }.isFailure)
            var polls = 0
            assertTrue(runCatching { SongArchive.restore(raw.inputStream(), dir, {}, { ++polls < 5 }) { _, _ -> error("不可提交") } }.isFailure)
            assertEquals(names, dir.list()!!.toSet())
            assertTrue(runCatching { data.copy(tracks = listOf(PackedTrack("../out", 1))).checked() }.isFailure)
            assertEquals("test", file.readText())
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }
}
