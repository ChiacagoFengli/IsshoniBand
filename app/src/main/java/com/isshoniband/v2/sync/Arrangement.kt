package com.isshoniband.v2.sync

import kotlin.math.*

/** Compiled once per score, never expand a million measures into individual ticks. */
internal class ScoreArrangement(private val grid: Grid) {
    private data class Meter(val bar: Long, val k: Long, val count: Int)
    private data class Tempo(val k: Long, val us: Double, val bpm: Double, val target: Double, val span: Int) {
        val slope = if (span == 0) 0.0 else (target - bpm) / span
        private fun delta(x: Double) = if (slope == 0.0) x * (60e6 / bpm)
            else 60e6 * ln1p(x * slope / bpm) / slope
        val end = delta(span.toDouble())
        fun time(x: Double) = us + if (x <= span) delta(x) else end + (x - span) * (60e6 / target)
        fun beat(t: Double): Double {
            val elapsed = t - us
            return k + when {
                elapsed >= end -> span + (elapsed - end) * target / 60e6
                slope == 0.0 -> elapsed * bpm / 60e6
                else -> bpm * expm1(elapsed * slope / 60e6) / slope
            }
        }
        fun speed(index: Long) = if (index - k >= span) target else bpm + slope * (index - k)
    }

    private val meters = mutableListOf(Meter(1, 0, grid.beatsPerBar.coerceIn(1,12)))
    private val tempos = mutableListOf(Tempo(0, 0.0, grid.effectiveBpm, grid.effectiveBpm, 0))
    val errors = linkedMapOf<String, String>()
    private inline fun <T> List<T>.atOrBefore(accept: (T) -> Boolean): T {
        var lo = 0
        var hi = size
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (accept(this[mid])) lo = mid else hi = mid
        }
        return this[lo]
    }
    fun start(bar: Long): Long {
        val m = meters.atOrBefore { it.bar <= bar }
        return m.k + (bar - m.bar) * m.count
    }
    fun bar(k: Long): Long {
        val m = meters.atOrBefore { it.k <= k }
        return m.bar + Math.floorDiv(k - m.k, m.count.toLong())
    }
    fun meter(k: Long) = meters.atOrBefore { it.k <= k }.count
    fun timeFraction(k: Double): Double {
        if (k < 0) return k * (60e6 / tempos.first().bpm)
        val t = tempos.atOrBefore { it.k <= k }
        return t.time(k - t.k)
    }
    fun time(k: Long): Double {
        if (k < 0) return k * (60e6 / tempos.first().bpm)
        val t = tempos.atOrBefore { it.k <= k }
        return t.time((k - t.k).toDouble())
    }
    fun index(us: Double): Double = if (us < 0) us * tempos.first().bpm / 60e6
        else tempos.atOrBefore { it.us <= us }.beat(us)
    fun speed(k: Long) = tempos.atOrBefore { it.k <= k }.speed(k.coerceAtLeast(0))
    fun slope(k: Long): Double {
        val t = tempos.atOrBefore { it.k <= k }
        return if (k >= 0 && k < t.k + t.span) t.slope else 0.0
    }
    // 只取编排中实际生效的速度点，忽略无效标签和没有改变速度的重复标记。
    val speedChanges by lazy {
        tempos.mapIndexedNotNull { i, segment ->
            val before = if (i == 0) grid.effectiveBpm else tempos[i - 1].speed(segment.k)
            if (segment.target == before && (i == 0 || tempos[i - 1].slope == 0.0 ||
                    tempos[i - 1].let { segment.k >= it.k + it.span })) null
            else SpeedChange(segment.k, (segment.target * 100).roundToInt(), segment.span)
        }
    }
    init {
        // Merge musical and absolute events in chronological order. A time event must
        // still coincide with a beat after any earlier change (millisecond storage).
        val musical = grid.changes.filter { it.followsGrid }.sortedWith(compareBy({it.bar}, {it.beat}, {it.id}))
        val fixed = grid.changes.filterNot { it.followsGrid }.sortedWith(compareBy({it.positionMs},{it.id}))
        var i = 0
        var j = 0
        var persistent = meters[0].count
        var lastMeter = -1L
        var lastTempo = -1L
        while (i < musical.size || j < fixed.size) {
            val m = musical.getOrNull(i)
            val f = fixed.getOrNull(j)
            val mk = if (m == null) Long.MAX_VALUE else start(m.bar!!.toLong()) + m.beat!! - 1
            val us = f?.positionMs?.times(1000.0) ?: Double.POSITIVE_INFINITY
            val mark: SongBookmark
            val k: Long
            if (m != null && (f == null || time(mk) <= us + 999.99)) {
                i++
                mark = m
                k = mk
                if (mark.bar!! < 1 || mark.beat!! !in 1..meter(start(mark.bar.toLong()))) {
                    errors[mark.id] = "第 ${mark.bar} 小节没有第 ${mark.beat} 拍"
                    continue
                }
            } else {
                j++
                mark = checkNotNull(f)
                k = index(us).roundToLong()
                if (k < 0 || abs(time(k) - us) >= 1000.0) {
                    errors[mark.id] = "变拍或变速须落在整拍，请核对位置"
                    continue
                }
            }
            val b = bar(k)
            val count = mark.meterChange
            val bpm = mark.tempoChange
            if (count != null) {
                when {
                    count !in BeatsPerBarRange -> errors[mark.id] = "每小节拍数应为 1 至 12"
                    start(b) != k -> errors[mark.id] = "变拍须在小节首拍"
                    lastMeter == k -> errors[mark.id] = "同一小节有重复变拍"
                    else -> {
                        lastMeter = k
                        if (!mark.oneBar) persistent = count
                        while (meters.isNotEmpty() && meters.last().bar >= b) meters.removeAt(meters.lastIndex)
                        meters.add(Meter(b, k, count))
                        if (mark.oneBar) meters.add(Meter(b + 1, k + count, persistent))
                    }
                }
            }
            if (bpm != null) {
                when {
                    bpm !in 3000..32500 || mark.rampBeats !in 0..4096 -> errors[mark.id] = "速度或渐变拍数超出范围"
                    lastTempo == k -> errors[mark.id] = "同一拍有重复变速"
                    else -> {
                        lastTempo = k
                        val target = bpm / 100.0
                        val segment = Tempo(k, time(k), if (mark.rampBeats == 0) target else speed(k), target, mark.rampBeats)
                        if (k == 0L) tempos.clear()
                        tempos.add(segment)
                    }
                }
            }
        }
    }
}

