package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import java.util.Locale

internal val RoomBpmRange = 30..325

internal val CountInBeatRange = 0..96
internal val BeatsPerBarRange = 1..12
internal const val MAX_OUTPUT_LEAD_MS = 4000

// 声音要在已排队的 PCM 前预留耳机补偿，震动独立调度，不叠加到声音上。
internal fun outputLeadMs(audioMs: Int, vibrationEnabled: Boolean, vibrationMs: Int, queueMs: Int = 0): Int =
    maxOf(audioMs.coerceIn(0, 2500) + queueMs.coerceIn(0, 1500),
        if (vibrationEnabled) -vibrationMs.coerceIn(-300, 0) else 0)

internal fun startLeadUs(localMs: Int, remoteMs: Int): Long =
    maxOf(600, maxOf(localMs, remoteMs).coerceIn(0, MAX_OUTPUT_LEAD_MS) + 200) * 1000L

/**
 * 节拍网格。房间共用速度、拍号、节拍器开关和预备拍数。
 *
 * 房间中 anchorUs 恒为 0。非零值只用于读取旧曲目和本机文件试听。
 */
@Serializable
data class Grid(
    val bpm: Int = 120,
    val beatsPerBar: Int = 4,
    val anchorUs: Long = 0L,
    val active: Boolean = true,
    val countInBars: Int = 0,
    // 只有识别结果有这个字段。保留旧的 bpm，整数歌单无需迁移。
    val autoBpmCenti: Int? = null,
    @Transient val previewBeat: Int = 1,
    val countOnly: Boolean = false,
    @Transient val previewRate: Double = 1.0,
    // 仅用于本机试听。区分主动打首拍和微调，不改变房间协议。
    @Transient val previewStrike: Boolean? = null,
    // 快捷键和旧曲目按小节跟随拍号。逐拍调整后固定总拍数。
    val countInBeats: Int? = null,
    val changes: List<SongBookmark> = emptyList(),
    @Transient val previewOrigin: Long = 0L
) {
    @Transient internal val arrangement: ScoreArrangement? = if (changes.isEmpty()) null else ScoreArrangement(this)
    fun firstOf(bar: Long) = arrangement?.start(bar) ?: (bar - 1) * beatsPerBar.coerceAtLeast(1)
    fun barOf(k: Long) = arrangement?.bar(k) ?: (Math.floorDiv(k, beatsPerBar.coerceAtLeast(1).toLong()) + 1)
    fun countAt(k: Long) = arrangement?.meter(k) ?: beatsPerBar.coerceAtLeast(1)
    fun speedAt(k: Long) = arrangement?.speed(k) ?: effectiveBpm
    fun fractionalBeat(tUs: Double) = arrangement?.let {
        it.index((tUs - anchorUs) / previewRate + it.time(previewOrigin)) - previewOrigin
    } ?: ((tUs - anchorUs) / beatUs)
    internal fun durationToBeat(k: Double): Double = (arrangement?.timeFraction(k) ?: (k * (60e6 / effectiveBpm))) * previewRate
    val effectiveBpm: Double get() = autoBpmCenti?.takeIf { it in 3000..32500 }?.let { it / 100.0 }
        ?: bpm.coerceAtLeast(1).toDouble()
    val tempoLabel: String get() = if (autoBpmCenti == null) bpm.toString()
        else String.format(Locale.US, "%.2f", effectiveBpm)
    fun withManualTempo(value: Int): Grid = copy(bpm = value.coerceIn(RoomBpmRange), autoBpmCenti = null)
    fun withAutoTempo(centi: Int): Grid {
        val safe = centi.coerceIn(3000, 32500)
        return copy(bpm = (safe / 100.0).roundToInt(), autoBpmCenti = safe)
    }
    fun forPractice() = copy(active = true, countOnly = false)
    val beatUs: Double get() = 60_000_000.0 / effectiveBpm * previewRate
    val singleBeat: Boolean get() = beatsPerBar == 1 && changes.none { it.meterChange != null && it.meterChange != 1 }
    val meterLabel: String get() = if (singleBeat) "单拍" else "每小节 $beatsPerBar 拍"
    val totalCountInBeats: Int get() =
        (countInBeats ?: (countInBars * beatsPerBar)).coerceIn(CountInBeatRange)
    fun withCountInBeats(beats: Int) = copy(
        countInBars = 0, countInBeats = beats.coerceIn(CountInBeatRange).takeIf { it > 0 }
    )
    val countInLabel: String get() = when {
        totalCountInBeats == 0 -> "无预备拍"
        singleBeat || countInBeats != null -> "预备 $totalCountInBeats 拍"
        else -> "预备 $countInBars 小节"
    }
    fun isDownbeat(k: Long) = countAt(k + previewOrigin) > 1 && posInBar(k) == 0
    fun withBeats(count: Int): Grid {
        val n = count.coerceIn(BeatsPerBarRange)
        return copy(beatsPerBar = n, previewBeat = previewBeat.coerceIn(1, n))
    }
    val barUs: Double get() = beatUs * beatsPerBar.coerceAtLeast(1)
    val countInUs: Long
        get() = floor(beatUs * totalCountInBeats).toLong()

    /** 开始阈值向过去取整，确保首个应响的网格点不会被整数微秒门槛排除。 */
    fun countInStartUs(entryUs: Long): Long {
        if (totalCountInBeats == 0) return entryUs
        val entry = beatIndexAtOrAfter(entryUs.toDouble())
        val first = if (arrangement != null && countInBeats == null && posInBar(entry) == 0)
            firstOf(barOf(entry) - countInBars) else entry - totalCountInBeats
        if (arrangement != null) return floor(beatTimeUs(first)).toLong()
        val preceding = floor(beatTimeUs(first - 1)).toLong()
        return minOf(entryUs - countInUs, floor(beatTimeUs(first)).toLong()).coerceAtLeast(preceding + 1)
    }

    /** 第 k 拍（以首拍为第 0 拍，可为负）在时间轴上的位置 */
    fun beatTimeUs(k: Long): Double = anchorUs + (arrangement?.let { (it.time(k + previewOrigin) - it.time(previewOrigin)) * previewRate } ?: (k * beatUs))

    /** 时间轴位置 t 处或之后的第一拍序号 */
    fun beatIndexAtOrAfter(tUs: Double): Long = ceil(fractionalBeat(tUs) - 1e-9).toLong()

    /** 时间轴位置 t 处或之前的最后一拍序号 */
    fun beatIndexAtOrBefore(tUs: Double): Long = floor(fractionalBeat(tUs) + 1e-9).toLong()

    /** 第 k 拍在小节里的位置（0 = 小节第一拍，重音） */
    fun posInBar(k: Long): Int = if (arrangement != null) (k + previewOrigin - firstOf(barOf(k + previewOrigin))).toInt() else Math.floorMod(k + previewBeat - 1L, beatsPerBar.coerceAtLeast(1).toLong()).toInt()
}

