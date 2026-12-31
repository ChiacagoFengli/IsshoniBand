package com.isshoniband.v2.ui
import com.isshoniband.v2.sync.issue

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.isshoniband.v2.sync.Grid
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import com.isshoniband.v2.sync.PracticeLoop
import androidx.compose.runtime.DoubleState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.Role
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState

@Composable
internal fun TrackPanel(
    ctrl: RoomController,
    state: SessionState,
    plan: RoomPlan,
    position: DoubleState,
    seek: RoomScrub,
    picker: PracticePicker,
    onEditMark: (LabelRequest) -> Unit,
    onScore: (() -> Unit)? = null,
    onWorkspace: ((com.isshoniband.v2.sync.CueRow?, Boolean) -> Unit)? = null,
    gp: GpDesk? = null, onPickGp: (() -> Unit)? = null,
    onPick: () -> Unit
) {
    val host = state.role == Role.HOST
    val context = LocalContext.current
    val canPick = !plan.isPlaying && !ctrl.loading
    val colors = MaterialTheme.colorScheme
    Panel(inset = 14.dp) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val showCover = maxWidth >= 252.dp
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable(enabled = canPick, onClickLabel = "选择分轨", onClick = onPick)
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
                            SupportingText(if (ctrl.trackDurationUs > 0) "本机分轨 · ${fmtTime(ctrl.trackDurationUs.toDouble())}" else "本机分轨 · 时长未知")
                        } else {
                            SupportingText(clickSummary(plan.grid, ctrl.metroMuted, ctrl.countOnly, ctrl.metroVolume))
                        }
                    }
                    Text(
                        if (ctrl.loaded) "换分轨" else "选分轨",
                        color = if (canPick) colors.legible(colors.primary) else colors.onSurface.copy(alpha = .38f),
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 6.dp)
                    )
                }
                if (ctrl.loaded) {
                    IconButton(enabled = canPick, onClick = {
                        if (!Session.canPickTrack(state.bookmarks.songId)) return@IconButton
                        ctrl.clearTrack()
                        if (host) Session.chooseTrack(null)
                    }) {
                        Icon(Icons.Filled.Close, "移除本机分轨", Modifier.size(18.dp))
                    }
                }
            }
        }
        StableLoadingLine(ctrl.loading)
        if (ctrl.player.decodeFailed.collectAsState().value) {
            Text("分轨解码中断，节拍和进度仍跟随当前播放。", style = MaterialTheme.typography.bodySmall, color = colors.error)
            FilledTonalButton(elevation = null, onClick = ctrl::retryDecoder, enabled = !ctrl.loading, border = buttonEdge(secondary = true)) {
                Text("重新加载本机分轨")
            }
        }
        if (ctrl.errorText.isNotBlank()) {
            Text(ctrl.errorText, style = MaterialTheme.typography.bodySmall, color = colors.error)
        }
        if (gp != null && onPickGp != null) {
            val score = gp.selected
            PanelDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(enabled = canPick, onClickLabel = "选择 GP 乐谱", onClick = onPickGp)
                    .padding(vertical = 6.dp).heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(44.dp).background(colors.primaryContainer, CircleShape)
                        .colorEdge(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Text("GP", style = MaterialTheme.typography.titleSmall, color = colors.onPrimaryContainer)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(score?.name ?: "未选 GP 谱", style = MaterialTheme.typography.titleMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        score?.grid()?.let { SupportingText(it.gpSummary()) }
                    }
                    Text(if (score == null) "选 GP 谱" else "换 GP 谱",
                        color = if (canPick) colors.legible(colors.primary) else colors.onSurface.copy(alpha = .38f),
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 6.dp))
                }
                if (score != null) IconButton(enabled = canPick, onClick = { gp.choose(null) }) {
                    Icon(Icons.Filled.Close, "移除本机 GP 谱", Modifier.size(18.dp))
                }
            }
        }
        if (onScore != null || !ctrl.hasVideo && gp == null) {
            if (ctrl.loaded) TrackSoundSwitch(ctrl)
            if (onScore != null && (ctrl.hasVideo || gp?.selected != null)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (ctrl.hasVideo) FilledTonalButton(elevation = null, enabled = !ctrl.invalidPosition, onClick = onScore,
                        border = buttonEdge(secondary = true), modifier = Modifier.weight(1f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) { Text("进入视频模式") }
                    if (gp?.selected != null) FilledTonalButton(elevation = null, onClick = { gp.openSelected(context) },
                        border = buttonEdge(secondary = true), modifier = Modifier.weight(1f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) { Text("进入 GP 模式") }
                }
            }
            if (onScore == null || state.roomEndUs <= 0L) RoomTimeline(position, state.roomEndUs, host, ctrl, state.bookmarks, state.practice, seek, plan)
            if (onWorkspace != null) {
                FilledTonalButton(elevation = null, enabled = !ctrl.loading, onClick = { onWorkspace(null, false) },
                    border = buttonEdge(secondary = true), modifier = Modifier.fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
                    BandIcon(Symbol.Microphone, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("进入音频提示工作区")
                }
            }
        }
        if (ctrl.invalidPosition) Text("本机分轨定位失效，已停用。请重新定位。", color = colors.error)
        if (state.personal && state.bookmarks.items.isEmpty()) {
            SupportingText("加两个曲目标签，就能选一段循环练习。")
        }
        BookmarkSection(state.bookmarks, host, ctrl.fileName, plan.grid, host && state.members.size == 1,
            picker, state.roomEndUs, onEditMark, cueController = ctrl, onWorkspace = onWorkspace)
    }
}

