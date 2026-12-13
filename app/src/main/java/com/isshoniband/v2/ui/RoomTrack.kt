package com.isshoniband.v2.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import com.isshoniband.v2.sync.PracticeLoop
import androidx.compose.runtime.DoubleState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.net.FileFetcher
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.Role
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState

/** 放在分栏布局外，旋转屏幕时仍能看见同一次下载。 */
internal class TrackTransfer {
    var progress by mutableFloatStateOf(-1f)
        private set
    var error by mutableStateOf("")
        private set

    fun request(context: Context, ctrl: RoomController, host: String, name: String) {
        if (progress >= 0f || Session.plan.value.isPlaying) return
        progress = 0f
        error = ""
        val main = Handler(Looper.getMainLooper())
        FileFetcher(context.applicationContext).fetch(
            host, name,
            onProgress = { received, total ->
                main.post { progress = if (total > 0) received.toFloat() / total else 0f }
            },
            onDone = { file, message ->
                main.post {
                    progress = -1f
                    if (file == null) error = message ?: "下载失败"
                    else if (Session.controller.value === ctrl && !ctrl.loaded && !ctrl.loading) ctrl.loadTrack(file)
                }
            }
        )
    }
}

@Composable
internal fun TrackPanel(
    ctrl: RoomController,
    state: SessionState,
    plan: RoomPlan,
    position: DoubleState,
    transfer: TrackTransfer,
    seek: RoomScrub,
    onEditMark: (BookmarkDraft) -> Unit,
    onScore: (() -> Unit)? = null,
    onPick: () -> Unit
) {
    val host = state.role == Role.HOST
    val context = LocalContext.current
    val hostTrack = state.members.firstOrNull { it.id == "host" }?.trackName.orEmpty()
    val colors = MaterialTheme.colorScheme
    Panel(inset = 14.dp) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val showCover = maxWidth >= 252.dp
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable(onClickLabel = "选择分轨", onClick = onPick)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showCover) {
                        if (ctrl.loaded) {
                            Vinyl(Modifier.size(44.dp))
                        } else {
                            Box(
                                Modifier.size(44.dp).background(colors.primaryContainer, CircleShape).colorEdge(colors.primary, CircleShape),
                                contentAlignment = Alignment.Center
                            ) { BandIcon(Symbol.Library, tint = colors.onPrimaryContainer) }
                        }
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            ctrl.fileName.ifBlank { "未选分轨" }, style = MaterialTheme.typography.titleMedium,
                            maxLines = if (showCover) 1 else 2, overflow = TextOverflow.Ellipsis
                        )
                        if (ctrl.loaded) {
                            SupportingText("本机分轨 · ${fmtTime(ctrl.trackDurationUs.toDouble())}")
                        } else {
                            SupportingText(if (plan.grid.active) "仅节拍器" else "节拍器已关")
                        }
                    }
                    Text(
                        if (ctrl.loaded) "换分轨" else "选分轨", color = colors.legible(colors.primary),
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 6.dp)
                    )
                }
                if (ctrl.loaded) {
                    IconButton(onClick = {
                        ctrl.clearTrack()
                        if (host) Session.shareTrack(null, "")
                    }) {
                        Icon(Icons.Filled.Close, "移除本机分轨", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                    }
                }
            }
        }
        if (ctrl.loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (ctrl.errorText.isNotBlank()) {
            Text(ctrl.errorText, style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        if (!host && !ctrl.loaded && hostTrack.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            FilledTonalButton(
                border = buttonEdge(secondary = true),
                onClick = { transfer.request(context, ctrl, state.lastIp, hostTrack) },
                enabled = transfer.progress < 0f && !plan.isPlaying,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (plan.isPlaying) "暂停后可下载分轨" else "从主机下载分轨",
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Text(hostTrack, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (transfer.progress >= 0f) {
                LinearProgressIndicator(progress = { transfer.progress }, modifier = Modifier.fillMaxWidth())
            }
            if (transfer.error.isNotEmpty()) {
                Text(transfer.error, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }
        }
        if (ctrl.hasVideo && onScore != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onScore, border = buttonEdge(secondary = true)) { Text("全屏看谱") }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) { SwitchLine("视频静音", ctrl.videoMuted, onChange = ctrl::muteVideo) }
            }
        }
        if (onScore != null || !ctrl.hasVideo) {
            RoomTimeline(position, state.roomEndUs, host, ctrl, state.bookmarks, state.practice, seek)
        }
        BookmarkSection(state.bookmarks, host, ctrl.fileName, plan.grid, host && state.members.size == 1,
            state.practice, state.roomEndUs, onEditMark)
    }
}

/** 拖动只更新本机预览。落点由主机统一下发，不按每个像素重建播放计划。 */
internal class RoomScrub(
    private val begin: () -> Boolean = {
        val playing = Session.plan.value.isPlaying
        if (playing) Session.pause()
        playing
    },
    private val submit: (Long, Boolean) -> Unit = Session::seekTo
) {
    var preview by mutableStateOf<Long?>(null)
        private set
    private var resume = false

    fun move(fraction: Float, endUs: Long) {
        if (preview == null) resume = begin()
        preview = (fraction.coerceIn(0f, 1f).toDouble() * endUs).toLong()
    }

    fun finish() {
        val target = preview ?: return
        preview = null
        submit(target, resume)
    }
}

@Composable
private fun RoomTimeline(
    position: DoubleState, endUs: Long, canSeek: Boolean, ctrl: RoomController, bookmarks: RoomBookmarks,
    range: PracticeLoop?, seek: RoomScrub
) {
    val colors = MaterialTheme.colorScheme
    val now = position.doubleValue.coerceAtLeast(0.0)
    if (endUs <= 0) {
        if (now > 0) SupportingText("已播放 ${fmtTime(now)}", Modifier.padding(top = 8.dp))
        return
    }
    val shown = seek.preview?.toDouble() ?: now
    TimelineSlider(shown, endUs, canSeek, bookmarks, range, seek, video = false)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(fmtTime(shown), color = colors.legible(colors.primary), style = MaterialTheme.typography.labelMedium)
        Text(fmtTime(endUs.toDouble()), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
    val myEnd = ctrl.trackDurationUs - ctrl.trackOffsetUs
    if (ctrl.loaded && shown + ctrl.trackOffsetUs < 0) {
        SupportingText("本机分轨将在 ${fmtTime(-ctrl.trackOffsetUs.toDouble())} 进入", Modifier.padding(top = 6.dp))
    } else if (ctrl.loaded && myEnd < endUs - 1_000_000 && now > 0 && now >= myEnd) {
        SupportingText("本机分轨已放完，等其他人。", Modifier.padding(top = 6.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimelineSlider(
    shown: Double, endUs: Long, canSeek: Boolean, bookmarks: RoomBookmarks, range: PracticeLoop?,
    seek: RoomScrub, video: Boolean, modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val progress = (shown / endUs.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
    val ink = if (video) Color.White else colors.primary
    val outlinePlayed = colors.needsEdge(colors.primary)
    val outlineMark = colors.needsEdge(colors.secondary)
    Slider(
        value = progress,
        onValueChange = { if (canSeek && endUs > 0L) seek.move(it, endUs) },
        onValueChangeFinished = seek::finish,
        enabled = canSeek && endUs > 0L,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = "房间播放进度" },
        thumb = {
            Box(Modifier.size(if (canSeek) 16.dp else 8.dp).background(ink, CircleShape).colorEdge(ink, CircleShape))
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                val played = size.width * progress
                if (range != null && endUs > 0) {
                    val left = size.width * (range.startUs.toDouble() / endUs).toFloat().coerceIn(0f, 1f)
                    val right = size.width * (range.endUs.toDouble() / endUs).toFloat().coerceIn(0f, 1f)
                    drawRect(colors.primary.copy(alpha = if (video) .55f else .21f),
                        Offset(left, 0f), Size((right - left).coerceAtLeast(1f), size.height))
                    for (x in listOf(left, right)) {
                        drawLine(colors.primary, Offset(x, -3.dp.toPx()), Offset(x, size.height + 3.dp.toPx()),
                            3.dp.toPx(), StrokeCap.Round)
                    }
                }
                if (video) {
                    drawLine(ink.copy(alpha = .36f), Offset(0f, center.y), Offset(size.width, center.y),
                        3.dp.toPx(), StrokeCap.Round)
                    drawLine(ink, Offset(0f, center.y), Offset(played, center.y), 3.dp.toPx(), StrokeCap.Round)
                    return@Canvas
                }
                val ticks = (size.width / 5.dp.toPx()).toInt().coerceAtLeast(2)
                for (i in 0..ticks) {
                    val x = size.width * i / ticks
                    val half = if (i % 5 == 0) size.height * 0.46f else size.height * 0.26f
                    if (x <= played && outlinePlayed) {
                        drawLine(colors.outline, Offset(x, center.y - half), Offset(x, center.y + half),
                            strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                    }
                    drawLine(
                        if (x <= played) colors.primary else colors.outline.copy(alpha = 0.48f),
                        Offset(x, center.y - half), Offset(x, center.y + half),
                        strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round
                    )
                }
                for (mark in bookmarks.items) {
                    val fraction = mark.positionMs * 1000.0 / endUs
                    if (fraction !in 0.0..1.0) continue
                    val x = size.width * fraction.toFloat()
                    if (outlineMark) drawCircle(colors.outline, 3.5.dp.toPx(), Offset(x, 0f))
                    drawCircle(colors.secondary, 2.5.dp.toPx(), Offset(x, 0f))
                }
            }
        }
    )
}