internal fun Grid.stepTempo(delta: Int): Grid {
    val from = if (delta > 0) floor(effectiveBpm) else ceil(effectiveBpm)
    val nextBpm = (from.toLong() + delta).coerceIn(RoomBpmRange.first.toLong(), RoomBpmRange.last.toLong())
    return withManualTempo(nextBpm.toInt())
}

@Serializable
enum class PlanState { STOPPED, PAUSED, PLAYING }

/**
 * 房间的全部播放状态，由主机生成、原样广播，各端只照着算，不各自推测。
 *
 * 时间轴（timeline）= 歌曲时间，单位微秒。0 = 乐谱第 1 小节第 1 拍。预备小节可以在零点之前。
 *
 * PLAYING 时：主机单调时钟到达 [startAtHostUs] 那一刻，所有人「耳朵听到」的时间轴位置 = [positionUs]，
 * 之后按真实时间往前走。PAUSED / STOPPED 时时间轴停在 [positionUs]。
 *
 * - [musicFromUs]：房间音乐和视频的起点，允许在预备小节播放弱起。
 * - [targetUs]：预备小节结束、正式进入的位置。
 * - [clicksFromUs]：节拍器只在这个位置及之后的拍点上响。
 *
 * 中途进房 / 消息迟到的设备拿到的是同一份计划，用自己的当前时刻一算就知道该在哪，
 * 不需要任何特殊分支。
 */