/** 预备拍在乐谱零点之前，不把设备准备时间算进歌曲。 */
internal data class SongScale(val startUs: Long, val endUs: Long) {
    private val span = (endUs.toDouble() - startUs).coerceAtLeast(1.0)
    fun fraction(us: Double) = ((us - startUs) / span).coerceIn(0.0, 1.0).toFloat()
    fun target(fraction: Float, range: PracticeLoop?): Long {
        val point = (startUs + fraction.coerceIn(0f, 1f) * span).toLong().coerceIn(0L, endUs.coerceAtLeast(0L))
        return range?.constrain(point) ?: point
    }
}

/** 仅提交松手时的最终位置，提交前再次检查模式和控制权。 */
internal class RoomScrub(
    private val allowed: () -> Boolean = { !Session.plan.value.isPlaying },
    private val submit: (Long) -> Unit = Session::seekTo
) {
    var preview by mutableStateOf<Long?>(null)
        private set

    fun move(fraction: Float, scale: SongScale, range: PracticeLoop? = null) {
        preview = if (allowed() && scale.endUs > 0) scale.target(fraction, range) else null
    }

    fun finish() {
        val target = preview ?: return
        preview = null
        if (allowed()) submit(target)
    }
}

@Composable
internal fun RoomTimeline(
    position: DoubleState, endUs: Long, host: Boolean, ctrl: RoomController, bookmarks: RoomBookmarks,
    range: PracticeLoop?, seek: RoomScrub, plan: RoomPlan
) {
    val colors = MaterialTheme.colorScheme
    val now = position.doubleValue
    if (endUs <= 0) {
        SupportingText(if (now < 0) "预备 ${fmtTime(now)}" else "已播放 ${fmtTime(now)}", Modifier.padding(top = 8.dp))
        return
    }
    val shown = seek.preview?.toDouble() ?: now
    if (host) {
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            if (!plan.isPlaying) TimelineSlider(shown, endUs, true, bookmarks, range, seek, video = false, grid = plan.grid)
            else Text(scoreLabel(plan.grid, now.toLong()), style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant)
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(fmtTime(shown), color = colors.legible(colors.primary), style = MaterialTheme.typography.labelMedium)
        Text(fmtTime(endUs.toDouble()), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
    if (host) {
        val context = LocalContext.current
        val step: (com.isshoniband.v2.sync.BackStep, Boolean) -> Unit = { amount, forward ->
            Session.stepBy(amount, forward)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
        // 给预告保留一行高度，播放和暂停时步进键不跳动。
        Box(Modifier.fillMaxWidth().heightIn(min = 24.dp), contentAlignment = Alignment.Center) {
            if (!plan.isPlaying) Text(startHint(plan.grid, shown.toLong(), range),
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val perSide = if (plan.grid.singleBeat) 2 else 3
            val fit = (maxWidth - 6.dp) / (perSide * 2)
            if (fit >= 38.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StepKeys(plan.grid, false, step, colors.onSurface, minOf(fit, 52.dp))
                    StepKeys(plan.grid, true, step, colors.onSurface, minOf(fit, 52.dp))
                }
            } else {
                // 极窄分栏按方向各占一行，保留全部按键，不要求左右滑动。
                val width = minOf(maxWidth / perSide, 48.dp)
                Column {
                    for (forward in listOf(false, true))
                        StepKeys(plan.grid, forward, step, colors.onSurface, width)
                }
            }
        }
    }
    val myEnd = ctrl.trackTiming.endUs(ctrl.trackDurationUs)
    if (now >= endUs && (!ctrl.loaded || ctrl.trackDurationUs > 0L)) {
        val clicks = plan.isPlaying && plan.grid.active && !plan.grid.countOnly && !ctrl.countOnly && !ctrl.metroMuted && ctrl.metroVolume > 0
        SupportingText(if (clicks) "分轨已结束 · 节拍器继续" else "分轨已结束", Modifier.padding(top = 6.dp))
    } else if (ctrl.loaded && ctrl.trackTiming.at(shown) < 0) {
        SupportingText("本机分轨将在 ${fmtTime(ctrl.trackTiming.scoreAt(0L))} 进入", Modifier.padding(top = 6.dp))
    } else if (ctrl.loaded && myEnd > 0L && myEnd < endUs - 1_000_000 && now > 0 && now >= myEnd) {
        SupportingText("本机分轨已放完，等其他人。", Modifier.padding(top = 6.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimelineSlider(
    shown: Double, endUs: Long, canSeek: Boolean, bookmarks: RoomBookmarks, range: PracticeLoop?,
    seek: RoomScrub, video: Boolean, grid: Grid, modifier: Modifier = Modifier,
    progressLabel: String = "房间播放进度"
) {
    val colors = MaterialTheme.colorScheme
    val scale = remember(grid, endUs) { SongScale(grid.countInStartUs(0L), endUs) }
    val progress = scale.fraction(shown)
    val markers = remember(bookmarks, grid, scale) {
        bookmarks.items.filter { it.issue(grid) == null }.map { it.exactUs(grid) }.filter { it in 0L..endUs }
            .sorted().map { scale.fraction(it.toDouble()) }
    }
    val rail = remember(colors.primary, colors.secondary) { TimelineColors(colors.primary, colors.secondary) }
    val ink = if (video) Color.White else rail.fill(shown < 0 && scale.startUs < 0, true)
    val outlineMark = colors.needsEdge(colors.secondary)
    Slider(
        value = progress,
        onValueChange = { if (canSeek && endUs > 0L) seek.move(it, scale, range) },
        onValueChangeFinished = seek::finish,
        enabled = canSeek && endUs > 0L,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = progressLabel },
        thumb = {
            Box(Modifier.size(16.dp).padding(if (canSeek) 0.dp else 3.dp).background(ink, CircleShape).colorEdge(ink, CircleShape))
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                val played = size.width * progress
                val zero = size.width * scale.fraction(0.0)
                if (range != null && endUs > 0) {
                    val left = size.width * scale.fraction(range.startUs.toDouble())
                    val right = size.width * scale.fraction(range.endUs.toDouble())
                    drawRect(colors.primary.copy(alpha = if (video) .55f else .21f),
                        Offset(left, 0f), Size((right - left).coerceAtLeast(0f), size.height))
                    for (x in listOf(left, right)) {
                        drawLine(colors.primary, Offset(x, -3.dp.toPx()), Offset(x, size.height + 3.dp.toPx()),
                            3.dp.toPx(), StrokeCap.Round)
                    }
                }
                // 轨道连续贯穿刻度间隙，所有裁切点均来自同一时间轴。
                val ticks = (size.width / 5.dp.toPx()).toInt().coerceAtLeast(2)
                fun segment(left: Float, right: Float, intro: Boolean, past: Boolean) {
                    if (right <= left) return
                    val fill = rail.fill(intro, past)
                    val width = rail.thickness(intro).dp.toPx()
                    val edge = if (video) inkFor(fill).copy(alpha = .8f)
                        else if (colors.needsEdge(fill)) colors.outline.copy(alpha = if (past) .9f else .45f)
                        else Color.Transparent
                    clipRect(left = left, right = right) {
                        val a = Offset(left, center.y)
                        val b = Offset(right, center.y)
                        if (edge != Color.Transparent) drawLine(edge, a, b, width + 2.dp.toPx())
                        drawLine(fill, a, b, width)
                        if (!video) for (i in 0..ticks) {
                            val x = size.width * i / ticks
                            if (x < left - 2.dp.toPx() || x > right + 2.dp.toPx()) continue
                            val half = size.height * if (i % 5 == 0) .46f else .26f
                            val top = Offset(x, center.y - half)
                            val bottom = Offset(x, center.y + half)
                            if (edge != Color.Transparent) drawLine(edge, top, bottom, 3.dp.toPx(), StrokeCap.Round)
                            drawLine(fill, top, bottom, 2.dp.toPx(), StrokeCap.Round)
                        }
                    }
                }
                segment(0f, minOf(played, zero), true, true)
                segment(played, zero, true, false)
                segment(zero, played, false, true)
                segment(maxOf(played, zero), size.width, false, false)
                if (scale.startUs < 0 && endUs > 0) {
                    drawLine(if (video) Color.White else colors.onSurface, Offset(zero, 0f),
                        Offset(zero, size.height), 1.dp.toPx())
                }
                var lastX = Float.NEGATIVE_INFINITY
                for (fraction in markers) {
                    val x = size.width * fraction
                    if (x - lastX < 4.dp.toPx()) continue
                    lastX = x
                    if (outlineMark || video) drawCircle(if (video) Color.Black else colors.outline, 3.5.dp.toPx(), Offset(x, 0f))
                    drawCircle(colors.secondary, 2.5.dp.toPx(), Offset(x, 0f))
                }
            }
        }
    )
}
