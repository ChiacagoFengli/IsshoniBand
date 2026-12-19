package com.isshoniband.v2.audio

import android.util.Log
import java.io.File
import java.io.FileInputStream

/**
 * 一个分轨文件的解码源：解码线程 → 环形缓冲 → 由播放器的渲染线程读取。
 *
 * 定位协议（渲染线程和解码线程之间，不加锁）：
 * 1. 渲染线程调用 [requestSeek]（帧号），seek 代次 +1；
 * 2. 解码线程在下一轮循环看到代次变化 → 解码器精确定位、清空缓冲、记下这一代已就绪；
 * 3. 渲染线程看到 [isReady] 后才开始读，第一帧就是请求的那一帧。
 *
 * 只有解码线程写缓冲、只有渲染线程读缓冲，清空由写方做，避免旧数据混进来。
 */
class TrackSource private constructor(
    private val stream: FileInputStream,
    private val decoder: AudioDecoder
) {
    val canShowVideo = decoder.canShowVideo
    val videoUnavailable = decoder.hasVideo && !decoder.canShowVideo
    val sampleRate: Int = decoder.sampleRate
    val channels: Int = decoder.channels
    val durationFrames: Long = decoder.durationUs * decoder.sampleRate / 1_000_000L
    val durationUs: Long = decoder.mediaDurationUs

    private val ring = PcmRingBuffer(sampleRate * 2, channels)
    // 解码线程在读到 B 时立即把下一轮 A 的样本接在缓冲后面。
    // 消费线程只在房间时钟真正跨过 B 时才允许读取下一轮。
    private data class Window(val from: Long, val until: Long)
    @Volatile private var window: Window? = null
    private var cache: ShortArray? = null

    @Volatile private var running = true
    @Volatile private var requestedGen = 0
    @Volatile private var requestedFrame = 0L
    @Volatile private var handledGen = -1
    @Volatile private var eof = false
    @Volatile internal var decodeFailed = false
        private set

    /** 渲染线程专用：下一次 read 读到的文件帧号 */
    var nextFrame = 0L
        private set

    private val thread = Thread({
        try {
            decodeLoop()
        } catch (e: Exception) {
            if (running) {
                decodeFailed = true
                Log.w(TAG, "音轨解码已停止：${e.message}")
            }
            eof = true
        } finally {
            decoder.close()
            runCatching { stream.close() }
        }
    }, "band-decode").apply {
        priority = Thread.NORM_PRIORITY + 1
        start()
    }

    /** 当前缓冲里的数据是否属于最近一次定位请求 */
    val isReady: Boolean get() = handledGen == requestedGen

    /** 最近一次定位请求的目标帧（未就绪时也有效） */
    val pendingFrame: Long get() = requestedFrame

    /** 解码已到文件尾且缓冲读空 */
    val isDrained: Boolean get() = isReady && eof && ring.available() == 0

    fun available(): Int = if (isReady) ring.available() else 0

    fun configureWindow(start: Long, end: Long): Boolean {
        val limit = if (durationFrames > 0) minOf(end, durationFrames) else end
        if (window?.from == start && window?.until == limit) return false
        if (limit <= start && window == null) return false
        window = if (limit > start) Window(start, limit) else null
        return true
    }

    /** 丢掉上一轮的舍入尾差；磁盘定位与等待都留给解码线程。 */
    fun restartWindow(scratch: ShortArray): Boolean {
        val w = window ?: return false
        val tail = w.until - nextFrame
        if (tail < 0 || tail > available() || skip(tail.toInt(), scratch) != tail.toInt()) return false
        nextFrame = w.from
        return true
    }

    /** 渲染线程调用：请求定位到某一帧 */
    fun requestSeek(frame: Long) {
        // 时长未知（元数据缺失）时不设上限
        val f = if (durationFrames > 0) frame.coerceIn(0L, durationFrames) else frame.coerceAtLeast(0L)
        val w = window
        requestedFrame = if (w == null) f else f.coerceIn(w.from, w.until - 1)
        nextFrame = requestedFrame
        requestedGen += 1
    }

    /** 渲染线程调用：读交织 PCM，返回实际帧数 */
    fun read(dst: ShortArray, frames: Int, advance: Int = frames): Int {
        if (!isReady) return 0
        val left = window?.let { (it.until - nextFrame).coerceAtLeast(0) } ?: Long.MAX_VALUE
        val n = ring.read(dst, minOf(left, frames.toLong()).toInt(), advance)
        nextFrame += minOf(n, advance)
        return n
    }

    /** 渲染线程调用：丢掉若干帧（追赶用），返回实际丢掉的帧数 */
    fun skip(frames: Int, scratch: ShortArray): Int {
        var left = frames
        var done = 0
        val step = scratch.size / channels
        while (left > 0) {
            val n = read(scratch, minOf(left, step))
            if (n <= 0) break
            left -= n
            done += n
        }
        return done
    }

    fun release() {
        running = false
        // 解码器始终由自己的线程释放，避免在 dequeue 时关闭。
        thread.interrupt()
    }

    private fun decodeLoop() {
        var cursor = 0L
        var cacheFilled = 0
        var w: Window? = null
        while (running) {
            val gen = requestedGen
            if (gen != handledGen) {
                w = window
                cursor = requestedFrame
                decoder.seekTo(cursor * 1_000_000L / sampleRate)
                ring.clear()
                eof = false
                cache = if (w != null && cursor == w.from && w.until - w.from <= sampleRate)
                    ShortArray((w.until - w.from).toInt() * channels) else null
                cacheFilled = 0
                handledGen = gen
                continue
            }
            if (eof || ring.freeSpace() < 4096) {
                sleepQuietly(3)
                continue
            }
            val shortLoop = cache
            if (w != null && cursor >= w.until) {
                cursor = w.from
                if (shortLoop == null || cacheFilled != shortLoop.size) {
                    decoder.seekTo(cursor * 1_000_000L / sampleRate)
                }
            }
            val cached = shortLoop != null && cacheFilled == shortLoop.size
            val chunk = if (cached) shortLoop else decoder.decodeChunk()
            if (requestedGen != gen) continue
            if (chunk == null && (w == null || cursor < w.until - sampleRate)) {
                eof = true
                continue
            }
            // 少量尾部编码填充可让声明时长略大于实际 PCM，总帧数以 A/B 为准。
            val samples = chunk ?: ShortArray(2048 * channels)
            val frames = minOf((samples.size / channels).toLong(), w?.let { it.until - cursor } ?: Long.MAX_VALUE).toInt()
            if (frames <= 0) continue
            if (!cached && shortLoop != null) {
                samples.copyInto(shortLoop, cacheFilled, 0, frames * channels)
                cacheFilled += frames * channels
            }
            var off = 0
            while (off < frames && running && requestedGen == gen) {
                val n = ring.write(samples, off, frames - off)
                if (n <= 0) sleepQuietly(2) else off += n
            }
            cursor += off
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    companion object {
        private const val TAG = "IsshoniSource"

        /** 打开文件；失败抛异常，由调用方提示 */
        fun open(file: File): TrackSource {
            val fis = FileInputStream(file)
            val d = AudioDecoder()
            try {
                d.open(fis.fd)
            } catch (e: Exception) {
                d.close()
                fis.close()
                throw e
            }
            return TrackSource(fis, d)
        }
    }
}
