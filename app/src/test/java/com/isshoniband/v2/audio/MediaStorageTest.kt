package com.isshoniband.v2.audio

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class MediaStorageTest {
    @Test fun onlyDisposableFilesAreRemoved() {
        val base = Files.createTempDirectory("media-storage").toFile()
        try {
            val tracks = File(base, "tracks").apply { mkdirs() }
            val waves = File(base, "waves").apply { mkdirs() }
            val index = File(waves, "index").apply { mkdirs() }
            val storage = MediaStorage(tracks, waves, base)
            fun make(dir: File, name: String) = File(dir, name).apply { writeText("ok") }
            val music = make(tracks, "room-123.mp4")
            val saved = make(index, "x.ref")
            val active = make(tracks, "room-456.part").apply { setLastModified(System.currentTimeMillis() + 60000) }
            val old = make(tracks, "room-123.part").apply { setLastModified(1000000) }
            val unrelated = make(base, "external.part").apply { setLastModified(1000000) }
            val wave = make(waves, "a".repeat(64) + ".wave")
            assertEquals(6L, storage.usage().total)
            assertEquals(0, storage.clearTemp())
            assertEquals(0, storage.clearWaves())
            assertFalse(old.exists() || wave.exists())
            assertTrue(listOf(music, saved, active, unrelated).all { it.exists() })
            assertEquals(2L, storage.usage().total)
        } finally { base.deleteRecursively() }
    }
}
