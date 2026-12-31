package com.isshoniband.v2.audio

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.VideoAudio
import com.isshoniband.v2.sync.TrackTiming
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 暂停时定位和播放时取样共用相同的房间时间到本机分轨帧的换算。 */
internal fun trackFrameAt(timelineUs: Double, offsetUs: Long, sampleRate: Int): Double =
    (timelineUs + offsetUs) * sampleRate / 1_000_000.0

/**
 * 排练播放器：本机唯一的音频输出。分轨音乐 + 节拍器 click 混在同一条 AudioTrack 里。
 *
 * ## 为什么混在一条轨道里
 * 两条 AudioTrack 各有各的缓冲和启动延迟，节拍器和音乐在同一台手机上就可能错开。
 * 混在一起后，同一台设备上二者在样本级别对齐，不可能互相漂。
 *
 * ## 怎么跟房间对齐（动态校准）
 * 轨道从进房间起一直在跑（没东西放就写静音）。渲染线程每 5ms 写一块，写之前先算：
 * 1. 这一块第一帧「真正出声」的时刻 —— 用 AudioTrack.getTimestamp() 换算，已经包含了系统报告的输出延迟；
 * 2. 加上本机的延迟补偿（蓝牙等系统没报准的额外延迟）= 耳朵听到这一帧的时刻；
 * 3. 用房间计划 [RoomPlan] 算出这一刻耳朵应该听到的时间轴位置 T；
 * 4. 节拍器：把落在这一块里的拍点直接合成进去；
 * 5. 音乐：文件里应该在放的帧 D = T + 音轨对齐偏移。和实际读到的位置比：
 *    - 差 1ms 以内不管；
 *    - 差 30ms 以内用 ±0.4% 以内的微调速度慢慢追（听不出来）；
 *    - 更大（起播、改偏移、断续）就直接补静音或跳帧，起播时提前定位、精确卡在应进的那一帧。
 *
 * 所以：任意时刻按播放、中途进房、改对齐偏移，都不需要特殊处理，每一块都会自己算对。
 */
class RehearsalPlayer {
    private val outputLock = Any()
    // 输出路由完全交由 Android。只在实际建轨、写入失败时重建 AudioTrack。
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var recovery = 0
    private val recover = Runnable {
        if (!running) {
            stopOutput()
            startOutput(rate)
        }
    }
    private val issue = MutableStateFlow<Unit?>(null)
    internal val outputIssue = issue.asStateFlow()
    private val decodeFailure = MutableStateFlow(false)
    internal val decodeFailed = decodeFailure.asStateFlow()

    /** 播放器从哪里拿房间计划和时钟偏移 */
    interface TimeBase {
        fun plan(): RoomPlan
        /** 本机单调时钟 − 主机单调时钟（微秒） */
        fun offsetUs(): Double
        /** 时钟是否可信；不可信时只出静音 */
        fun ready(): Boolean
        /** 仅改变本机文件。节拍和震动始终用房间计划。 */
        fun videoAudio(): VideoAudio? = null
    }

    @Volatile var timeBase: TimeBase? = null

    /** 本机延迟补偿（毫秒，≥0）：输出链路比系统报告的还慢多少 */
    @Volatile var audioOffsetMs: Int = 0

    /** 本条输出从写入至预计硬件播放的保守排队时间，未加用户补偿。 */
    @Volatile var outputQueueLeadMs: Int = 350
        private set

    /** 最近一块的排队时间，独立视频无须等全队的起播余量。 */
    @Volatile private var queuedUs: Long = 0
    internal val videoLeadUs: Long
        get() = if ((musicGain == 0f && !cueSheet.audible) || !running) 0L else queuedUs + audioOffsetMs * 1000L + 10_000L

    /** 原子切换时间原点和速度，避免在同一块混用两个定位点。 */
    @Volatile var trackTiming: TrackTiming = TrackTiming()

    @Volatile internal var cueSheet = CueSheet.empty
    // 一次只取一个监听快照。null 立即回到最新房间计划，绝不向外发布本机进度。
    @Volatile internal var monitor: CueMonitor? = null
    @Volatile var musicGain: Float = 1f
    @Volatile var accentEnabled = true
    @Volatile var clickCountOnly = false
    @Volatile var clickGain: Float = 1f

