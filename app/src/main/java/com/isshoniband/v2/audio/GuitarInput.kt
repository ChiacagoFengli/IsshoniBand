package com.isshoniband.v2.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.isshoniband.v2.analysis.GuitarPitch
import com.isshoniband.v2.analysis.PitchStability
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 只在调音页前台订阅期间持有麦克风。互斥锁也覆盖旧页面释放录音设备的时间。 */
internal object GuitarInput {
    private val microphone = Mutex()
    private const val channels = AudioFormat.CHANNEL_IN_MONO
    private const val pcm = AudioFormat.ENCODING_PCM_16BIT

    private fun open(context: Context): AudioRecord {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw SecurityException()
        for (rate in intArrayOf(48_000, 44_100)) {
            val minBuffer = AudioRecord.getMinBufferSize(rate, channels, pcm)
            if (minBuffer <= 0) continue
            // 语音识别源通常绕过自动增益，设备不支持时退回普通麦克风。
            for (input in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
                val recorder = try {
                    AudioRecord(input, rate, channels, pcm, maxOf(minBuffer * 2, rate / 4))
                } catch (_: IllegalArgumentException) { continue }
                var started = false
                try {
                    if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                        recorder.startRecording()
                        started = recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING
                        if (started) return recorder
                    }
                } catch (_: IllegalStateException) {
                    // 当前输入源不可用，尝试下一组设备参数。
                } finally {
                    if (!started) recorder.release()
                }
            }
        }
        error("无法打开麦克风")
    }

    fun frequencies(context: Context): Flow<Double?> = flow {
        microphone.withLock {
            val input = open(context)
            try {
                val rate = input.sampleRate / 4
                val detector = GuitarPitch(rate)
                val stability = PitchStability()
                val frame = FloatArray(detector.frameSize)
                val chunk = ShortArray((rate / 32) * 4)
                var offset = 0
                var read = 0
                var idle = 0
                while (true) {
                    val n = input.read(chunk, read, chunk.size - read, AudioRecord.READ_NON_BLOCKING)
                    check(n >= 0) { "录音设备断开" }
                    if (n == 0) {
                        check(++idle < 160) { "麦克风没有返回数据" }
                        delay(10)
                        continue
                    }
                    idle = 0
                    read += n
                    if (read < chunk.size) continue
                    read = 0
                    val advance = chunk.size / 4
                    val retained = minOf(offset, frame.size - advance)
                    frame.copyInto(frame, 0, offset - retained, offset)
                    offset = retained
                    for (i in chunk.indices step 4) {
                        frame[offset++] = (chunk[i].toInt() + chunk[i + 1] + chunk[i + 2] + chunk[i + 3]) / 131072f
                    }
                    if (offset == frame.size) emit(stability.update(detector.estimate(frame)))
                }
            } finally {
                try {
                    input.stop()
                } catch (_: IllegalStateException) {
                    // 设备已被系统关闭。
                } finally {
                    input.release()
                }
            }
        }
    }.flowOn(Dispatchers.IO)
}
