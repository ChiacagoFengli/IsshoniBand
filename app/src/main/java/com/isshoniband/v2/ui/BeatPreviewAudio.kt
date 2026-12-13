package com.isshoniband.v2.ui

import com.isshoniband.v2.analysis.BeatAnalyzer
import com.isshoniband.v2.analysis.BeatEstimate
import com.isshoniband.v2.audio.AudioDecoder
import com.isshoniband.v2.audio.RehearsalPlayer
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

internal const val PEAK_US = 10_000L
internal data class ScanResult(val peaks: FloatArray, val estimate: BeatEstimate?)

internal suspend fun scanReference(file: File, detect: Boolean, progress: (Int) -> Unit) =
    withContext(Dispatchers.Default) {
        file.inputStream().use { stream ->
            val decoder = AudioDecoder()
            try {
                decoder.open(stream.fd)
                val rate = decoder.sampleRate
                val channels = decoder.channels
                require(rate > 0 && channels > 0)
                val analyzer = if (detect) BeatAnalyzer(rate, channels) else null
                var peaks = FloatArray(8192)
                var frames = 0L
                var lastProgress = -1
                while (true) {
                    ensureActive()
                    val pcm = decoder.decodeChunk() ?: break
                    analyzer?.add(pcm)
                    var i = 0
                    while (i + channels <= pcm.size) {
                        val bin = (frames * 100 / rate).toInt()
                        if (bin >= peaks.size) peaks = peaks.copyOf(peaks.size * 2)
                        repeat(channels) {
                            peaks[bin] = maxOf(peaks[bin], abs(pcm[i++].toInt()) / 32768f)
                        }
                        frames++
                    }
                    if (decoder.durationUs > 0) {
                        val done = (frames * 100_000_000.0 / rate / decoder.durationUs).toInt().coerceAtMost(99)
                        if (done != lastProgress) {
                            lastProgress = done
                            progress(done)
                        }
                    }
                }
                check(frames > 0)
                ensureActive()
                ScanResult(peaks.copyOf(((frames - 1) * 100 / rate + 1).toInt()), analyzer?.finish())
            } finally {
                decoder.close()
            }
        }
    }

// 只在本机试听的副本里关闭预备拍，应用到歌曲的仍是原网格。
// 首拍前最多听一秒原曲。若首拍设在文件之前，仍从那个正式拍点开始。
internal fun previewPlan(grid: Grid): RoomPlan {
    val audition = grid.copy(active = true, countInBars = 0)
    val intro = (audition.anchorUs - 1_000_000L).coerceAtLeast(0L)
    return RoomPlan(state = com.isshoniband.v2.sync.PlanState.PLAYING, grid = audition,
        positionUs = minOf(intro, audition.anchorUs), musicFromUs = intro, clicksFromUs = audition.anchorUs)
}

// 计划要提前发布。续听时在游标之前不出声，否则提前量会被当成一段可播放的音乐。
internal fun RoomPlan.fromCursor(position: Long) = copy(
    positionUs = position,
    musicFromUs = maxOf(0L, position),
    clicksFromUs = maxOf(clicksFromUs, position)
)

internal class PreviewAudio(private val delayMs: Int) : RehearsalPlayer.TimeBase {
    private val output = RehearsalPlayer()
    @Volatile private var current = RoomPlan()
    override fun plan() = current
    override fun offsetUs() = 0.0
    override fun ready() = true

    // 生命周期由单个 LaunchedEffect 持有，打开和释放串行，关闭弹窗也能完成释放。
    suspend fun hold(file: File, onReady: (Long) -> Unit) {
        try {
            val end = withContext(Dispatchers.IO) {
                output.timeBase = this@PreviewAudio
                output.audioOffsetMs = delayMs
                output.musicGain = .78f
                output.setSource(file)
                output.start()
                check(output.isStarted)
                output.sourceDurationUs
            }
            onReady(end)
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { output.release() }
        }
    }

    fun clicks(enabled: Boolean) { output.clickGain = if (enabled) 1f else 0f }

    fun seek(position: Long) {
        current = PlanMath.planSeek(current, position, current.epoch + 1)
    }

    fun play(base: RoomPlan, position: Long) {
        seek(position)
        current = base.fromCursor(position).copy(
            epoch = current.epoch + 1,
            startAtHostUs = Clock.nowUs() + delayMs * 1000L + 450_000L
        )
    }

    fun position(): Long {
        val p = current
        return p.timelineAtHostUs(Clock.nowUs().toDouble()).roundToLong().coerceAtLeast(p.positionUs)
    }
}
