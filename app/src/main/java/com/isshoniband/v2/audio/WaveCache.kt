package com.isshoniband.v2.audio

import android.content.Context
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

internal const val WAVE_INTERVAL_US = 10_000L
internal fun waveformCache(context: Context) = WaveCache(File(context.noBackupFilesDir, "waveforms"))

/** 复制媒体时顺便对完整文件取摘要，包含 MP4 画面和所有容器元数据。 */
internal fun writeHashed(file: File, write: (OutputStream) -> Unit): String {
    val sha = MessageDigest.getInstance("SHA-256")
    DigestOutputStream(file.outputStream().buffered(), sha).use(write)
    return sha.digest().hex()
}

private fun ByteArray.hex(): String = buildString(size * 2) {
    val digits = "0123456789abcdef"
    for (b in this@hex) {
        append(digits[(b.toInt() ushr 4) and 15])
        append(digits[b.toInt() and 15])
    }
}

private fun fingerprint(text: String) =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).hex()

internal data class SavedWave(val durationUs: Long, val peaks: FloatArray)

/**
 * 文件名仅用于查找小索引。波形按原件 SHA-256 共用，不属于任何一首曲目的编排。
 * 新分轨在复制时登记。老分轨首次使用才在后台计算摘要，此后用文件身份、长度和时间戳核对。
 */
internal class WaveCache(private val root: File) {
    private companion object {
        val lock = Any()
        const val MAGIC = 0x49574244 // IWBD
        const val FORMAT = 1
        const val MAX_BINS = 8_640_000
        val SHA = Regex("[a-f0-9]{64}")
    }

    private val refs get() = File(root, "index")
    private fun ref(file: File) = File(refs, fingerprint(file.name) + ".ref")
    private fun wave(hash: String) = File(root, "$hash.wave")

    private inline fun <T> optional(block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun stamp(file: File): String {
        val a = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        return fingerprint("${a.fileKey()}|${a.size()}|${a.lastModifiedTime().to(TimeUnit.NANOSECONDS)}")
    }

    private fun stored(index: File, expected: String? = null): String? = optional {
        if (index.length() != 194L) return@optional null
        val rows = index.readLines()
        if (rows.size != 3 || (expected != null && rows[0] != expected) || !SHA.matches(rows[1]) ||
            fingerprint(rows[0] + rows[1]) != rows[2]) return@optional null
        rows[1]
    }

    private fun atomic(target: File, write: (File) -> Unit, current: () -> Boolean = { true }) {
        val dir = target.parentFile ?: return
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return
        val temp = File.createTempFile("building-", ".part", dir)
        try {
            write(temp)
            synchronized(lock) {
                if (current()) Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    fun register(file: File, hash: String) {
        if (!SHA.matches(hash)) return
        optional {
            val id = stamp(file)
            atomic(ref(file), { it.writeText("$id\n$hash\n" + fingerprint(id + hash)) }) { id == stamp(file) }
        }
    }

    fun known(file: File): String? = optional { stored(ref(file), stamp(file)) }

    fun identify(file: File, active: () -> Boolean = { true }): String? = optional {
        val id = stamp(file)
        stored(ref(file), id)?.let { return@optional it }
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { source ->
            val buffer = ByteArray(128 * 1024)
            while (active()) {
                val n = source.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        if (!active() || stamp(file) != id) return@optional null
        val hash = sha.digest().hex()
        synchronized(lock) {
            if (!active() || stamp(file) != id) return@optional null
            register(file, hash)
        }
        hash
    }

    fun renamed(previous: File, next: File, hash: String?) {
        synchronized(lock) {
            if (hash != null) register(next, hash)
            if (!previous.exists() && previous.name != next.name) optional { ref(previous).delete() }
        }
    }

    /** 只在删除实际媒体后调用。另存曲目、移出分轨、移除曲目均不能删波形。 */
    fun removed(file: File) {
        synchronized(lock) {
            if (file.exists()) return
            optional {
                val entry = ref(file)
                val hash = stored(entry)
                if (!entry.delete() || hash == null) return@optional
                val others = refs.listFiles() ?: return@optional
                if (others.none { it.extension == "ref" && stored(it) == hash }) wave(hash).delete()
            }
        }
    }

    fun load(hash: String): SavedWave? = optional {
        if (!SHA.matches(hash)) return@optional null
        val src = wave(hash)
        val crc = CRC32()
        DataInputStream(CheckedInputStream(src.inputStream().buffered(), crc)).use { input ->
            if (input.readInt() != MAGIC || input.readInt() != FORMAT || input.readUTF() != hash) return@optional null
            val duration = input.readLong()
            if (duration <= 0L || input.readLong() != WAVE_INTERVAL_US) return@optional null
            val count = input.readInt()
            if (count !in 1..MAX_BINS || src.length() != 98L + 4L * count) return@optional null
            val peaks = FloatArray(count)
            for (i in peaks.indices) {
                val peak = input.readFloat()
                if (peak !in 0f..1f) return@optional null
                peaks[i] = peak
            }
            val check = crc.value.toInt()
            if (check != input.readInt() || input.read() != -1) return@optional null
            SavedWave(duration, peaks)
        }
    }

    fun save(file: File, hash: String, durationUs: Long, peaks: FloatArray, active: () -> Boolean = { true }) {
        if (!SHA.matches(hash) || durationUs <= 0L || peaks.size !in 1..MAX_BINS || !active()) return
        optional {
            atomic(wave(hash), { temp ->
                val crc = CRC32()
                DataOutputStream(CheckedOutputStream(temp.outputStream().buffered(), crc)).use { output ->
                    output.writeInt(MAGIC)
                    output.writeInt(FORMAT)
                    output.writeUTF(hash)
                    output.writeLong(durationUs)
                    output.writeLong(WAVE_INTERVAL_US)
                    output.writeInt(peaks.size)
                    for (i in peaks.indices) {
                        if (i % 8192 == 0 && !active()) throw InterruptedIOException()
                        output.writeFloat(peaks[i])
                    }
                    output.writeInt(crc.value.toInt())
                }
            }) { active() && known(file) == hash }
        }
    }
}
