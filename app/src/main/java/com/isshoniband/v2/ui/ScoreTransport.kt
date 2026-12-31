package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.BackStep
import com.isshoniband.v2.sync.PlanMath
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.beatAt
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.PracticeLoop
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.VideoMode

/** 拍灯、倒计时始终观察房间时间；本机视频的文件头可能还在零秒以前。 */
internal class ScoreRoom(
    val plan: RoomPlan, val clock: DoubleState, val display: DoubleState,
    val host: Boolean, val personal: Boolean, val accent: Boolean,
    val status: String? = null, val retryAudio: (() -> Unit)? = null,
    val team: VideoTeamActions? = null
) {
    val name get() = when {
        personal -> "个人"
        host -> "全队"
        else -> "跟随主机"
    }
}

internal enum class ScoreKind(val title: String) {
    VIDEO("视频"), GP("乐谱"), GP_PREVIEW("乐谱")
}

internal class ScorePlayback(
    val canControl: Boolean, val position: DoubleState, val endUs: Long,
    val bookmarks: RoomBookmarks, val practice: PracticeLoop?, val seek: RoomScrub,
    val toggle: () -> Unit, val move: (BackStep, Boolean) -> Unit, val changeMode: (VideoMode) -> Unit,
    val room: ScoreRoom, val mode: VideoMode = VideoMode.SYNC, val grid: Grid = room.plan.grid,
    val trackStartUs: Double = 0.0, val diff: Long? = null, val stepGrid: Grid = grid,
    val kind: ScoreKind = ScoreKind.VIDEO, val ready: Boolean = true,
    val scoreInfo: (() -> String?)? = null
) {
    val isGp get() = kind != ScoreKind.VIDEO
    val standalone get() = kind == ScoreKind.GP_PREVIEW
    val localTitle get() = "本机" + kind.title
    val independent get() = mode != VideoMode.SYNC
    val following get() = mode == VideoMode.BEAT && diff != null
    val rescue get() = ready && !independent && (!isGp || room.plan.isPlaying) && practice == null
    val canStep get() = if (!isGp) ready && (independent || rescue) && endUs > 0
        else ready && (rescue || endUs > 0 && canControl &&
        (independent || !room.plan.isPlaying || practice != null))
    val showLocalPlay get() = mode == VideoMode.FREE || mode == VideoMode.BEAT && !following
    val canToggle get() = ready && canControl && (isGp || showLocalPlay) && !following && (mode != VideoMode.BEAT || room.plan.isPlaying)
    val scope get() = when {
        !isGp || independent -> localTitle
        rescue -> room.name + " · 移拍仅本机"
        else -> room.name
    }
    val toggleLabel get() = when {
        following -> if (room.personal) "跟随节拍器" else "跟随主机"
        mode == VideoMode.BEAT -> if (room.plan.isPlaying) "本机进场" else "等待起拍"
        independent -> localTitle
        else -> room.name
    }
}

internal fun startHint(grid: Grid, positionUs: Long, practice: PracticeLoop?): String {
    val target = PlanMath.startAt(positionUs, grid, practice, 0L, 0L, direct = false).targetUs
    val k = grid.beatAt(target)
    val where = when {
        practice != null && target == practice.startUs -> "A 点"
        grid.singleBeat && grid.changes.isEmpty() -> "第 ${k + 1} 拍"
        else -> "第 ${grid.barOf(k)} 小节"
    }
    val beats = if (grid.arrangement == null) grid.totalCountInBeats else
        (grid.beatIndexAtOrAfter(target.toDouble()) - grid.beatIndexAtOrAfter(grid.countInStartUs(target).toDouble())).toInt()
    return if (beats == 0) "从${where}开始" else "预备 $beats 拍 · ${where}进"
}

internal fun scoreLabel(grid: Grid, positionUs: Long): String {
    val k = grid.beatAt(positionUs)
    if (k < 0) return "−${-k} 拍"
    if (grid.singleBeat && grid.changes.isEmpty()) return "第 ${k + 1} 拍"
    return "${grid.barOf(k)} 小节 · ${grid.posInBar(k) + 1} 拍"
}

private val Deck = Color(0xDF161821)

