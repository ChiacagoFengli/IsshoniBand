package com.isshoniband.v2.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** 保留原文件。导入和播放走同一个解码路径，首个有效 PCM 块也用来验证设备支持。 */
class AudioDecoder : Closeable {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var firstPts = 0L
    private var skipUntil: Long? = null
    private var primed: ShortArray? = null
    private var encoding = AudioFormat.ENCODING_PCM_16BIT
    private var initialized = false
    var sampleRate = 0
        private set
    var channels = 0
        private set
    var durationUs = 0L
        private set
    // 音频帧的上界与可定位的画面终点分开，避免把无声片尾算进循环的 PCM。
    var mediaDurationUs = 0L
        private set
    var hasVideo = false
        private set
    var canShowVideo = false
        private set

    fun open(fd: FileDescriptor) {
        try {
            extractor.setDataSource(fd)
        } catch (e: Exception) {
            throw IllegalArgumentException("无法读取文件，请检查格式和文件是否完整", e)
        }
        var track = -1
        var video = -1
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (track < 0 && mime.startsWith("audio/")) track = i
            if (!hasVideo && mime.startsWith("video/")) {
                hasVideo = true
                video = i
                canShowVideo = runCatching {
                    f.getInteger(MediaFormat.KEY_WIDTH) > 0 && f.getInteger(MediaFormat.KEY_HEIGHT) > 0 &&
                        MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f) != null
                }.getOrDefault(false)
            }
        }
        require(track >= 0) { "文件中没有音轨，请选带声音的音频或视频" }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        firstPts = extractor.sampleTime.takeUnless { it == -1L } ?: 0L
        fun length(index: Int) = runCatching {
            extractor.getTrackFormat(index).getLong(MediaFormat.KEY_DURATION)
        }.getOrDefault(0L).validDuration()
        durationUs = length(track)
        val videoUs = if (canShowVideo) length(video) else 0L
        val videoStart = if (videoUs == 0L) null else runCatching {
            // 不在正在解码的音轨上切换选轨，以免改变第一帧。
            val probe = MediaExtractor()
            try {
                probe.setDataSource(fd)
                probe.selectTrack(video)
                probe.sampleTime.takeUnless { it == -1L }
            } finally { probe.release() }
        }.getOrNull()
        val fallback = if (durationUs == 0L || (canShowVideo && videoUs == 0L)) runCatching {
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(fd)
                val ms = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                if (ms != null && ms in 1..MAX_MEDIA_US / 1000L) ms * 1000L else 0L
            } finally { reader.release() }
        }.getOrDefault(0L) else 0L
        mediaDurationUs = mediaEndUs(durationUs, firstPts, videoUs, videoStart, fallback)
        try {
            sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            primed = nextPcm() ?: error("没有可播放的音频数据")
            initialized = true
        } catch (e: Exception) {
            throw IllegalArgumentException("本机无法解码 $mime，请换用其他编码的音轨", e)
        }
    }

    /** 以文件第一帧音频为零点，画面也使用同一原点。 */
    fun seekTo(us: Long) {
        if (us <= 0 && primed != null) return
        val target = firstPts + us.coerceAtLeast(0)
        extractor.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec?.flush()
        primed = null
        inputDone = false
        outputDone = false
        skipUntil = target
    }

    fun decodeChunk(): ShortArray? {
        primed?.let { primed = null; return it }
        return nextPcm()
    }

    private fun nextPcm(): ShortArray? {
        val c = codec ?: return null
        var idleSince = System.nanoTime()
        while (!outputDone && !Thread.currentThread().isInterrupted) {
            check(System.nanoTime() - idleSince < 5_000_000_000L) { "音频解码超时" }
            if (!inputDone) {
                val input = c.dequeueInputBuffer(2_000)
                if (input >= 0) {
                    val buf = checkNotNull(c.getInputBuffer(input))
                    buf.clear()
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) {
                        c.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        c.queueInputBuffer(input, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = c.dequeueOutputBuffer(info, 2_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = c.outputFormat
                val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                require(rate in 8000..192000 && ch in 1..2) { "仅支持单声道或立体声" }
                require(!initialized || (sampleRate == rate && channels == ch)) { "音轨中途改变了采样格式" }
                sampleRate = rate
                channels = ch
                encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    else AudioFormat.ENCODING_PCM_16BIT
            } else if (index >= 0) {
                try {
                    outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.size == 0 || info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) continue
                    val buf = checkNotNull(c.getOutputBuffer(index))
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val data = toShorts(buf.slice().order(ByteOrder.nativeOrder()))
                    require(channels in 1..2 && sampleRate in 8000..192000 && data.size % channels == 0)
                    val trim = skipUntil?.let { target ->
                        ((target - info.presentationTimeUs).toDouble() * sampleRate / 1_000_000)
                            .roundToInt().coerceIn(0, data.size / channels) * channels
                    } ?: 0
                    idleSince = System.nanoTime()
                    if (trim >= data.size) continue
                    skipUntil = null
                    return if (trim == 0) data else data.copyOfRange(trim, data.size)
                } finally {
                    c.releaseOutputBuffer(index, false)
                }
            }
        }
        return null
    }

    private fun toShorts(buf: ByteBuffer): ShortArray = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> ShortArray(buf.remaining() / 2).also { buf.asShortBuffer().get(it) }
        AudioFormat.ENCODING_PCM_FLOAT -> ShortArray(buf.remaining() / 4) {
            (buf.float.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
        AudioFormat.ENCODING_PCM_8BIT -> ShortArray(buf.remaining()) { (((buf.get().toInt() and 255) - 128) shl 8).toShort() }
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> ShortArray(buf.remaining() / 3) {
            buf.get()
            buf.short
        }
        AudioFormat.ENCODING_PCM_32BIT -> ShortArray(buf.remaining() / 4) { (buf.int shr 16).toShort() }
        else -> error("不支持的 PCM 格式")
    }

    override fun close() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { extractor.release() }
    }

    companion object {
        fun validate(file: File): Boolean = file.inputStream().use { stream ->
            AudioDecoder().use { d ->
                d.open(stream.fd)
                d.hasVideo && !d.canShowVideo
            }
        }
    }
}
