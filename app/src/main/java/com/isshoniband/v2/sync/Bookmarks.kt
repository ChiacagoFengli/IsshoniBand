package com.isshoniband.v2.sync

import kotlinx.serialization.Serializable
import java.util.UUID

/** 位置只用房间时间，绝不叠加本机的分轨或耳机偏移。相同位置也可以有不同名称。 */
@Serializable
data class SongBookmark(
    val id: String,
    val positionMs: Long,
    val name: String = "",
    val bar: Int? = null,
    val beat: Int? = null
) {
    val followsGrid: Boolean get() = bar != null && beat != null
    fun gridIndex(grid: Grid): Long? {
        val b = bar ?: return null
        val n = beat ?: return null
        if (b < 1 || n < 1 || grid.beatsPerBar < 1) return null
        return (b.toLong() - 1) * grid.beatsPerBar + minOf(n, grid.beatsPerBar) - 1
    }

    /** 绝对时间书签保留毫秒。拍号书签从网格直接求微秒，避免二次舍入错过拍头。 */
    fun exactUs(grid: Grid): Long = gridIndex(grid)?.let { (grid.anchorUs + grid.scoreTimeUs(it)).coerceAtLeast(0) }
        ?: positionMs.coerceIn(0L, MaxBookmarkMs) * 1000L

    fun resolve(grid: Grid): SongBookmark {
        if (!followsGrid) return this
        // 更换拍号时保留原始拍数。若当前小节容不下该拍，暂时落在最后一拍。
        return copy(positionMs = exactUs(grid).coerceAtLeast(0L) / 1000L)
    }
}

@Serializable
data class PracticeLoop(val a: String, val b: String, val startUs: Long, val endUs: Long) {
    fun periodUs(origin: Long): Long = (endUs - origin).coerceAtLeast(1)
    companion object {
        fun between(a: SongBookmark, b: SongBookmark, grid: Grid, durationUs: Long): PracticeLoop? {
            val start = a.exactUs(grid)
            val end = b.exactUs(grid)
            // 避免将完全重合或小于一个音频块的端点当成有效段落。
            if (a.id == b.id || start < 0 || end - start < 5_000 || (durationUs > 0 && end > durationUs)) return null
            return PracticeLoop(a.id, b.id, start, end)
        }
    }
}

/** 列表的修订号独立于播放计划。添加、编辑和删除都不改变播放起点、预备拍或音频线程的 epoch。 */
@Serializable
data class RoomBookmarks(
    val revision: Long = 0,
    val presetName: String = "",
    val items: List<SongBookmark> = emptyList()
) {
    fun range(aId: String, bId: String, grid: Grid, durationUs: Long): PracticeLoop? {
        val a = items.find { it.id == aId } ?: return null
        val b = items.find { it.id == bId } ?: return null
        return PracticeLoop.between(a, b, grid, durationUs)
    }

    fun receive(next: RoomBookmarks): RoomBookmarks = if (next.revision > revision) next else this
}

// 房间计划使用微秒，编辑时先保证乘回微秒不会溢出。
internal const val MaxBookmarkMs = Long.MAX_VALUE / 1000L

/** 携带歌曲快照的版本，换歌后丢弃旧面板的编辑和删除请求。 */
internal data class BookmarkDraft(val revision: Long, val mark: SongBookmark)

internal fun RoomBookmarks.capture(plan: RoomPlan, hostNowUs: Long): BookmarkDraft {
    val ms = plan.timelineAtHostUs(hostNowUs.toDouble()).toLong().coerceAtLeast(0L) / 1000L
    return BookmarkDraft(revision, SongBookmark(UUID.randomUUID().toString(), ms))
}
