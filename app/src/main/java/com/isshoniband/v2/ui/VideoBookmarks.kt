package com.isshoniband.v2.ui

import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.*
import java.io.File
import java.util.UUID

/** 按文件保存独立书签。成员点击房间书签也只操作本机的视频时钟。 */
internal class VideoBookmarks(
    private val store: PresetStore, private val file: File, private val ctrl: RoomController,
    private val grid: Grid, private val durationUs: Long
) {
    private val initial = store.videoMarks(file, grid)
    var book by mutableStateOf(RoomBookmarks(items = initial.sortedBy { target(it) }))
        private set
    var draft by mutableStateOf<BookmarkDraft?>(null)
    val picker = PracticePicker(null)
    fun target(mark: SongBookmark) = mark.fileUs(grid)
    private fun save(next: List<SongBookmark>) {
        if (ctrl.trackFile != file || ctrl.independentPlan()?.grid != grid) return
        val ordered = next.sortedBy { target(it) }
        book = book.copy(revision = book.revision + 1, items = ordered)
        store.setVideoMarks(file, grid, ordered)
    }
    fun add(): String? {
        val video = ctrl.videoPlayback.value ?: return null
        val ms = ctrl.currentFilePosition(video) / 1000L
        if (book.items.size >= BookmarkCountLimit) return "视频书签已满"
        if (ms > BookmarkArchiveLimitMs) return "书签位置不能超过 24 小时"
        save(book.items + SongBookmark(UUID.randomUUID().toString(), ms))
        return null
    }
    fun jump(mark: SongBookmark): String? {
        val pos = target(mark)
        if (pos !in 0L..durationUs) return "书签在视频范围外"
        ctrl.seekVideo(pos)
        return null
    }
    fun finish(request: BookmarkDraft, result: SongBookmark?) {
        if (request.revision == book.revision) save(book.items.mapNotNull {
            if (it.id == request.mark.id) result else it
        })
    }

}

internal data class ProjectedMark(val original: SongBookmark, val fileUs: Long)

@Composable
internal fun VideoMarkList(
    local: VideoBookmarks, grid: Grid, durationUs: Long, shared: List<ProjectedMark>,
    following: Boolean, onJump: (Long) -> Unit
) {
    BookmarkSection(local.book, true, "", grid, false, local.picker, durationUs,
        edit = { local.draft = it }, local = local)
    SupportingText(if (following) "点书签只调整本机到最近的整拍，保持跟随。"
        else "视频书签保存在本机。点书签仅暂停并定位这段视频。")
    if (shared.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Text("房间书签", style = MaterialTheme.typography.titleSmall)
        for (item in shared) key(item.original.id) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onJump(item.fileUs) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(bookmarkTime(item.fileUs / 1000L), style = MaterialTheme.typography.labelMedium)
                Column(Modifier.weight(1f)) {
                    if (item.original.name.isNotEmpty()) Text(item.original.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    SupportingText(scoreLabel(grid, item.fileUs))
                }
            }
        }
    }
}

internal class VideoPanel(
    val playback: ScorePlayback,
    val marks: (@Composable () -> Unit)?
)

@Composable
internal fun independentControls(
    video: IndependentVideo, ctrl: RoomController, room: ScoreRoom, shared: RoomBookmarks,
    store: PresetStore, file: File, changeMode: (VideoMode) -> Unit
): VideoPanel {
    val plan = room.plan
    val grid = video.grid
    val end = video.durationUs
    val local = remember(ctrl, file, grid) { VideoBookmarks(store, file, ctrl, grid, end) }
    val linkedTiming = ctrl.trackTiming
    val projected = remember(shared, plan.grid, linkedTiming, grid, end) {
        shared.items.mapNotNull {
            val us = it.videoUs(plan.grid, grid, linkedTiming)
            if (us in 0L..end) ProjectedMark(it, us) else null
        }.sortedBy { it.fileUs }
    }
    val markers = remember(projected, local.book) {
        val items = local.book.items.filter { local.target(it) in 0L..end } +
            projected.map { SongBookmark(it.original.id, it.fileUs / 1000) }
        local.book.copy(items = items, songId = shared.songId)
    }
    val context = LocalContext.current
    val current = remember(video) { mutableDoubleStateOf(ctrl.currentFilePosition(video).toDouble()) }
    LaunchedEffect(video) {
        while (video.playing) {
            current.doubleValue = ctrl.currentFilePosition(video).toDouble()
            kotlinx.coroutines.delay(33)
        }
    }
    val scrub = remember(ctrl, video) {
        RoomScrub(allowed = { ctrl.videoPlayback.value === video && video.mode == VideoMode.FREE }, submit = ctrl::scrubVideo)
    }
    val controls = ScorePlayback(true, current, end, markers, null, scrub, {
        ctrl.toggleVideo()?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }, ctrl::moveVideo, changeMode, room, mode = video.mode, grid = grid, diff = video.diff,
        trackStartUs = video.timing?.scoreAt(0L) ?: 0.0)
    local.draft?.let { request ->
        BookmarkEditor(request, grid, end, localSave = { local.finish(request, it) }) { local.draft = null }
    }
    return VideoPanel(controls) { VideoMarkList(local, grid, end, projected, video.following, ctrl::seekVideo) }
}