@Composable
internal fun VideoModeSwitch(
    mode: VideoMode, onMode: (VideoMode) -> Unit, modifier: Modifier = Modifier, darkDeck: Boolean = false,
    shortScale: Float = 1f
) {
    val colors = MaterialTheme.colorScheme
    val base = if (darkDeck) Color.White.copy(alpha = .12f) else colors.surfaceVariant
    val text = if (darkDeck) Color.White else colors.onSurfaceVariant
    BoxWithConstraints(modifier) {
        val short = darkDeck || maxWidth < 210.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val font = with(LocalDensity.current) {
            (if (short) 12.dp * shortScale.coerceAtLeast(.9f) else 14.dp * fontScale.coerceIn(1f, 1.3f)).toSp()
        }
        Row(Modifier.fillMaxWidth().height(48.dp).videoArea(VideoArea.MODE).clip(CircleShape).background(base)
            .selectableGroup()) {
            for (option in VideoMode.entries) {
                val active = option == mode
                Box(Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .background(if (active) colors.primary else Color.Transparent)
                    .semantics { contentDescription = option.label }
                    .selectable(active, role = Role.RadioButton) { if (!active) onMode(option) },
                    contentAlignment = Alignment.Center) {
                    Text(if (short) option.shortLabel else option.label, maxLines = 1, fontSize = font,
                        lineHeight = font * 1.25f, fontWeight = FontWeight.SemiBold,
                        color = if (active) inkFor(colors.primary) else text)
                }
            }
        }
    }
}

@Composable
internal fun ScoreTransport(player: ScorePlayback, playing: Boolean, expand: () -> Unit) {
    if (player.isGp) ScoreDeck(player, playing, expand) else VideoDock(player, playing, expand)
}

internal fun alignmentLabel(diff: Long?, title: String = "视频"): String = when {
    diff == null -> "待对拍"
    diff > 0 -> "${title}提前 $diff 拍"
    diff < 0 -> "${title}落后 ${-diff} 拍"
    else -> "已对齐"
}