    /** 调试信息：最近一次音乐位置误差（毫秒，正 = 文件读得比应有的靠前） */
    @Volatile var lastMusicErrorMs: Double = 0.0
        private set

    /** 调试信息：getTimestamp 是否可用 */
    @Volatile var timestampOk: Boolean = false
        private set

    private val srcLock = Any()
    private var source: TrackSource? = null

    @Volatile private var running = false
    @Volatile private var track: AudioTrack? = null
    private var thread: Thread? = null
    private var rate = DEFAULT_RATE

    val isStarted: Boolean get() = running

    /** 当前分轨时长（微秒），没有分轨为 0 */
    val sourceDurationUs: Long get() = source?.durationUs ?: 0L

    fun start() {
        if (running || issue.value != null) return
        recovery = 0
        startOutput(rate)
    }

    /** 持续写入失败时提供就地重试，沿用房间时钟。 */
    internal fun retryOutput() {
        if (issue.value == null) return
        stopOutput()
        issue.value = null
        start()
    }

    /**
     * 换分轨（null = 取消选择）。采样率不同时会重建输出轨道（约 0.1 秒静音）。
     * 打开失败会抛异常，调用方负责提示。
     */
    fun setSource(file: File?) = setPreparedSource(file?.let { TrackSource.open(it) })

    internal fun setPreparedSource(newSrc: TrackSource?, timing: TrackTiming = TrackTiming()) {
        val old = synchronized(srcLock) {
            val o = source
            source = newSrc
            decodeFailure.value = newSrc?.decodeFailed == true
            trackTiming = timing
            phase.reset()
            parkedFrame = Long.MIN_VALUE
            o
        }
        old?.release()
        val wantRate = newSrc?.sampleRate ?: rate
        if (running && wantRate != rate) {
            stopOutput()
            rate = wantRate
            if (issue.value == null) startOutput(wantRate)
        } else if (!running) {
            rate = wantRate
        }
    }

    fun release() {
        stopOutput()
        synchronized(srcLock) {
            source?.release()
            source = null
        }
    }

    // ------------------------------------------------------------------

