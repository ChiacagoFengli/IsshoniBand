package com.isshoniband.v2.ui

import com.isshoniband.v2.analysis.BeatAnalyzer
import com.isshoniband.v2.analysis.BeatEstimate
import com.isshoniband.v2.audio.AudioDecoder
import com.isshoniband.v2.audio.WaveCache
import com.isshoniband.v2.audio.WAVE_INTERVAL_US
import com.isshoniband.v2.audio.RehearsalPlayer
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

internal const val PEAK_US = WAVE_INTERVAL_US
private const val PEAKS_PER_SECOND = 1_000_000L / PEAK_US
internal suspend fun scanReference(
    file: File, cache: WaveCache, detect: () -> Boolean, wave: (FloatArray) -> Unit,
    progress: (Int) -> Unit, measured: (Long) -> Unit, building: () -> Unit
): BeatEstimate? =
    withContext(Dispatchers.Default) {
        val hash = withContext(Dispatchers.IO) { cache.identify(file) { isActive } }
        val saved = hash?.let { withContext(Dispatchers.IO) { cache.load(it) } }
        if (saved != null) {
            measured(saved.durationUs)
            wave(saved.peaks)
            // 再次定位只读峰值。用户主动识别时，算法仍需要原始 PCM。
            if (!detect()) return@withContext null
        } else building()
        file.inputStream().use { stream ->
            val decoder = AudioDecoder()
            try {
                decoder.open(stream.fd)
                val rate = decoder.sampleRate
                val channels = decoder.channels
                require(rate > 0 && channels > 0)
                var analyzer = if (detect()) BeatAnalyzer(rate, channels) else null
                var peaks = FloatArray(if (saved == null) 8192 else 0)
                var frames = 0L
                // 先展示开头，后续按几何级数发布不可变快照，长音轨的总复制量仍为线性。
                var nextWave = rate.toLong()
                fun snapshot() = peaks.copyOf(((frames - 1) * PEAKS_PER_SECOND / rate + 1).toInt())
                var lastProgress = -1
                while (true) {
                    ensureActive()
                    if (saved != null && !detect()) return@withContext null
                    val pcm = decoder.decodeChunk() ?: break
                    if (analyzer != null && !detect()) analyzer = null
                    analyzer?.add(pcm)
                    var i = 0
                    if (saved != null) frames += pcm.size / channels
                    else while (i + channels <= pcm.size) {
                        val bin = (frames * PEAKS_PER_SECOND / rate).toInt()
                        if (bin >= peaks.size) peaks = peaks.copyOf(peaks.size * 2)
                        repeat(channels) {
                            peaks[bin] = maxOf(peaks[bin], abs(pcm[i++].toInt()) / 32768f)
                        }
                        frames++
                    }
                    if (saved == null && frames >= nextWave) {
                        wave(snapshot())
                        nextWave *= 2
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
                if (saved == null) {
                    val end = decoder.mediaDurationUs.takeIf { it > 0 } ?: (frames * 1_000_000L / rate)
                    val complete = snapshot()
                    measured(end)
                    wave(complete)
                    if (hash != null) withContext(Dispatchers.IO) {
                        cache.save(file, hash, end, complete) { isActive }
                    }
                }
                analyzer?.finish { isActive && detect() }
            } finally {
                decoder.close()
            }
        }
    }

// 只在本机试听的副本里关闭预备拍，应用到歌曲的仍是原网格。
// 首拍前最多听一秒原曲。若首拍设在文件之前，仍从那个正式拍点开始。
internal fun Grid.previewAt(bar: Int): Grid {
    if (arrangement == null) return this
    val start = firstOf(bar.toLong())
    return copy(previewOrigin = start + previewBeat.coerceIn(1, countAt(start)) - 1)
}

internal fun previewPlan(grid: Grid, bar: Int = 1): RoomPlan {
    val audition = grid.previewAt(bar).copy(active = true, countOnly = false, countInBars = 0, countInBeats = null)
    val intro = (audition.anchorUs - 1_000_000L).coerceAtLeast(0L)
    // 从副歌标记后再拖回主歌也能听拍。第 1 小节仍遵循所选首个拍点，避免引入预备拍。
    val earlier = if (bar <= 1) 0L else grid.firstOf(bar.toLong()) + grid.previewBeat - 1
    val from = kotlin.math.floor(audition.beatTimeUs(-earlier)).toLong()
    return RoomPlan(state = PlanState.PLAYING, grid = audition,
        positionUs = minOf(intro, audition.anchorUs), musicFromUs = intro, clicksFromUs = from)
}

// 计划要提前发布。续听时在游标之前不出声，否则提前量会被当成一段可播放的音乐。
internal fun RoomPlan.fromCursor(position: Long) = copy(
    positionUs = position,
    musicFromUs = maxOf(0L, position),
    clicksFromUs = maxOf(clicksFromUs, position)
)

// 试听中的节拍变化只换拍网格，保留音乐时间原点、已解码的音频和排队补偿。
internal fun RoomPlan.regrid(next: Grid, strike: Boolean, bar: Int = 1): RoomPlan {
    if (!isPlaying) return this
    val preview = previewPlan(next, bar)
    return copy(grid = preview.grid.copy(previewStrike = strike), clicksFromUs = maxOf(positionUs, preview.clicksFromUs))
}

internal class PreviewAudio(private val delayMs: Int) : RehearsalPlayer.TimeBase {
    private val output = RehearsalPlayer()
    val issue get() = output.outputIssue
    val decodeFailed get() = output.decodeFailed
    fun retry() = output.retryOutput()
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
                output.sourceDurationUs
            }
            onReady(end)
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { output.release() }
        }
    }

    fun retime(grid: Grid, bar: Int, strike: Boolean = false) {
        current = current.regrid(grid, strike, bar)
    }

    fun clicks(enabled: Boolean) { output.clickGain = if (enabled) 1f else 0f }

    fun seek(position: Long) {
        current = PlanMath.planSeek(current, position, current.epoch + 1)
    }

    fun play(base: RoomPlan, position: Long) {
        seek(position)
        current = base.fromCursor(position).copy(
            epoch = current.epoch + 1,
            startAtHostUs = Clock.nowUs() + (delayMs + maxOf(450, output.outputQueueLeadMs.coerceAtMost(1500) + 100)) * 1000L
        )
    }

    fun position(): Long {
        val p = current
        return p.timelineAtHostUs(Clock.nowUs().toDouble()).roundToLong().coerceAtLeast(p.positionUs)
    }
}
