package com.isshoniband.v2.video

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.io.File
import kotlin.concurrent.thread

internal fun scoreAspect(width: Int, height: Int, sarWidth: Int, sarHeight: Int, rotation: Int): Float {
    val pixel = if (sarWidth > 0 && sarHeight > 0) sarWidth.toFloat() / sarHeight else 1f
    val ratio = width.toFloat() * pixel / height
    return if (rotation % 180 == 0) ratio else 1f / ratio
}

internal fun scoreTarget(origin: Long, timeline: Double, offsetUs: Long, start: Long, end: Long) =
    (origin + timeline.toLong() + offsetUs).coerceIn(start, maxOf(start, end))

internal fun needsScoreSeek(previous: Long, target: Long, presented: Long?) =
    target - previous > 350_000L || (target < previous && (presented == null || target < presented))

/** Only the room audio clock advances the picture. The worker owns Surface and codec. */
internal class ScoreDecoder(
    private val file: File,
    private val surface: Surface,
    private val timeline: () -> Double,
    private val offsetUs: () -> Long,
    private val playing: () -> Boolean,
    private val onAspect: (Float) -> Unit,
    private val onFailure: () -> Unit
) {
    @Volatile private var closed = false
    private val main = Handler(Looper.getMainLooper())

    fun close() { closed = true }

    fun start() {
        thread(name = "ScoreDecoder") {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                decode(extractor)
            } catch (e: Exception) {
                if (!closed) {
                    Log.w("ScoreDecoder", "Could not display score", e)
                    main.post { if (!closed) onFailure() }
                }
            } finally {
                extractor.release()
                surface.release()
            }
        }
    }

    private fun decode(source: MediaExtractor) {
        fun track(prefix: String) = (0 until source.trackCount).firstOrNull {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true
        }
        val video = requireNotNull(track("video/"))
        val audioStart = track("audio/")?.let {
            source.selectTrack(it)
            val pts = source.sampleTime
            source.unselectTrack(it)
            pts.takeUnless { time -> time == -1L }
        }
        source.selectTrack(video)
        val first = source.sampleTime
        require(first != -1L)
        val format = source.getTrackFormat(video)
        fun int(key: String, fallback: Int) =
            if (format.containsKey(key)) format.getInteger(key) else fallback
        val width = int(MediaFormat.KEY_WIDTH, 0)
        val height = int(MediaFormat.KEY_HEIGHT, 0)
        require(width > 0 && height > 0)
        // Surface decoding applies the rotation itself. Only invert the display bounds here.
        val aspect = scoreAspect(
            int("crop-right", width - 1) - int("crop-left", 0) + 1,
            int("crop-bottom", height - 1) - int("crop-top", 0) + 1,
            int("sar-width", 1), int("sar-height", 1), int(MediaFormat.KEY_ROTATION, 0)
        )
        require(aspect.isFinite() && aspect > 0)
        main.post { if (!closed) onAspect(aspect) }
        val end = if (format.containsKey(MediaFormat.KEY_DURATION))
            first + format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1) - 1 else Long.MAX_VALUE
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)
        val codec = MediaCodec.createByCodecName(requireNotNull(name))
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
            render(source, codec, first, end, audioStart ?: first)
        } finally {
            codec.release()
        }
    }

    private fun render(source: MediaExtractor, codec: MediaCodec, first: Long, end: Long, origin: Long) {
        fun current() = scoreTarget(origin, timeline(), offsetUs(), first, end)
        var previous = current()
        source.seekTo(previous, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        var presented: Long? = null
        var pending = -1
        var finished = false
        var inputDone = false
        var drewFrame = false
        // While catching up from a key frame, retain only the most recent candidate.
        // Present it once the next PTS brackets the target, even across a long VFR gap.
        var candidate = -1
        var candidatePts = 0L
        var heldSince = 0L
        fun releaseCandidate(show: Boolean) {
            if (candidate < 0) return
            codec.releaseOutputBuffer(candidate, show)
            if (show) {
                drewFrame = true
                presented = candidatePts
            }
            candidate = -1
        }
        val info = MediaCodec.BufferInfo()
        while (!closed && surface.isValid) {
            val target = current()
            if (needsScoreSeek(previous, target, presented)) {
                codec.flush()
                source.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                pending = -1
                candidate = -1
                finished = false
                inputDone = false
                presented = null
            }
            previous = target
            if (finished) {
                check(drewFrame)
                Thread.sleep(30)
                continue
            }
            if (pending < 0) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(1_000)
                    if (index >= 0) {
                        val size = source.readSampleData(requireNotNull(codec.getInputBuffer(index)), 0)
                        if (size < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, size, source.sampleTime, 0)
                            source.advance()
                        }
                    }
                }
                pending = codec.dequeueOutputBuffer(info, 2_000)
                if (pending < 0) {
                    // Some decoders will not produce another frame while a buffer is held.
                    if (candidate >= 0 && SystemClock.elapsedRealtime() - heldSince >= 50)
                        releaseCandidate(true)
                    continue
                }
            }
            val frame = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (frame || eos) releaseCandidate(!frame || info.presentationTimeUs > target)
            if (frame && !eos && info.presentationTimeUs < target - 45_000) {
                candidate = pending
                candidatePts = info.presentationTimeUs
                heldSince = SystemClock.elapsedRealtime()
                pending = -1
                continue
            }
            // Hold the next frame at a pause, including on variable-frame-rate scores.
            if (frame && presented != null && info.presentationTimeUs > target) {
                Thread.sleep(if (playing()) 4L else 20L)
                continue
            }
            codec.releaseOutputBuffer(pending, frame)
            if (frame) {
                drewFrame = true
                presented = info.presentationTimeUs
            }
            pending = -1
            finished = eos
        }
    }
}
