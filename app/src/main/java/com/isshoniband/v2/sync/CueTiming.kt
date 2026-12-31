package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import kotlin.math.*

/** 原录音的局部速度曲线。只保留短语音内的拐点，整首曲目和文件坐标不随每条录音复制。 */
@Serializable
data class CueTempo(val beat: Int, val bpm: Double, val slope: Double = 0.0)

@Serializable
data class CueTake(val phase: Double, val speeds: List<CueTempo>) {
    internal fun checkBounds() {
        require(phase >= 0 && phase < 1 && speeds.size in 1..100 && speeds.first().beat == 0)
        for ((i, s) in speeds.withIndex()) {
            val end = speeds.getOrNull(i + 1)?.beat ?: (s.beat + 1)
            require(s.beat in 0..99 && end > s.beat && s.bpm in 25.0..370.0 &&
                s.bpm + (end - s.beat) * s.slope in 25.0..370.0)
        }
    }

    companion object {
        internal fun record(grid: Grid, startUs: Double, lengthUs: Long, rate: Double = 1.0): CueTake {
            val start = grid.fractionalBeat(startUs)
            val first = floor(start).toLong()
            val end = ceil(grid.fractionalBeat(startUs + lengthUs * rate) - first).toInt().coerceIn(1, 99)
            val points = ArrayList<CueTempo>()
            val ratio = rate / grid.previewRate
            for (i in 0 until end) {
                val k = first + i
                val bpm = grid.speedAt(k) * ratio
                val slope = (grid.arrangement?.slope(k) ?: 0.0) * ratio
                val prev = points.lastOrNull()
                if (prev == null || prev.slope != slope || abs(prev.bpm + (i - prev.beat) * slope - bpm) > 1e-7)
                    points.add(CueTempo(i, bpm, slope))
            }
            return CueTake(start - first, points)
        }
    }
}

/** 换算本机正在看的谱位。严格、对拍用房间微秒，自由播放用文件微秒作为输入。 */
internal fun VideoAudio?.cueUs(time: Double, strict: TrackTiming): Double = when {
    this == null || timing == strict -> time
    timing == null -> strict.scoreAt(time)
    else -> strict.scoreAt(timing.at(time))
}

internal fun VideoAudio?.cuePlaying(room: RoomPlan) = if (this != null && timing == null) plan.isPlaying else room.isPlaying

/** 语音、字幕分别使用同一规则。换轮从新入口开始，移拍跳过的半句不会突然冒出来。 */
internal class CueGate {
    private var lastPlan: RoomPlan? = null
    private var lastVideo: VideoAudio? = null
    private var turn = Long.MIN_VALUE
    private var entry = 0L
    private var lastEnd = Double.NaN

    fun at(plan: RoomPlan, cycle: Long, video: VideoAudio?, strict: TrackTiming, start: Double, end: Double): Long {
        if (lastPlan !== plan || turn != cycle || lastVideo !== video) {
            val origin = if (video != null && video.timing == null) video.cueEntryUs else plan.turnStart(cycle)
            val nominal = video.cueUs(origin.toDouble(), strict).roundToLong()
            val jumped = lastVideo !== video && lastEnd.isFinite() && abs(start - lastEnd) > 75_000.0
            entry = when {
                // 从超前的对拍回到同步，不能短时间内把刚刚听过的一句再播一次。
                jumped && lastPlan === plan && turn == cycle && video == null ->
                    maxOf(nominal, start.toLong(), lastEnd.toLong())
                jumped && lastPlan === plan && turn == cycle -> maxOf(nominal, start.toLong())
                jumped && lastVideo?.timing == null && lastVideo != null && video?.timing != null ->
                    maxOf(nominal, start.toLong())
                else -> nominal
            }
            lastPlan = plan
            lastVideo = video
            turn = cycle
        }
        lastEnd = end
        return entry
    }
}

internal data class CueMoment(val grid: Grid, val position: Double, val playing: Boolean, val rate: Double,
                              val recordingPosition: Double = position) {
    fun markAt(mark: SongBookmark): Pair<SongBookmark, Double> {
        val pos = position.coerceAtLeast(0.0)
        val k = grid.beatAt(pos.toLong()).coerceAtLeast(0L)
        val bar = grid.barOf(k)
        if (bar !in 1..1_000_000) return mark.copy(positionMs = pos.toLong() / 1000, bar = null, beat = null) to 0.0
        val phase = (grid.fractionalBeat(pos) - k).coerceIn(0.0, .999999999)
        return mark.copy(positionMs = pos.toLong() / 1000, bar = bar.toInt(), beat = grid.posInBar(k) + 1) to phase
    }
}

/** 快速录音即使暂停也锚定按下的拍位，保留拍内小数，后续可在编辑器重新定位。 */
internal fun CueMoment.personalCue(id: String): Cue {
    val (mark, phase) = markAt(SongBookmark(id, 0))
    return Cue(mark, phase = phase)
}

/** 同一份时钟用于跟播录音和在此处添加提示。 */
internal fun cueMoment(room: RoomPlan, video: VideoAudio?, strict: TrackTiming, localUs: Double, hostUs: Double): CueMoment {
    val free = video != null && video.timing == null
    val play = if (free) video!!.plan else room
    val t = play.videoTimeUs(if (free) localUs else hostUs)
    val position = video.cueUs(t, strict)
    val rate = if (free) 1.0 / strict.rate else 1.0
    return CueMoment(room.grid, position, play.isPlaying, rate,
        if (video?.timing != null && room.grid.variableTempo) t else position)
}

/** 由输出时间先求当前乐谱拍位，再沿录制时的实际速度曲线找原音。毫秒提前量只移动触发点。 */
internal class CueWarp(private val grid: Grid, private val anchorUs: Long, private val take: CueTake) {
    private val start = grid.fractionalBeat(anchorUs.toDouble())
    private val points = take.speeds
    private val stamps = DoubleArray(points.size)
    init {
        take.checkBounds()
        stamps[0] = -span(points[0], take.phase)
        for (i in 1 until points.size) {
            stamps[i] = stamps[i - 1] + span(points[i - 1], (points[i].beat - points[i - 1].beat).toDouble())
        }
    }
    private fun span(s: CueTempo, x: Double): Double {
        if (s.slope == 0.0) return x * (60e6 / s.bpm)
        // 最后一个渐变只记录到语音结束。已走出曲线时继续单调递增，不能回到音频内部。
        val limit = if (s.slope < 0) (25.0 - s.bpm) / s.slope else (370.0 - s.bpm) / s.slope
        val n = x.coerceAtMost(limit)
        return 60e6 * ln1p(n * s.slope / s.bpm) / s.slope + (x - n) * 60e6 / (s.bpm + n * s.slope)
    }
    // 在整拍分界处可能有瞬时变速。仅跨过分界的音频块需要逐采样换算。
    fun crossesBeat(from: Double, to: Double): Boolean {
        if (!grid.variableTempo && points.size == 1) return false
        val a = grid.fractionalBeat(anchorUs + from)
        val b = grid.fractionalBeat(anchorUs + to)
        return floor(a) != floor(b) || floor(a - start + take.phase) != floor(b - start + take.phase)
    }
    fun originalUs(elapsed: Double): Double {
        if (elapsed <= 0.0) return elapsed
        val b = take.phase + (grid.fractionalBeat(anchorUs + elapsed) - start)
        var lo = 0
        var hi = points.size
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (points[mid].beat <= b) lo = mid else hi = mid
        }
        return stamps[lo] + span(points[lo], b - points[lo].beat)
    }
}
