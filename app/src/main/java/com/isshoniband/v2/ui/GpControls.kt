package com.isshoniband.v2.ui
import com.isshoniband.v2.sync.issue

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.sync.*
import kotlin.math.ceil

/** Map the GP clock into the exact same controls, layout and bookmark UI as video. */
@Composable
internal fun gpPanel(
    r: GpReading, state: SessionState?, room: ScoreRoom, cancelPicker: () -> Unit,
    roomMarks: (@Composable () -> Unit)?
): ScorePanel {
    val plan = room.plan
    val video = r.local
    val d = r.doc
    val map = r.clockMap
    val kind = if (state == null) ScoreKind.GP_PREVIEW else ScoreKind.GP
    val ready = r.canNavigate && (r.mode == VideoMode.FREE || r.aligned && r.connected)
    val change: (VideoMode) -> Unit = {
        r.switch(it)
        if (r.mode == it) cancelPicker()
    }
    val active = remember(d?.course, r.view.track) {
        d?.chart?.tracks?.getOrNull(r.view.track)?.let { d.course.nextActive(it) }
    }
    val detail: () -> String? = {
        val at = r.cursor
        val place = d?.course?.at(at)
        when {
            !ready -> null
            at < 0 -> "还等 " + ceil(-at).toInt() + " 拍"
            place == null -> "已到谱尾"
            active != null && active[place.visit] > place.visit ->
                "休止 · 还等 " + ceil(d.course.start(active[place.visit]) - at).toInt() + " 拍"
            else -> place.label()
        }
    }
    if (video == null || map == null) {
        val rescue = plan.isPlaying && state?.practice == null
        val seek = remember(r, plan.epoch, state?.practice) {
            RoomScrub(allowed = {
                r.host && r.connected && r.mode == VideoMode.SYNC && r.plan === plan && !plan.isPlaying
            })
        }
        SideEffect { r.scrub = seek }
        val playback = ScorePlayback(r.host && r.connected, room.display, state?.roomEndUs ?: 0,
            state?.bookmarks ?: RoomBookmarks(), state?.practice, seek, r::togglePlay, { step, forward ->
                if (r.desk.current && r.mode == VideoMode.SYNC && r.plan === plan && r.connected) {
                    if (rescue) {
                        r.move(step, forward)
                        if (r.mode == VideoMode.BEAT) cancelPicker()
                    } else if (r.host) Session.stepBy(step, forward)?.let(r.notify)
                }
            }, change, room, stepGrid = if (rescue) map?.grid ?: plan.grid else plan.grid,
            trackStartUs = if (map == null) 0.0 else plan.grid.durationToBeat(-map.offset),
            kind = kind, ready = ready, scoreInfo = detail)
        return ScorePanel(playback, roomMarks)
    }

    val end = map.durationUs
    val grid = map.source
    val id = r.source.info.id
    val local = remember(r, grid, end) {
        LocalScoreBookmarks("乐谱", grid, end, r.desk.files.marks(id), r::currentFileUs,
            { r.seekFile(it) }) { items ->
            if (r.local == null || !r.desk.current) false
            else { r.desk.files.marks(id, items); true }
        }
    }
    val projected = remember(state?.bookmarks, plan.grid, map, r.aligned) {
        if (!r.aligned) emptyList() else state?.bookmarks?.items.orEmpty().mapNotNull {
            if (it.issue(plan.grid) != null) return@mapNotNull null
            val us = map.projected(it, plan.grid)
            if (us in 0L..end) ProjectedMark(it, us) else null
        }.sortedBy { it.fileUs }
    }
    val markers = remember(projected, local.book, state?.bookmarks?.songId) {
        val items = local.book.items.filter { local.target(it) in 0L..end } +
            projected.map { SongBookmark(it.original.id, it.fileUs / 1000) }
        local.book.copy(items = items, songId = state?.bookmarks?.songId.orEmpty())
    }
    val seek = remember(r, video) {
        RoomScrub({ r.desk.current && r.local === video && video.mode == VideoMode.FREE },
            { r.seekFile(it, drag = true) })
    }
    SideEffect { r.scrub = seek }
    val playback = ScorePlayback(true, r.fileClock, end, markers, null, seek, r::togglePlay,
        r::move, change, room, mode = video.mode, grid = grid, diff = video.diff,
        trackStartUs = video.timing?.scoreAt(0L) ?: 0.0, kind = kind, ready = ready, scoreInfo = detail)
    local.draft?.let { request ->
        BookmarkEditor(request, grid, end, scoreOnly = true, save = {
            local.finish(request.draft, it.mark)
            true
        }) { local.draft = null }
    }
    return ScorePanel(playback) { ScoreMarkList(local, grid, end, projected, video.following) { r.seekFile(it) } }
}

/** Unverified timing must never start the room or present a fake cursor. */
@Composable
internal fun GpAwaitControls(
    r: GpReading, sidebar: Boolean, buttons: Boolean, expand: () -> Unit, menu: () -> Unit
) {
    if (!sidebar && !buttons) return
    Row(Modifier.background(ScoreInk.copy(alpha = .91f), RoundedCornerShape(22.dp))
        .horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        when {
            !r.canNavigate -> Text("手动看谱", color = Color.White)
            !r.connected -> Text("等待房间同步", color = Color.White)
            r.syncRunning -> Text("暂停后定位", color = Color.White)
            else -> FilledTonalButton(onClick = r::alignAt) { Text("乐谱定位") }
        }
        if (r.canNavigate && !r.restricted) TextButton(onClick = { r.switch(VideoMode.FREE) }) {
            Text("自由", color = Color.White)
        }
        if (sidebar) ScoreKey(Key.Expand, action = expand) else ScoreKey(Key.Shrink, action = menu)
    }
}