    private fun startOutput(sampleRate: Int) {
        rate = sampleRate
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        // 约 80ms 缓冲：够抗调度抖动，改参数后也能较快生效
        val bufferBytes = maxOf(if (minBuf > 0) minBuf * 2 else 0, sampleRate * 4 * 80 / 1000)
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "AudioTrack 创建失败", e)
            outputFailed()
            return
        }
        try {
            check(t.state == AudioTrack.STATE_INITIALIZED)
            outputQueueLeadMs = initialQueueMs(maxOf(bufferBytes / 4, t.bufferSizeInFrames), sampleRate)
            track = t
            running = true
            t.play()
            thread = Thread({
                try {
                    renderLoop(t, sampleRate)
                } catch (e: Exception) {
                    Log.w(TAG, "本机声音输出中断", e)
                } finally {
                    outputEnded(t)
                }
            }, "band-render").apply { start() }
        } catch (e: Exception) {
            Log.w(TAG, "无法启动本机声音", e)
            if (track === t) outputEnded(t)
            else {
                runCatching { t.release() }
                outputFailed()
            }
        }
    }

    private fun outputEnded(t: AudioTrack) {
        synchronized(outputLock) {
            if (track !== t || !running) return
            running = false
            outputFailed()
        }
    }

    private fun outputFailed() {
        if (recovery < 3) {
            main.postDelayed(recover, 250L shl recovery++)
        } else {
            issue.value = Unit
        }
    }

    private fun stopOutput() {
        val t = synchronized(outputLock) {
            running = false
            val previous = track
            track = null
            previous
        }
        main.removeCallbacks(recover)
        runCatching { t?.pause() }
        runCatching { t?.flush() }
        try { thread?.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        thread = null
        runCatching { t?.release() }
        timestampOk = false
    }

    // ---------------- 渲染线程 ----------------

    /** 分轨已请求定位到的帧（停着时预先定位，按播放后可以立刻精确出声） */
    private var parkedFrame = Long.MIN_VALUE
    private val phase = FrameStepper()
    private val fileTiming = TrackTiming()

    private class Voice(var buf: FloatArray, var pos: Int, var delay: Int)

    private fun renderLoop(t: AudioTrack, sampleRate: Int) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        } catch (_: Exception) {
        }
        val n = sampleRate / 200                       // 5ms 一块
        val mix = FloatArray(n * 2)
        val segment = FloatArray(n * 2)
        val out = ShortArray(n * 2)
        val srcBuf = ShortArray((n * 12 + 64) * 2)     // 对拍最大比例 325 / 30 × 1.05，双声道
        val scratch = ShortArray(4096)
        val synth = ClickSynth(sampleRate)
        val voices = ArrayList<Voice>(4)
        val ts = AudioTimestamp()
        val dtUs = 1_000_000.0 / sampleRate

        var written = 0L
        var tsFrame = -1L
        var tsNs = 0L
        var lastTsQuery = 0L
        var lastEpoch = Long.MIN_VALUE
        val clock = RenderClock()
        val clicks = ClickCursor()
        var lastTurn = Long.MIN_VALUE
        var musicWasSilent = true
        val videoClock = RenderClock()
        var previousVideo: RoomPlan? = null
        var wasMonitoring = false
        val cueCursor = CueCursor()

        val stableFrames = sampleRate * 2L
        while (running && track === t) {
            synchronized(srcLock) {
                if (source?.decodeFailed == true && !decodeFailure.value) decodeFailure.value = true
            }
            java.util.Arrays.fill(mix, 0f)
            val now = System.nanoTime()

            // 1) 这块第一帧真正出声的时刻
            if (now - lastTsQuery > 100_000_000L) {
                lastTsQuery = now
                val ok = try {
                    t.getTimestamp(ts)
                } catch (_: Exception) {
                    false
                }
                if (ok && ts.framePosition > 0 && ts.framePosition <= written &&
                    now - ts.nanoTime in -500_000_000L..500_000_000L) {
                    tsFrame = ts.framePosition
                    tsNs = ts.nanoTime
                    timestampOk = true
                }
            }
            val presentNs: Double = if (tsFrame >= 0 && now - tsNs <= 500_000_000L) {
                tsNs + (written - tsFrame) * 1e9 / sampleRate
            } else {
                // 还没拿到时间戳：按「缓冲里还没播的帧数」估算（不含硬件延迟，误差由延迟补偿兜）
                timestampOk = false
                val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                val queued = (written - head) and 0xFFFFFFFFL
                now + queued.coerceAtMost(t.bufferSizeInFrames.toLong()) * 1e9 / sampleRate
            }

            val rawQueueUs = (presentNs - now) / 1000.0
            var peak = queuePeakMs(outputQueueLeadMs, rawQueueUs)
            val tb = timeBase
            val local = monitor
            val plan = local?.plan ?: tb?.plan()
            val ready = local != null || tb?.ready() == true
            queuedUs = rawQueueUs.roundToLong().coerceIn(0L, 1_500_000L)
            val snapshot = if (local == null) tb?.videoAudio() else null
            val strict = local?.timing ?: trackTiming
            val video = snapshot?.plan
            val alignment = snapshot?.timing
            val roomMusic = video == null || alignment != null
            val switching = wasMonitoring != (local != null)
            wasMonitoring = local != null
            val changed = previousVideo !== video || switching
            if (switching) {
                clock.reset()
                lastEpoch = Long.MIN_VALUE
                voices.clear()
            }
            if (changed) {
                videoClock.reset()
                musicWasSilent = true
                previousVideo = video
                synchronized(srcLock) {
                    phase.reset()
                    parkedFrame = Long.MIN_VALUE
                }
            }

            var framesBeforeStop = n
            if (tb != null && plan != null && ready && plan.isPlaying) {
                // 2) 耳朵听到这一帧的本机时刻 → 主机时刻 → 3) 时间轴位置
                val estimateUs = presentNs / 1000.0 + audioOffsetMs * 1000.0 - (if (local != null) 0.0 else tb.offsetUs())
                val firstHostUs = clock.blockStart(plan, estimateUs, n * dtUs, now)
                if (local != null) framesBeforeStop = local.framesUntilStop(firstHostUs, n, dtUs)
                peak = queuePeakMs(peak, rawQueueUs + (firstHostUs - estimateUs))
                val window = plan.loop
                val g = plan.grid
                var begin = 0
                while (begin < n) {
                    val hostUs = firstHostUs + begin * dtUs
                    val turn = plan.turnAt(hostUs)
                    val t0 = plan.timelineAtHostUs(hostUs)
                    // 一块 PCM 可能跨过 B。切成两段，后段从下一轮的预备拍或 A 开始。
                    val frames = if (window == null) n - begin else
                        ceil((window.endUs - t0) / dtUs).toInt().coerceIn(1, n - begin)
                    val t1 = minOf(t0 + frames * dtUs, window?.endUs?.toDouble() ?: Double.MAX_VALUE)
                    val newPlan = plan.epoch != lastEpoch
                    val wrapped = !newPlan && window != null && turn != lastTurn
                    if (newPlan || wrapped) {
                        if (newPlan) voices.clear()
                        lastEpoch = plan.epoch
                        lastTurn = turn
                    }
                    clicks.render(plan, turn, newPlan || wrapped, t0, t1, clickCountOnly) { k, bt ->
                        val buf = if (accentEnabled && g.isDownbeat(k)) synth.accent else synth.normal
                        val off = ((bt - t0) / dtUs).roundToInt().coerceIn(0, frames - 1)
                        if (voices.size >= 4) voices.removeAt(0)
                        voices.add(Voice(buf, 0, begin + off))
                    }
                    if (roomMusic) synchronized(srcLock) {
                        val src = source
                        if (src != null) {
                            if (newPlan || wrapped || musicWasSilent) phase.reset()
                            val entryUs = plan.musicEntry(turn)
                            val timing = alignment ?: strict
                            val from = fileFrameFor(entryUs.toDouble(), src, timing)
                            val wanted = fileFrameFor(maxOf(t0, entryUs.toDouble()), src, timing)
                            if (configureLoop(src, plan) || changed && abs(src.nextFrame - wanted) > sampleRate / 40) {
                                parkedFrame = Long.MIN_VALUE
                                park(src, wanted)
                            } else if (wrapped) {
                                parkedFrame = Long.MIN_VALUE
                                if (src.restartWindow(scratch)) parkedFrame = from else park(src, from)
                            }
                            val target = if (begin == 0) mix else segment
                            if (begin != 0) target.fill(0f)
                            val played = renderMusic(src, plan, entryUs, t0, dtUs, frames, target, srcBuf, scratch, musicWasSilent, timing)
                            if (begin != 0) target.copyInto(mix, begin * 2, 0, frames * 2)
                            musicWasSilent = !played
                        }
                    }
                    if (roomMusic) cueCursor.mix(local?.sheet ?: cueSheet, mix, begin, frames, plan, turn, snapshot, strict, t0, dtUs)
                    begin += frames
                }
            } else {
                clock.reset()
                voices.clear()
                lastEpoch = Long.MIN_VALUE
                if (roomMusic) musicWasSilent = true
                // 停着：把分轨预先定位到下次开始的地方
                if (plan != null && roomMusic) {
                    synchronized(srcLock) {
                        source?.let {
                            if (configureLoop(it, plan)) parkedFrame = Long.MIN_VALUE
                            park(it, fileFrameFor(plan.positionUs.toDouble(), it, alignment ?: strict))
                        }
                    }
                }
            }

            // 文件微秒直接映射 PCM。独立开关不清空 AudioTrack，不中断已排队的节拍。
            if (video != null && alignment == null) {
                val t0 = if (video.isPlaying) {
                    val audibleUs = presentNs / 1000.0 + audioOffsetMs * 1000.0
                    video.timelineAtHostUs(videoClock.blockStart(video, audibleUs, n * dtUs, now))
                } else video.positionUs.toDouble()
                synchronized(srcLock) {
                    source?.let { src ->
                        if (changed || !video.isPlaying) {
                            if (src.configureWindow(0L, 0L)) parkedFrame = Long.MIN_VALUE
                            val wanted = fileFrameFor(maxOf(video.positionUs.toDouble(), t0), src, fileTiming)
                            if (!video.isPlaying || abs(src.nextFrame - wanted) > sampleRate / 40) park(src, wanted)
                        }
                        if (video.isPlaying) {
                            musicWasSilent = !renderMusic(src, video, video.musicFromUs, t0, dtUs,
                                n, mix, srcBuf, scratch, musicWasSilent, fileTiming)
                        }
                    }
                }
                if (video.isPlaying) cueCursor.mix(cueSheet, mix, 0, n, video, 0L, snapshot, strict, t0, dtUs)
            }

            if (peak > outputQueueLeadMs && track === t) outputQueueLeadMs = peak

            // click 叠加
            val cg = clickGain
            if (voices.isNotEmpty()) {
                val it = voices.iterator()
                while (it.hasNext()) {
                    val v = it.next()
                    var i = v.delay
                    v.delay = 0
                    while (i < n && v.pos < v.buf.size) {
                        val s = v.buf[v.pos++] * cg
                        mix[i * 2] += s
                        mix[i * 2 + 1] += s
                        i++
                    }
                    if (v.pos >= v.buf.size) it.remove()
                }
            }

            // 提前写入的队列同样在试听终点截断，UI 即使掉帧也不会多响一拍。
            if (framesBeforeStop < n) mix.fill(0f, framesBeforeStop * 2)
            for (i in 0 until n * 2) {
                out[i] = (Gain.softClip(mix[i]) * 32767f).toInt().toShort()
            }
            val w = try {
                t.write(out, 0, n * 2)
            } catch (e: Exception) {
                Log.w(TAG, "write 失败：${e.message}")
                -1
            }
            if (w <= 0) break
            written += w / 2
            if (written >= stableFrames && recovery != 0) recovery = 0
            var pos = w
            while (pos < out.size && running && track === t) {
                val extra = t.write(out, pos, out.size - pos)
                if (extra <= 0) return
                written += extra / 2
                pos += extra
            }
        }
    }

    private fun fileFrameFor(timelineUs: Double, src: TrackSource, timing: TrackTiming = trackTiming): Long =
        trackFrameAt(timing.at(timelineUs), 0L, src.sampleRate).roundToLong()
            .coerceAtLeast(0L)

    private fun configureLoop(src: TrackSource, plan: RoomPlan): Boolean {
        val w = plan.loop ?: return src.configureWindow(0L, 0L)
        return src.configureWindow(fileFrameFor(plan.turnStart(1).toDouble(), src), fileFrameFor(w.endUs.toDouble(), src))
    }

    private fun park(src: TrackSource, frame: Long) {
        if (parkedFrame == frame) return
        src.requestSeek(frame)
        parkedFrame = frame
    }

    /**
     * 把音乐写进 mix。返回这一块是否真的出了音乐（用于下一块决定要不要淡入）。
     */
    private fun renderMusic(
        src: TrackSource,
        plan: RoomPlan,
        entryUs: Long,
        t0: Double,
        dtUs: Double,
        n: Int,
        mix: FloatArray,
        srcBuf: ShortArray,
        scratch: ShortArray,
        wasSilent: Boolean,
        timing: TrackTiming = trackTiming
    ): Boolean {
        val sr = src.sampleRate
        val frameRate = timing.rateAt(t0, dtUs * n)
        val bigTol = sr * 30 / 1000                 // 30ms
        val deadband = sr / 1000                    // 1ms
        val seekLead = sr * 250L / 1000             // 定位时提前 250ms，等时间轴追上
        val maxWait = sr * 600L / 1000

        // 发布时间早于实际起播，先静音并把文件定位到预备小节的开头
        var start = ceil((entryUs - t0) / dtUs).toInt().coerceAtLeast(0)
        if (start >= n) {
            park(src, fileFrameFor(entryUs.toDouble(), src, timing))
            return false
        }

        // 输出第 start 帧时，文件里应当在放的帧
        var desired = trackFrameAt(timing.at(t0 + start * dtUs), 0L, sr)
        if (desired < 0) {
            // 本机文件开头比时间轴晚（对齐偏移为负）：先静音，等到文件开头
            val lead = ceil(-desired / frameRate).toInt()
            if (lead >= n - start) {
                park(src, 0L)
                return false
            }
            start += lead
            desired += lead * frameRate
        }
        if (src.durationFrames > 0 && desired >= src.durationFrames) return false
        if (src.isDrained) {
            // 已经放完；如果往回调了对齐偏移，重新定位
            if (desired < src.nextFrame - bigTol) {
                src.requestSeek(desired.roundToLong() + seekLead)
            }
            return false
        }

        if (!src.isReady) {
            // 还在定位：目标太离谱就重新定位
            val p = src.pendingFrame.toDouble()
            if (plan.loop == null && (p < desired - (if (timing !== trackTiming) sr / 4 else deadband) || p > desired + maxWait)) {
                src.requestSeek(desired.roundToLong() + seekLead)
                parkedFrame = Long.MIN_VALUE
            }
            return false
        }
        parkedFrame = Long.MIN_VALUE

        val e = src.nextFrame + phase.fraction - desired              // >0：文件读得太靠前（要等），<0：落后（要追）
        lastMusicErrorMs = e * 1000.0 / sr
        val outN0 = n - start

        if (e > maxWait) {
            src.requestSeek(desired.roundToLong() + seekLead)
            return false
        }
        if (e >= bigTol || (e > 0 && wasSilent)) {
            // 精确卡点：静音 e 帧后从文件当前位置开始放（起播 / 刚定位 / 偏移改大）
            val wait = (e / frameRate).roundToInt()
            if (wait >= outN0) return false
            start += wait
            return copyMusic(src, start, n - start, frameRate, mix, srcBuf, true)
        }
        if (e <= -bigTol) {
            val behind = (-e).roundToInt()
            if (behind < src.available() && behind < sr / 2) {
                src.skip(behind, scratch)
                return copyMusic(src, start, outN0, frameRate, mix, srcBuf, true)
            }
            src.requestSeek(desired.roundToLong() + seekLead)
            return false
        }

        // 小误差：微调读取速度，最多 ±1 帧 / 200 帧（0.5%），听不出音高变化
        var speed = frameRate
        if (outN0 >= 40 && abs(e) > deadband) {
            val maxAdj = (outN0 / 200).coerceAtLeast(1)
            val adj = (abs(e) / 20.0).roundToInt().coerceIn(1, maxAdj)
            speed += (if (e > 0) -adj else adj).toDouble() / outN0
        }
        return copyMusic(src, start, outN0, speed, mix, srcBuf, wasSilent)
    }

    /** 按连续相位读取，跨块保留插值需要的相邻帧。 */
    private fun copyMusic(
        src: TrackSource,
        start: Int,
        outN: Int,
        speed: Double,
        mix: FloatArray,
        srcBuf: ShortArray,
        fadeIn: Boolean
    ): Boolean {
        if (outN <= 0) return false
        val ch = src.channels.coerceAtLeast(1)
        if (fadeIn) phase.reset()
        val fraction = phase.fraction
        val consume = phase.advance(outN, speed)
        val needed = if (fraction == 0.0 && speed == 1.0) outN else
            maxOf(consume, (fraction + (outN - 1) * speed).toInt() + 2)
        val got = src.read(srcBuf, needed.coerceAtMost(srcBuf.size / ch), consume)
        if (got <= 0) return false
        val gain = musicGain
        val fadeLen = 96
        val count = if (got >= consume) outN else ceil((got - fraction) / speed).toInt().coerceIn(0, outN)
        if (got < consume) phase.reset()
        for (i in 0 until count) {
            val pos = fraction + i * speed
            val i0 = pos.toInt().coerceAtMost(got - 1)
            val i1 = (i0 + 1).coerceAtMost(got - 1)
            val frac = (pos - i0).toFloat()
            var l: Float
            var r: Float
            if (ch == 1) {
                val a = srcBuf[i0] / 32768f
                val b = srcBuf[i1] / 32768f
                l = a + (b - a) * frac
                r = l
            } else {
                val al = srcBuf[i0 * ch] / 32768f
                val bl = srcBuf[i1 * ch] / 32768f
                val ar = srcBuf[i0 * ch + 1] / 32768f
                val br = srcBuf[i1 * ch + 1] / 32768f
                l = al + (bl - al) * frac
                r = ar + (br - ar) * frac
            }
            var gg = gain
            if (fadeIn && i < fadeLen) gg *= i.toFloat() / fadeLen
            val o = (start + i) * 2
            mix[o] += l * gg
            mix[o + 1] += r * gg
        }
        return true
    }

    companion object {
        private const val TAG = "IsshoniPlayer"
        const val DEFAULT_RATE = 48_000
    }
}
