package com.isshoniband.v2.audio

import com.isshoniband.v2.sync.*
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

private const val RATE = VOICE_SAMPLE_RATE

internal data class CueMonitor(val plan: RoomPlan, val timing: TrackTiming,
                              val stopUs: Long, val sheet: CueSheet? = null) {
    fun framesUntilStop(blockUs: Double, frames: Int, dt: Double) =
        ceil((stopUs - plan.timelineAtHostUs(blockUs)) / dt).toInt().coerceIn(0, frames)
}
internal class CueSheet private constructor(private val clips: List<Clip>) {
    private data class Clip(val start: Long, val samples: ShortArray, val warp: CueWarp?)
    val audible get() = clips.isNotEmpty()
    fun mix(out: FloatArray, begin: Int, frames: Int, start: Double, dt: Double, entry: Long) {
        if (clips.isEmpty()) return
        val end = start + frames * dt
        var lo = 0
        var hi = clips.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (clips[mid].start < start - 185_000_000) lo = mid + 1 else hi = mid
        }
        while (lo < clips.size) {
            val clip = clips[lo++]
            if (clip.start >= end) break
            if (clip.start < entry) continue
            val first = ceil((clip.start - start) / dt).toInt().coerceAtLeast(0)
            val data = clip.samples
            val warp = clip.warp
            val t = start - clip.start + first * dt
            val src = warp?.originalUs(t) ?: t
            if (src * RATE >= data.size * 1e6) continue
            // 每块约 5 ms。两端都从绝对拍位反算，长录音不累计采样误差。
            val exact = warp?.takeIf { it.crossesBeat(t, end - clip.start) }
            val step = if (warp == null || exact != null || frames <= first) dt
                else (warp.originalUs(end - clip.start) - src) / (frames - first)
            for (i in first until frames) {
                val at = exact?.originalUs(t + (i - first) * dt) ?: (src + (i - first) * step)
                val x = (at * RATE / 1e6).coerceAtLeast(0.0)
                val j = x.toInt()
                if (j >= data.size) break
                val sample = data[j] + (data[min(j + 1, data.lastIndex)] - data[j]) * (x - j)
                val amp = (sample * 0.68 / 32768).toFloat()
                val p = (begin + i) * 2
                out[p] += amp
                out[p + 1] += amp
            }
        }
    }
    companion object {
        val empty = CueSheet(emptyList())
        /** 草稿在内存里试听，不写入曲库，也不叠播被重录的旧提示。 */
        fun preview(cue: Cue, grid: Grid, bytes: ByteArray): CueSheet {
            require(bytes.size in 2..VOICE_MAX_FRAMES * 2 && bytes.size % 2 == 0)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return CueSheet(listOf(Clip(requireNotNull(cue.time(grid)), ShortArray(buf.remaining()).also { buf.get(it) },
                cue.take?.let { CueWarp(grid, cue.anchor(grid), it) })))
        }
        fun read(dir: File, lanes: List<CueLane>, grid: Grid): CueSheet {
            val cache = mutableMapOf<String,ShortArray>()
            val clips = lanes.filter { it.enabled }.flatMap { it.cues }.mapNotNull { cue ->
                val us = cue.time(grid) ?: return@mapNotNull null
                if (cue.audio.isEmpty()) return@mapNotNull null
                val data = cache.getOrPut(cue.audio) {
                    val file = dir.voice(cue.audio)
                    if (!file.isFile || file.length() != cue.bytes || cue.bytes !in 2..480000) return@mapNotNull null
                    val buf = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    ShortArray(buf.remaining()).also { buf.get(it) }
                }
                Clip(us, data, cue.take?.let { CueWarp(grid, cue.anchor(grid), it) })
            }.sortedBy { it.start }
            return CueSheet(clips)
        }
    }
}

internal class CueCursor {
    private val gate = CueGate()
    fun mix(sheet: CueSheet, out: FloatArray, begin: Int, frames: Int, plan: RoomPlan, cycle: Long,
            video: VideoAudio?, strict: TrackTiming, t: Double, dt: Double) {
        if (!sheet.audible || !plan.isPlaying || frames <= 0) return
        val start = video.cueUs(t, strict)
        val end = video.cueUs(t + frames * dt, strict)
        val entry = gate.at(plan, cycle, video, strict, start, end)
        if (end <= start) return
        sheet.mix(out, begin, frames, start, (end - start) / frames, entry)
    }
}

internal fun decodeVoice(src: File): ByteArray {
    val buffer = ByteBuffer.allocate(RATE * 15 * 2).order(ByteOrder.LITTLE_ENDIAN)
    AudioDecoder().use { decoder ->
        src.inputStream().use { decoder.open(it.fd) }
        var phase = 0
        while (true) {
            val block = decoder.decodeChunk() ?: break
            val ch = decoder.channels
            for (i in block.indices step ch) {
                val sample = if (ch == 1) block[i] else ((block[i] + block[i + 1]) / 2).toShort()
                phase += RATE
                while (phase >= decoder.sampleRate) {
                    require(buffer.hasRemaining()) { "语音最长 15 秒" }
                    buffer.putShort(sample)
                    phase -= decoder.sampleRate
                }
            }
        }
    }
    require(buffer.position() > 0) { "未读到语音" }
    return buffer.array().copyOf(buffer.position())
}

internal fun storeVoice(dir: File, cue: Cue, data: ByteArray): Cue {
    val targetDir = File(dir.parentFile, "cue-voices").apply { mkdirs() }
    val temp = File.createTempFile("record-", ".part", targetDir)
    try {
        val hash = writeHashed(temp) { it.write(data) }
        val file = dir.voice(hash)
        if (!file.exists()) check(temp.renameTo(file))
        return cue.copy(audio = hash,bytes = data.size.toLong())
    } finally { temp.delete() }
}
