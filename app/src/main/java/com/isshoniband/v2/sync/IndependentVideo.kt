package com.isshoniband.v2.sync

import kotlin.math.roundToLong

/** 同一帧的播放计划和整拍映射一次取得。无映射时按本机文件时钟播放。 */
data class VideoAudio(val plan: RoomPlan, val timing: TrackTiming?, val cueEntryUs: Long = plan.positionUs)

/** 只保存本机状态。对拍的偏移是整数，声画都直接从房间时钟换算，不累加每帧的时间。 */
internal data class IndependentVideo(
    val plan: RoomPlan, val durationUs: Long, val mode: VideoMode = VideoMode.FREE,
    val diff: Long? = null, val timing: TrackTiming? = null,
    val strict: TrackTiming? = null, val cueEntryUs: Long = plan.positionUs
) {
    val grid get() = plan.grid
    val playing get() = plan.isPlaying
    val audio = VideoAudio(plan, timing, cueEntryUs)
    // 零拍差同样表示已经进场。暂停只冻结房间时钟，不解除这份映射。
    val following get() = mode == VideoMode.BEAT && diff != null
    fun position(nowUs: Long) = plan.videoTimeUs(nowUs.toDouble()).toLong().coerceIn(0L, durationUs)

    fun fileNow(nowUs: Long, room: RoomPlan, offsetUs: Double): Double =
        timing?.at(room.videoTimeUs(nowUs - offsetUs)) ?: position(nowUs).toDouble()

    fun head(nowUs: Long, room: RoomPlan, offsetUs: Double) =
        fileNow(nowUs, room, offsetUs).roundToLong().coerceIn(0L, durationUs)

    fun seek(fileUs: Long, play: Boolean = false, startUs: Long = 0L): IndependentVideo {
        val target = fileUs.coerceIn(0L, durationUs)
        val state = if (play && target < durationUs) PlanState.PLAYING else PlanState.PAUSED
        return copy(plan = RoomPlan(epoch = plan.epoch + 1, state = state, grid = grid,
            positionUs = target, musicFromUs = target, targetUs = target, startAtHostUs = startUs),
            diff = null, timing = null, cueEntryUs = target)
    }

    private fun aligned(room: RoomPlan, beats: Long): IndependentVideo {
        var map = TrackTiming(grid.anchorUs + (beats * grid.beatUs).roundToLong(),
            room.grid.anchorUs, grid.beatUs / room.grid.beatUs)
        val reference = strict?.takeIf { room.grid.variableTempo }
        if (reference != null && beats == 0L) map = reference
        else if (room.grid.arrangement != null || grid.arrangement != null)
            map = map.following(BeatMapping(grid, room.grid, beats, reference))
        return copy(mode = VideoMode.BEAT, diff = beats, timing = map,
            plan = plan.copy(state = if (room.isPlaying) PlanState.PLAYING else PlanState.PAUSED,
                positionUs = map.at(room.positionUs.toDouble()).roundToLong().coerceIn(0L, durationUs)))
    }

    /** 保留最近的整拍差。若最近一拍超出文件，再试相邻一拍。 */
    private fun snap(fileUs: Long, room: RoomPlan, hostUs: Double): IndependentVideo {
        val scoreUs = room.videoTimeUs(hostUs)
        val localBeat = if (strict != null && room.grid.variableTempo)
            room.grid.fractionalBeat(strict.scoreAt(fileUs)) else grid.fractionalBeat(fileUs.toDouble())
        val beats = (localBeat - room.grid.fractionalBeat(scoreUs)).roundToLong()
        val nearest = aligned(room, beats)
        val target = nearest.timing!!.at(scoreUs)
        if (target >= -0.5 && target < durationUs) return nearest
        val other = aligned(room, beats + if (target < 0) 1L else -1L)
        return if (other.timing!!.at(scoreUs) in -0.5..<durationUs.toDouble()) other
        else seek(fileUs).copy(mode = VideoMode.BEAT)
    }

    /** 从严格同步切换时，尚未进场的分轨仍等到自己的谱点。 */
    fun switchTo(
        next: VideoMode, nowUs: Long, room: RoomPlan, offsetUs: Double, fromSync: Boolean = false
    ): IndependentVideo? {
        if (next == VideoMode.SYNC) return null
        if (!fromSync && next == mode) return this
        val fileUs = head(nowUs, room, offsetUs)
        val running = if (fromSync) room.isPlaying else playing
        if (next == VideoMode.FREE) return seek(fileUs, running, nowUs).copy(mode = next)
        if (fromSync && room.state != PlanState.STOPPED && fileUs < durationUs) {
            if (fileUs == 0L && aligned(room, 0).timing!!.at(room.videoTimeUs(nowUs - offsetUs)) < 0)
                return aligned(room, 0)
            return snap(fileUs, room, nowUs - offsetUs)
        }
        return if (running && room.isPlaying) snap(fileUs, room, nowUs - offsetUs)
        else seek(fileUs).copy(mode = next)
    }

    fun roomChanged(room: RoomPlan): IndependentVideo {
        val beats = diff ?: return this
        return if (room.state == PlanState.STOPPED) seek(0L) else aligned(room, beats)
    }

    fun toggle(nowUs: Long, leadUs: Long, room: RoomPlan = RoomPlan(), offsetUs: Double = 0.0): IndependentVideo {
        val pos = head(nowUs, room, offsetUs)
        if (following) return this
        if (playing && pos < durationUs) return seek(pos).copy(cueEntryUs = cueEntryUs)
        val from = if (pos == durationUs) 0L else pos
        if (mode == VideoMode.FREE) return seek(from, true, nowUs + leadUs)
            .copy(cueEntryUs = if (from == 0L) 0L else cueEntryUs)
        return if (room.isPlaying) snap(from, room, nowUs + leadUs - offsetUs) else this
    }

    fun move(step: BackStep, forward: Boolean, nowUs: Long, leadUs: Long,
             room: RoomPlan = RoomPlan(), offsetUs: Double = 0.0): IndependentVideo {
        val pos = head(nowUs, room, offsetUs)
        if (mode == VideoMode.BEAT) {
            val direction = if (forward) 1L else -1L
            val here = grid.barOf(grid.beatAt(pos))
            val delta = if (step == BackStep.BEAT) direction else
                grid.firstOf(here + direction * (if (step == BackStep.BAR) 1 else 4)) - grid.firstOf(here)
            if (diff != null) {
                val next = aligned(room, diff + delta)
                val target = next.fileNow(nowUs, room, offsetUs)
                if (target >= durationUs || target < -0.5 && (!forward || fileNow(nowUs, room, offsetUs) >= 0)) return this
                return next
            }
            val next = grid.anchorUs + grid.durationToBeat(grid.fractionalBeat(pos.toDouble()) + delta).roundToLong()
            return if (next in 0L..durationUs) seek(next) else this
        }
        val target = grid.stepTarget(pos, step, forward, playing, maximumUs = durationUs)
        return if (target == pos) this else seek(target, playing && pos < durationUs, nowUs + leadUs)
    }

    /** 已进场时按最近的整拍定位书签，移动音画但不自行暂停。 */
    fun jump(fileUs: Long, room: RoomPlan, nowUs: Long, offsetUs: Double): IndependentVideo {
        if (!following) return seek(fileUs)
        return snap(fileUs, room, nowUs - offsetUs).takeIf { it.following } ?: this
    }

    /** 严格同步时用同一个时钟样本完成对拍和步进。边界失败时连模式都不改。 */
    fun rescue(step: BackStep, forward: Boolean, nowUs: Long, room: RoomPlan, offsetUs: Double): IndependentVideo? {
        if (room.state == PlanState.STOPPED || room.loop != null) return null
        val locked = switchTo(VideoMode.BEAT, nowUs, room, offsetUs, fromSync = true) ?: return null
        if (!locked.following) return null
        val moved = locked.move(step, forward, nowUs, 0, room, offsetUs)
        return moved.takeIf { it.diff != locked.diff }
    }

    fun back(step: BackStep, nowUs: Long, leadUs: Long) = move(step, false, nowUs, leadUs)

    companion object {
        fun detach(room: RoomPlan, nowHostUs: Double, mapping: TrackTiming, durationUs: Long,
                   source: Grid?, point: ScorePoint?): IndependentVideo {
            val grid = videoFileGrid(source, point, room.grid, mapping)
            val fileUs = if (room.state == PlanState.STOPPED) 0L
                else mapping.at(room.videoTimeUs(nowHostUs)).roundToLong()
            return IndependentVideo(RoomPlan(grid = grid), durationUs.coerceAtLeast(0L), strict = mapping).seek(fileUs)
        }
    }
}
