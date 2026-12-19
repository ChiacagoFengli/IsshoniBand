package com.isshoniband.v2.audio

import android.content.Context
import java.io.File
import java.nio.file.Files

internal class MediaStorage(private val media: File, private val waves: File, private val cache: File) {
    constructor(app: Context) : this(File(app.filesDir, "tracks"),
        File(app.noBackupFilesDir, "waveforms"), app.cacheDir)

    internal data class Usage(val count: Int, val media: Long, val waves: Long, val temp: Long) {
        val total get() = media + waves + temp
    }

    private fun files(root: File) = root.listFiles().orEmpty().filter {
        it.isFile && !Files.isSymbolicLink(it.toPath())
    }
    private fun waveFiles() = files(waves).filter { waveName.matches(it.name) }
    // 只识别本应用创建的临时名。进程启动后产生的文件一律交给创建任务负责。
    private fun abandoned() = listOf(media, waves, File(waves, "index"), cache).flatMap { dir ->
        files(dir).filter { tempName.matches(it.name) && it.lastModified() in 1L until started }
    }
    fun usage(): Usage {
        val tracks = files(media).filterNot { it.name.endsWith(".part") }
        return Usage(tracks.size, tracks.sumOf { it.length() },
            waveFiles().sumOf { it.length() }, abandoned().sumOf { it.length() })
    }
    fun clearTemp() = abandoned().count { !it.delete() && it.exists() }
    fun clearWaves() = waveFiles().count { !it.delete() && it.exists() }

    companion object {
        private val started = System.currentTimeMillis()
        private val waveName = Regex("[a-f0-9]{64}[.]wave")
        private val tempName = Regex("(import|song|offer|receive|building|room)-[0-9-]+[.]part")
    }
}

/** 只对同长度的候选做摘要对比，老文件第一次命中时才补索引。 */
internal fun WaveCache.matching(
    directory: File, bytes: Long, hash: String, valid: () -> Boolean = { true },
    accept: (File) -> Boolean = { true }
): File? = directory.listFiles().orEmpty().firstOrNull {
    valid() && it.isFile && !it.name.endsWith(".part") && it.length() == bytes &&
        accept(it) && identify(it, valid) == hash
}

internal fun uniqueMediaFile(dir: File, name: String): File {
    require(name.isNotBlank() && name != "." && name != ".." && !name.endsWith(".part", true) &&
        name.none { it == '/' || it == '\\' || it.isISOControl() })
    val raw = File(dir, name)
    val ext = if (raw.extension.isBlank()) "" else "." + raw.extension.take(20)
    var i = 1
    while (true) {
        val suffix = if (i == 1) ext else " ($i)$ext"
        var stem = raw.nameWithoutExtension.ifBlank { "track" }.take(230)
        while ((stem + suffix).toByteArray().size > 235) stem = stem.dropLast(1)
        val file = File(dir, stem.trimEnd { it.isHighSurrogate() } + suffix)
        if (!file.exists()) return file
        i++
    }
}