@Composable
internal fun ClockReadout(player: ScorePlayback, modifier: Modifier, singleLine: Boolean = false) {
    val time by remember(player) {
        derivedStateOf {
            val now = player.seek.preview?.toDouble() ?: player.position.doubleValue
            val duration = if (player.endUs > 0) fmtTime(player.endUs.toDouble()) else "–:––"
            "${fmtTime(now)} / $duration"
        }
    }
    val detail by remember(player) {
        derivedStateOf {
            if (player.mode == VideoMode.BEAT) alignmentLabel(player.diff, player.kind.title)
            else if (player.isGp && player.rescue) player.scope
            else if (player.independent) player.scoreInfo?.invoke() ?: (player.localTitle + " · 自由")
            else if ((!player.isGp || player.canControl) && !player.room.plan.isPlaying)
                startHint(player.grid, player.seek.preview ?: player.position.doubleValue.toLong(), player.practice)
            else player.scoreInfo?.invoke() ?: scoreLabel(player.grid, player.seek.preview ?: player.position.doubleValue.toLong())
        }
    }
    val font = with(LocalDensity.current) { 12.dp.toSp() }
    if (singleLine) {
        Text("$time    ·    $detail", modifier, color = Color.White,
            fontSize = font, lineHeight = font * 1.3f, fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis, maxLines = 1)
        return
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(time, color = Color.White, fontSize = font, lineHeight = font * 1.35f,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(detail, color = Color.White.copy(alpha = .87f), fontSize = font, lineHeight = font * 1.35f,
            textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
internal fun ScoreRail(player: ScorePlayback, modifier: Modifier) {
    val now = player.seek.preview?.toDouble() ?: player.position.doubleValue
    TimelineSlider(now, player.endUs, true, player.bookmarks, player.practice,
        player.seek, video = true, grid = player.grid, modifier = modifier.padding(horizontal = 8.dp),
        progressLabel = if (player.independent) player.localTitle + "进度" else "房间播放进度")
}

internal fun ScorePlayback.canSeek(playing: Boolean) = ready && endUs > 0 && when (mode) {
    VideoMode.FREE -> true
    VideoMode.BEAT -> false
    VideoMode.SYNC -> isGp && canControl && !playing
}

/** 分栏时的紧凑控制。全屏使用同一套模式、时间和步进控件。 */
@Composable
private fun ScoreDeck(player: ScorePlayback, playing: Boolean, open: () -> Unit) {
    val canSeek = player.canSeek(playing)
    BoxWithConstraints(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .background(Deck, RoundedCornerShape(22.dp)).padding(4.dp)) {
        val available = maxWidth
        val wide = available >= 678.dp
        val ownClock = available < 342.dp
        val inlineRail = ownClock || (!wide && available >= 446.dp)
        val center = Alignment.CenterVertically
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (ownClock) {
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = center) {
                    ClockReadout(player, Modifier.width(134.dp.coerceAtMost(available)))
                    if (canSeek) ScoreRail(player, Modifier.weight(1f))
                }
            } else if (canSeek && !inlineRail) {
                ScoreRail(player, Modifier.fillMaxWidth().height(48.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = center) {
                if (!player.standalone) VideoModeSwitch(player.mode, player.changeMode,
                    Modifier.width(150.dp.coerceAtMost((available - 48.dp).coerceAtLeast(0.dp))), darkDeck = true)
                if (wide) {
                    Spacer(Modifier.weight(1f))
                    ClockReadout(player, Modifier.width(134.dp))
                    TransportKeys(player, playing, {}, false)
                    Spacer(Modifier.weight(1f))
                } else if (ownClock) {
                    Spacer(Modifier.weight(1f))
                } else {
                    ClockReadout(player, Modifier.width(134.dp))
                    if (canSeek && inlineRail) ScoreRail(player, Modifier.weight(1f))
                    else Spacer(Modifier.weight(1f))
                }
                ScoreKey(Key.Expand, action = open)
            }
            if (!wide) {
                Box(Modifier.horizontalScroll(rememberScrollState())) {
                    TransportKeys(player, playing, {}, available < 336.dp)
                }
            }
        }
    }
}

internal enum class Key(val title: String) {
    Marks("书签"), Play("播放"), Pause("暂停"), Expand("全屏"), Shrink("退出全屏"), Rewind("回到开头")
}

@Composable
internal fun TransportKeys(
    player: ScorePlayback, playing: Boolean, touched: () -> Unit, split: Boolean, iconScale: Float = 1f,
    stepWidth: Dp = 48.dp, playInHeader: Boolean = false
) {
    val move: (BackStep, Boolean) -> Unit = { step, direction -> touched(); player.move(step, direction) }
    val scope = if (!player.isGp || player.rescue || player.independent) player.localTitle else player.room.name
    val steps: @Composable (Boolean, Boolean?) -> Unit = { forward, large ->
        StepGroup(player.stepGrid, forward, move, Color.White, stepWidth, player.canStep, large, scope, iconScale)
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (split) Row { steps(false, true); steps(true, true) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            steps(false, if (split) false else null)
            if (!player.isGp && playInHeader) {
                // 窄分栏把本机播放放在信息行，六个步进键仍在同一行。
            } else if (!player.isGp && !player.showLocalPlay) {
                // 与上方房间播放键共轴。进场和切换模式都不改变拍键位置。
                Box(Modifier.size(stepWidth, 48.dp), contentAlignment = Alignment.Center) {
                    val font = with(LocalDensity.current) { 11.dp.toSp() }
                    Text("本机", color = Color.White.copy(alpha = .78f), fontSize = font, lineHeight = font * 1.25f)
                }
            } else if (player.following || (!player.independent && !player.canControl)) {
                Box(Modifier.size(48.dp).semantics { contentDescription = player.toggleLabel },
                    contentAlignment = Alignment.Center) {
                    Text("跟随", color = Color.White.copy(alpha = .82f), style = MaterialTheme.typography.labelMedium)
                }
            } else {
                ScoreKey(if (playing) Key.Pause else Key.Play, player.toggleLabel, width = stepWidth,
                    enabled = player.canToggle, iconScale = iconScale) { touched(); player.toggle() }
            }
            steps(true, if (split) false else null)
        }
    }
}

@Composable
internal fun StepKeys(grid: Grid, forward: Boolean, move: (BackStep, Boolean) -> Unit, ink: Color, width: Dp) {
    StepGroup(grid, forward, move, ink, width, true)
}

@Composable
internal fun StepGroup(
    grid: Grid, forward: Boolean, move: (BackStep, Boolean) -> Unit, color: Color,
    width: Dp, enabled: Boolean, large: Boolean? = null, scope: String = "", iconScale: Float = 1f,
    includeFour: Boolean = true
) {
    val ink = if (enabled) color else color.copy(alpha = .4f)
    val steps = if (forward) BackStep.entries else BackStep.entries.asReversed()
    Row {
        for (step in steps) {
            if (!includeFour && step == BackStep.FOUR_BARS) continue
            if (large != null && (step != BackStep.BEAT) != large) continue
            if (step == BackStep.BAR && grid.singleBeat) continue
            val label = when (step) {
                BackStep.BEAT -> "1拍"
                BackStep.BAR -> "1节"
                BackStep.FOUR_BARS -> if (grid.singleBeat) "4拍" else "4节"
            }
            val title = scope + (if (forward) "前进" else "后退") + label.replace("节", "小节")
            Box(Modifier.width(width).height(48.dp).clip(CircleShape).semantics { contentDescription = title }
                .clickable(enabled = enabled, role = Role.Button) { move(step, forward) },
                contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(minOf(32.dp * iconScale.coerceAtLeast(.86f), (width - 2.dp).coerceAtLeast(1.dp)))) {
                    scale(if (forward) -1f else 1f, 1f) {
                        val u = size.width / 34
                        val pen = 1.7f * u
                        drawArc(ink, -134f, 307f, false, Offset(1.5f*u, 1.5f*u), Size(31f*u,31f*u),
                            style = Stroke(pen, cap = StrokeCap.Round))
                        val tip = Offset(6.24f*u, 5.85f*u)
                        drawLine(ink, tip, Offset(6.24f*u, .9f*u), pen, StrokeCap.Round)
                        drawLine(ink, tip, Offset(11.2f*u, 5.85f*u), pen, StrokeCap.Round)
                    }
                }
                val font = with(LocalDensity.current) { minOf(11.dp, width / 2.65f).toSp() }
                Text(label, color = ink, fontSize = font, lineHeight = font, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun ScoreKey(
    key: Key, scope: String = "", width: Dp = 48.dp,
    enabled: Boolean = true, iconScale: Float = 1f, foreground: Color = Color.White, action: () -> Unit
) {
    val transport = key == Key.Play || key == Key.Pause
    val fill = if (transport) MaterialTheme.colorScheme.primary else Color.Transparent
    val ink = if (transport && enabled) inkFor(fill) else foreground.copy(alpha = if (enabled) 1f else .4f)
    Box(Modifier.width(width).height(48.dp).clip(CircleShape)
        .semantics { contentDescription = scope + key.title }
        .clickable(enabled = enabled, role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
        if (transport) Box(Modifier.size(minOf(36.dp * iconScale, width)).background(if (enabled) fill else Color.White.copy(alpha = .1f), CircleShape))
        Canvas(Modifier.size(23.dp * iconScale)) {
            val u = size.width / 26
            val pen = 2.1f * u
            when (key) {
                Key.Rewind -> {
                    drawLine(ink, Offset(4f * u, 4f * u), Offset(4f * u, 22f * u), pen, StrokeCap.Round)
                    drawPath(Path().apply {
                        moveTo(21f * u, 4f * u)
                        lineTo(7f * u, 13f * u)
                        lineTo(21f * u, 22f * u)
                        close()
                    }, ink)
                }
                Key.Marks -> drawPath(Path().apply {
                    moveTo(6f * u, 3f * u); lineTo(20f * u, 3f * u); lineTo(20f * u, 23f * u)
                    lineTo(13f * u, 18f * u); lineTo(6f * u, 23f * u); close()
                }, ink, style = Stroke(1.9f * u))
                Key.Play -> drawPath(Path().apply {
                    moveTo(6.5f * u, 3.5f * u)
                    lineTo(22.5f * u, center.y)
                    lineTo(6.5f * u, 22.5f * u)
                    close()
                }, ink)
                Key.Pause -> for (x in listOf(6f, 15.5f)) {
                    drawRect(ink, Offset(x * u, 4f * u), Size(4.5f * u, 18f * u))
                }
                Key.Expand, Key.Shrink -> {
                    val outer = key == Key.Expand
                    for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) {
                        val r = if (outer) 9f else 3.5f
                        val span = (if (outer) -5.5f else 5.5f) * u
                        val p = center + Offset(r * u * x, r * u * y)
                        drawLine(ink, p, p + Offset(x * span, 0f), pen, StrokeCap.Round)
                        drawLine(ink, p, p + Offset(0f, y * span), pen, StrokeCap.Round)
                    }
                }
            }
        }
    }
}