@Serializable
data class RoomPlan(
    val epoch: Long = 0L,
    val state: PlanState = PlanState.STOPPED,
    val positionUs: Long = 0L,
    val startAtHostUs: Long = 0L,
    val musicFromUs: Long = 0L,
    val clicksFromUs: Long = 0L,
    val grid: Grid = Grid(),
    val loop: PracticeLoop? = null,
    val targetUs: Long = musicFromUs
) {
    val isPlaying: Boolean get() = state == PlanState.PLAYING

    // 首轮可从 A/B 中任意一帧开始。随后的轮次始终用 A 及其完整预备拍。
    @Transient private val repeatFromUs: Long = loop?.let { grid.countInStartUs(it.startUs) } ?: positionUs
    fun musicEntry(turn: Long) = if (turn == 0L) musicFromUs else repeatFromUs
    fun nominalEntry(turn: Long) = if (turn == 0L) targetUs else loop?.startUs ?: targetUs
    fun clickEntry(turn: Long) = if (turn == 0L) clicksFromUs else repeatFromUs
    fun turnStart(turn: Long) = if (turn == 0L) positionUs else repeatFromUs

    /** 主机时刻 hostUs 时，耳朵应听到的时间轴位置（微秒，双精度） */
    fun timelineAtHostUs(hostUs: Double): Double {
        if (!isPlaying) return positionUs.toDouble()
        val abs = positionUs + (hostUs - startAtHostUs)
        val window = loop ?: return abs
        if (abs < window.endUs) return abs
        return repeatFromUs + (abs - window.endUs) % window.periodUs(repeatFromUs)
    }

    // 同一份不可变计划供声、画、震动读取，循环不依赖主线程定时跳转。
    fun turnAt(hostUs: Double): Long {
        val window = loop ?: return 0L
        if (!isPlaying) return 0L
        val pastFirst = positionUs + (hostUs - startAtHostUs) - window.endUs
        return if (pastFirst < 0) 0L else 1L + (pastFirst / window.periodUs(repeatFromUs)).toLong()
    }

    fun videoTimeUs(hostUs: Double): Double {
        val t = timelineAtHostUs(hostUs)
        return if (isPlaying) maxOf(t, musicEntry(turnAt(hostUs)).toDouble()) else t
    }

    /** 时间轴位置 t 对应的主机时刻（只在 PLAYING 有意义） */
    fun hostUsAtTimeline(tUs: Double, turn: Long = 0L): Double =
        startAtHostUs + (tUs - positionUs) + turn * (loop?.periodUs(repeatFromUs) ?: 0L).toDouble()

    /** 这个位置的节拍器是否应该响 */
    fun clickAllowed(tUs: Double, turn: Long = 0, localCountOnly: Boolean = false): Boolean =
        grid.active && tUs >= clickEntry(turn) && (loop == null || tUs < loop.endUs) &&
            (!(grid.countOnly || localCountOnly) || tUs < nominalEntry(turn))
}

/**
 * 纯计算：怎么从「按下播放」得到一份计划。没有 Android 依赖，可以直接跑 JVM 单元测试。
 */
object PlanMath {

    fun planPlay(resumeUs: Long, grid: Grid, startAtHostUs: Long, epoch: Long) =
        startAt(resumeUs, grid, null, startAtHostUs, epoch, direct = false)

    fun loopPlay(grid: Grid, loop: PracticeLoop, startAtHostUs: Long, epoch: Long) =
        startAt(loop.startUs, grid, loop, startAtHostUs, epoch, direct = false)

