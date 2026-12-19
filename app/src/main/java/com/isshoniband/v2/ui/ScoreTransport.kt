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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.BackStep
import com.isshoniband.v2.sync.beatAt
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.PracticeLoop
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.VideoMode

internal class ScorePlayback(
    val canControl: Boolean, val position: DoubleState, val endUs: Long,
    val bookmarks: RoomBookmarks, val practice: PracticeLoop?, val seek: RoomScrub,
    val toggle: () -> Unit, val move: (BackStep, Boolean) -> Unit, val changeMode: (VideoMode) -> Unit,
    val mode: VideoMode = VideoMode.SYNC, val grid: Grid = Grid(), val trackStartUs: Double = 0.0, val diff: Long? = null
) {
    val independent get() = mode != VideoMode.SYNC
}

internal fun scoreLabel(grid: Grid, positionUs: Long): String {
    val k = grid.beatAt(positionUs)
    if (k < 0) return "−${-k} 拍"
    if (grid.singleBeat) return "第 ${k + 1} 拍"
    val count = grid.beatsPerBar
    return "${k / count + 1} 小节 · ${k % count + 1} 拍"
}

private val Deck = Color(0xDF161821)

@Composable
internal fun VideoModeSwitch(
    mode: VideoMode, onMode: (VideoMode) -> Unit, modifier: Modifier = Modifier, darkDeck: Boolean = false
) {
    val colors = MaterialTheme.colorScheme
    val base = if (darkDeck) Color.White.copy(alpha = .12f) else colors.surfaceVariant
    val text = if (darkDeck) Color.White else colors.onSurfaceVariant
    BoxWithConstraints(modifier) {
        val short = darkDeck || maxWidth < 210.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val font = with(LocalDensity.current) {
            (if (short) 12.dp else 14.dp * fontScale.coerceIn(1f, 1.3f)).toSp()
        }
        Row(Modifier.fillMaxWidth().height(48.dp).clip(CircleShape).background(base)
            .padding(3.dp).selectableGroup()) {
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
internal fun ScoreFloating(player: ScorePlayback, playing: Boolean, touched: () -> Unit, open: () -> Unit, marks: (() -> Unit)? = null) {
    ScoreDeck(player, playing, touched, open, marks, fullscreen = true)
}

@Composable
internal fun ScoreTransport(player: ScorePlayback, playing: Boolean, expand: () -> Unit) {
    ScoreDeck(player, playing, {}, expand, null, fullscreen = false)
}

private fun alignmentLabel(diff: Long?): String = when {
    diff == null -> "待对拍"
    diff > 0 -> "视频提前 $diff 拍"
    diff < 0 -> "视频落后 ${-diff} 拍"
    else -> "已对齐"
}

@Composable
private fun ClockReadout(player: ScorePlayback, modifier: Modifier) {
    val time by remember(player) {
        derivedStateOf {
            val now = player.seek.preview?.toDouble() ?: player.position.doubleValue
            val duration = if (player.endUs > 0) fmtTime(player.endUs.toDouble()) else "–:––"
            "${fmtTime(now)} / $duration"
        }
    }
    val detail by remember(player) {
        derivedStateOf {
            if (player.mode == VideoMode.BEAT) alignmentLabel(player.diff)
            else scoreLabel(player.grid, player.seek.preview ?: player.position.doubleValue.toLong())
        }
    }
    val font = with(LocalDensity.current) { 12.dp.toSp() }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(time, color = Color.White, fontSize = font, lineHeight = font * 1.35f,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(detail, color = Color.White.copy(alpha = .87f), fontSize = font, lineHeight = font * 1.35f,
            textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
private fun ScoreRail(player: ScorePlayback, modifier: Modifier) {
    val now = player.seek.preview?.toDouble() ?: player.position.doubleValue
    TimelineSlider(now, player.endUs, true, player.bookmarks, player.practice,
        player.seek, video = true, grid = player.grid, modifier = modifier.padding(horizontal = 8.dp),
        progressLabel = if (player.independent) "本机视频进度" else "房间播放进度")
}

@Composable
private fun ScoreDeck(
    player: ScorePlayback, playing: Boolean, touched: () -> Unit,
    open: () -> Unit, marks: (() -> Unit)?, fullscreen: Boolean
) {
    val canSeek = player.endUs > 0 && when (player.mode) {
        VideoMode.FREE -> true
        VideoMode.BEAT -> false
        VideoMode.SYNC -> player.canControl && !playing
    }
    val count = if (player.grid.singleBeat) 5 else 7
    val actionWidth = if (fullscreen) 96.dp else 48.dp
    val switchWidth = 150.dp
    val clockWidth = 120.dp
    val fixedWidth = switchWidth + actionWidth + clockWidth + 8.dp
    val wideWidth = fixedWidth + 48.dp * 7
    BoxWithConstraints(Modifier.widthIn(max = if (fullscreen) wideWidth + 8.dp else 720.dp)
        .fillMaxWidth().background(Deck, RoundedCornerShape(22.dp)).padding(4.dp)) {
        val available = maxWidth
        val wide = available >= fixedWidth + 40.dp * 7
        val ownClock = !wide && maxWidth < switchWidth + actionWidth + clockWidth
        val inlineRail = ownClock || (!wide && available >= switchWidth + actionWidth + clockWidth + 104.dp)
        val keySpace = if (wide) available - fixedWidth else available
        val keyWidth = with(LocalDensity.current) { (keySpace.roundToPx() / count).toDp().coerceIn(36.dp, 48.dp) }
        val center = Alignment.CenterVertically
        // 进度条单独成行时只向上扩展，底部的模式、时间和步进键不跟着跳动。
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (ownClock) {
                Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = center) {
                    ClockReadout(player, Modifier.width(clockWidth.coerceAtMost(available)))
                    if (canSeek) ScoreRail(player, Modifier.weight(1f))
                }
            } else if (canSeek && !inlineRail) {
                ScoreRail(player, Modifier.fillMaxWidth().height(40.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = center) {
                VideoModeSwitch(player.mode, { touched(); player.changeMode(it) },
                    Modifier.width(switchWidth.coerceAtMost((available - actionWidth).coerceAtLeast(0.dp))),
                    darkDeck = true)
                if (wide) {
                    Spacer(Modifier.weight(1f))
                    ClockReadout(player, Modifier.width(clockWidth))
                    TransportKeys(player, playing, touched, keyWidth)
                    Spacer(Modifier.weight(1f))
                } else if (ownClock) {
                    Spacer(Modifier.weight(1f))
                } else {
                    ClockReadout(player, Modifier.width(clockWidth))
                    if (canSeek && inlineRail) ScoreRail(player, Modifier.weight(1f))
                    else Spacer(Modifier.weight(1f))
                }
                if (marks != null) ScoreKey(Key.Marks, action = marks)
                else if (fullscreen) Spacer(Modifier.width(48.dp))
                ScoreKey(if (fullscreen) Key.Shrink else Key.Expand, action = open)
            }
            if (!wide) {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = center) {
                    TransportKeys(player, playing, touched, keyWidth)
                }
            }
        }
    }
}

private enum class Key(val title: String) {
    Marks("书签"), Play("播放"), Pause("暂停"), Expand("全屏"), Shrink("退出全屏")
}

@Composable
private fun TransportKeys(player: ScorePlayback, playing: Boolean, touched: () -> Unit, width: Dp) {
    val enabled = player.canControl && player.endUs > 0
    val move: (BackStep, Boolean) -> Unit = { step, direction -> touched(); player.move(step, direction) }
    StepGroup(player.grid, false, move, Color.White, width, enabled)
    ScoreKey(if (playing) Key.Pause else Key.Play, if (player.independent) "本机视频" else "同步",
        width, player.canControl) { touched(); player.toggle() }
    StepGroup(player.grid, true, move, Color.White, width, enabled)
}

@Composable
internal fun StepKeys(grid: Grid, forward: Boolean, move: (BackStep, Boolean) -> Unit, ink: Color, width: Dp) {
    StepGroup(grid, forward, move, ink, width, true)
}

@Composable
private fun StepGroup(
    grid: Grid, forward: Boolean, move: (BackStep, Boolean) -> Unit, color: Color,
    width: Dp, enabled: Boolean
) {
    val ink = if (enabled) color else color.copy(alpha = .4f)
    val steps = if (forward) BackStep.entries else BackStep.entries.asReversed()
    Row {
        for (step in steps) {
            if (step == BackStep.BAR && grid.singleBeat) continue
            val label = when (step) {
                BackStep.BEAT -> "1拍"
                BackStep.BAR -> "1节"
                BackStep.FOUR_BARS -> if (grid.singleBeat) "4拍" else "4节"
            }
            val title = (if (forward) "前进" else "后退") + label.replace("节", "小节")
            Box(Modifier.width(width).height(48.dp).clip(CircleShape).semantics { contentDescription = title }
                .clickable(enabled = enabled, role = Role.Button) { move(step, forward) },
                contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(32.dp)) {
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
                val font = with(LocalDensity.current) { 11.dp.toSp() }
                Text(label, color = ink, fontSize = font, lineHeight = font, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ScoreKey(
    key: Key, scope: String = "", width: Dp = 48.dp,
    enabled: Boolean = true, action: () -> Unit
) {
    val transport = key == Key.Play || key == Key.Pause
    val fill = if (transport) MaterialTheme.colorScheme.primary else Color.Transparent
    val ink = if (transport && enabled) inkFor(fill) else Color.White.copy(alpha = if (enabled) 1f else .4f)
    Box(Modifier.width(width).height(48.dp).clip(CircleShape)
        .semantics { contentDescription = scope + key.title }
        .clickable(enabled = enabled, role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
        if (transport) Box(Modifier.size(36.dp).background(if (enabled) fill else Color.White.copy(alpha = .1f), CircleShape))
        Canvas(Modifier.size(23.dp)) {
            val u = size.width / 26
            val pen = 2.1f * u
            when (key) {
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