internal data class SpeedChange(val beat: Long, val centi: Int, val span: Int)
internal val Grid.variableTempo get() = arrangement?.speedChanges?.isNotEmpty() == true
internal val Grid.arrangementLabel: String get() = listOf(
    if (variableTempo) "变速编排" else "$tempoLabel BPM",
    if (changes.any { it.meterChange != null }) "变拍编排" else meterLabel
).joinToString(" · ")

/** 视频和房间可能先后经过变速点。警告窗口覆盖两者之间的整段，不因每次增减拍差而换编号。 */
internal fun Grid.tempoWarningAt(roomBeat: Double, diff: Long): Long? {
    val changes = arrangement?.speedChanges ?: return null
    val early = roomBeat + minOf(diff, 0L)
    val late = roomBeat + maxOf(diff, 0L)
    val index = changes.binarySearchBy(late + 4.00001) { it.beat.toDouble() }.let { if (it < 0) -it - 2 else it }
    if (index < 0) return null
    val change = changes[index]
    val end = minOf(change.beat + change.span, changes.getOrNull(index + 1)?.beat ?: Long.MAX_VALUE)
    return change.beat.takeIf { early < end + 1.0 }
}

internal fun Grid.withArrangement(marks: List<SongBookmark>): Grid {
    val events = marks.filter { it.structural }.map {
        it.copy(positionMs = if (it.followsGrid) 0 else it.positionMs, name = "")
    }.sortedBy { it.id }
    return if (events == changes) this else copy(changes = events)
}

internal fun Grid.coordinateIssue(bar: Int, beat: Int): String? {
    val count = countAt(firstOf(bar.toLong()))
    return if (bar < 1 || beat !in 1..count) "第 $bar 小节只有 $count 拍，第 $beat 拍不存在" else null
}

internal fun SongBookmark.issue(grid: Grid): String? =
    // 仅曲目编排事件会有变拍/变速冲突。不同音轨允许复用同一个标签 ID。
    (if (structural) grid.arrangement?.errors?.get(id) else null) ?: when {
        !validOffset -> "偏移无效"
        bar != null && beat != null -> grid.coordinateIssue(bar, beat)
            ?: if (offsetMs != 0 && exactUs(grid) < 0) "偏移后早于开头" else null
        else -> null
    }