    /**
     * 普通播放从所在小节的起点往前数 N 拍。A/B 保留精确端点，不能把 A 退到区间外。
     * 播放中快进与快退直接接着听。所有设备都从同一个时间开始解码自己的文件。
     */
    fun startAt(
        targetUs: Long, grid: Grid, range: PracticeLoop?, startAtHostUs: Long, epoch: Long, direct: Boolean
    ): RoomPlan {
        val score = grid.copy(anchorUs = 0L, previewBeat = 1)
        val loop = range
        val point = loop?.constrain(targetUs) ?: targetUs
        val target = if (direct) point else maxOf(score.barStartUs(point), loop?.startUs ?: 0L)
        val from = if (direct) target else score.countInStartUs(target)
        return RoomPlan(epoch, PlanState.PLAYING, from, startAtHostUs, from, from, score, loop, target)
    }

    /** 有人加入时让单人循环自然向后播放，保持这一轮相同的时钟原点和当前播放位置。 */
    fun withoutLoop(plan: RoomPlan, nowHostUs: Long, epoch: Long): RoomPlan {
        if (plan.loop == null || !plan.isPlaying) return plan.copy(epoch = epoch, loop = null)
        val turn = plan.turnAt(nowHostUs.toDouble())
        val start = plan.turnStart(turn)
        return plan.copy(epoch = epoch, loop = null, positionUs = start,
            startAtHostUs = plan.hostUsAtTimeline(start.toDouble(), turn).toLong(),
            musicFromUs = plan.musicEntry(turn), clicksFromUs = plan.clickEntry(turn),
            targetUs = plan.nominalEntry(turn))
    }

    /** 起播前连续按快进/后退，以刚提交的位置为准。 */
    fun skipTarget(plan: RoomPlan, nowHostUs: Long, deltaUs: Long, endUs: Long): Long {
        val now = plan.videoTimeUs(nowHostUs.toDouble()).toLong().coerceAtLeast(0)
        val target = (now + deltaUs).coerceIn(0L, endUs.coerceAtLeast(0))
        return plan.loop?.constrain(target) ?: target
    }

    /** 暂停：停在当前位置；预备拍里暂停就停在音乐入口，下次再按播放会重新打预备拍 */
    fun planPause(plan: RoomPlan, nowHostUs: Long, epoch: Long): RoomPlan {
        val now = nowHostUs.toDouble()
        val pos = if (plan.isPlaying) maxOf(plan.nominalEntry(plan.turnAt(now)),
            plan.timelineAtHostUs(now).toLong()) else plan.positionUs
        return plan.copy(
            epoch = epoch,
            state = PlanState.PAUSED,
            positionUs = pos,
            musicFromUs = pos,
            targetUs = pos,
            clicksFromUs = pos
        )
    }

    fun planStop(plan: RoomPlan, epoch: Long): RoomPlan =
        plan.copy(
            epoch = epoch,
            state = PlanState.STOPPED,
            loop = null,
            positionUs = 0L,
            musicFromUs = 0L,
            targetUs = 0L,
            clicksFromUs = 0L
        )

    /** 回到段落只生成一次更新。即使从停止状态回到零点，也等待主机手动继续。 */
    fun planBookmark(plan: RoomPlan, mark: SongBookmark, epoch: Long): RoomPlan =
        planSeek(plan, mark.exactUs(plan.grid), epoch).copy(state = PlanState.PAUSED, startAtHostUs = 0L)

    /** 只生成当前位置的静态计划。单人选中的书签区间由主机单独保存。 */
    fun planSeek(plan: RoomPlan, positionUs: Long, epoch: Long): RoomPlan =
        plan.copy(
            epoch = epoch,
            state = if (plan.state == PlanState.STOPPED && positionUs == 0L) PlanState.STOPPED else PlanState.PAUSED,
            loop = null,
            positionUs = positionUs,
            musicFromUs = positionUs,
            targetUs = positionUs,
            clicksFromUs = positionUs
        )
}
