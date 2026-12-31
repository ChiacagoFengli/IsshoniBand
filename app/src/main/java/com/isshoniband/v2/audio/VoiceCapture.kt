package com.isshoniband.v2.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import com.isshoniband.v2.sync.Clock
import com.isshoniband.v2.sync.VOICE_MAX_FRAMES
import com.isshoniband.v2.sync.VOICE_SAMPLE_RATE
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class VoiceSamples(val bytes: ByteArray, val firstUs: Long)

internal fun captureOriginUs(frame: Long, timestampUs: Long, started: Long, readAt: Long, count: Int): Long {
    val fallback = (readAt - count * 1_000_000L / VOICE_SAMPLE_RATE).coerceAtLeast(started)
    if (frame <= 0 || frame > VOICE_MAX_FRAMES + VOICE_SAMPLE_RATE) return fallback
    val origin = timestampUs - frame * 1_000_000L / VOICE_SAMPLE_RATE
    // 外接设备切换时个别驱动会给出上次的时间戳，不向录音叠加猜测的负补偿。
    return if (origin in (started - 30_000)..(fallback + 15_000)) origin.coerceAtLeast(started) else fallback
}

/** 按短窗筛掉无声段，整句只用一个增益。首尾静音、声音强弱和所有样本位置不动。 */
internal fun levelSpeech(samples: ShortArray, count: Int): ByteArray {
    require(count in (VOICE_SAMPLE_RATE / 10)..minOf(samples.size, VOICE_MAX_FRAMES)) { "录音太短，请按住说完再松手" }
    val block = VOICE_SAMPLE_RATE / 50
    var peak = 0
    val levels = DoubleArray((count + block - 1) / block) { i ->
        val end = minOf((i + 1) * block, count)
        var energy = 0.0
        for (j in i * block until end) {
            val n = samples[j].toInt()
            peak = maxOf(peak, abs(n))
            energy += n.toDouble() * n
        }
        sqrt(energy / (end - i * block))
    }
    val gate = maxOf(64.0, levels.maxOrNull()!! * 0.12)
    val speech = levels.filter { it >= gate }
    require(peak >= 160 && speech.size >= 2) { "没有录到清晰的声音，请靠近麦克风重录" }
    val rms = sqrt(speech.sumOf { it * it } / speech.size)
    val gain = minOf(6.0, 4600.0 / rms, 29_000.0 / peak)
    val out = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until count) out.putShort((samples[i] * gain).roundToInt().toShort())
    return out.array()
}

/** 直接采集 16 kHz 单声道 PCM，避免 AAC 编码的起始填充。只在工作区前台按住期间打开。 */
internal class VoiceCapture {
    @Volatile private var releasedAt = Long.MAX_VALUE
    fun finish() { releasedAt = minOf(releasedAt, Clock.nowUs()) }

    @SuppressLint("MissingPermission")
    suspend fun capture(): VoiceSamples = withContext(Dispatchers.IO) {
        val rate = VOICE_SAMPLE_RATE
        val format = AudioFormat.ENCODING_PCM_16BIT
        val channel = AudioFormat.CHANNEL_IN_MONO
        val size = AudioRecord.getMinBufferSize(rate, channel, format)
        check(size > 0) { "设备暂时无法录音" }
        val input = AudioRecord(MediaRecorder.AudioSource.MIC, rate, channel, format, maxOf(size * 2, 8192))
        val pcm = ShortArray(VOICE_MAX_FRAMES)
        val stamp = AudioTimestamp()
        var count = 0
        var fallback = Long.MAX_VALUE
        var first = Long.MAX_VALUE
        val started = Clock.nowUs()
        try {
            ensureActive()
            require(releasedAt > started) { "请按住说话，松开结束" }
            check(input.state == AudioRecord.STATE_INITIALIZED) { "无法打开麦克风" }
            input.startRecording()
            check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "麦克风不可用，请检查权限或占用" }
            while (count < pcm.size && Clock.nowUs() - started < 16_000_000L) {
                ensureActive()
                val n = input.read(pcm, count, minOf(320, pcm.size - count), AudioRecord.READ_NON_BLOCKING)
                check(n >= 0) { "录音中断，请重试" }
                val readAt = Clock.nowUs()
                if (n == 0) {
                    if (readAt >= releasedAt) break
                    kotlinx.coroutines.delay(6)
                    continue
                }
                count += n
                fallback = minOf(fallback, captureOriginUs(0, 0, started, readAt, count))
                if (first == Long.MAX_VALUE && runCatching {
                        input.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                    }.getOrDefault(false) && stamp.framePosition > 0) {
                    first = captureOriginUs(stamp.framePosition, stamp.nanoTime / 1000, started, readAt, count)
                }
                if (readAt >= releasedAt) break
            }
        } finally {
            runCatching { input.stop() }
            input.release()
        }
        ensureActive()
        val origin = if (first == Long.MAX_VALUE) fallback else first
        if (releasedAt != Long.MAX_VALUE && count > 0) {
            count = minOf(count, ((releasedAt - origin).coerceAtLeast(0) * rate / 1_000_000L).toInt())
        }
        VoiceSamples(levelSpeech(pcm, count), origin)
    }
}
