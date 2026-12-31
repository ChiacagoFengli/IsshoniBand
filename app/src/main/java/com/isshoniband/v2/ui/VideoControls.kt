package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** 只有主机拿得到这些回调。本机音画的播放与步进不经过这里。 */
internal class VideoTeamActions(
    val endUs: Long, val bookmarks: RoomBookmarks, val range: PracticeLoop?, val seek: RoomScrub,
    val rewind: () -> Unit, val toggle: () -> Unit, val move: (BackStep, Boolean) -> Unit
)

@Composable
internal fun VideoTeamProgress(room: ScoreRoom) {
    val team = room.team?.takeIf { room.host && it.endUs > 0 && !room.plan.isPlaying } ?: return
    val now = team.seek.preview?.toDouble() ?: room.display.doubleValue
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(room.name, style = MaterialTheme.typography.labelMedium)
        TimelineSlider(now, team.endUs, true, team.bookmarks, team.range, team.seek, false, room.plan.grid,
            Modifier.weight(1f).padding(horizontal = 12.dp))
        Text(fmtTime(now), style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

internal fun foldAfterDrag(folded: Boolean, distanceDp: Float) = when {
    distanceDp <= -24f -> true
    distanceDp >= 24f -> false
    else -> folded
}

/** 手势仅挂在固定区。越过系统滑动阈值后接管，不让滑动变成启停操作。 */
internal fun Modifier.foldHeader(folded: Boolean, change: (Boolean) -> Unit) =
    pointerInput(folded) {
        var total = 0f
        detectVerticalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { change(foldAfterDrag(folded, total / density)) },
            onVerticalDrag = { touch, delta -> touch.consume(); total += delta }
        )
    }

@Composable
internal fun FoldArrow(folded: Boolean, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(48.dp)) {
        Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Default.KeyboardArrowDown, if (folded) "展开控制区" else "收起控制区",
                Modifier.size(20.dp).rotate(if (folded) 0f else 180f))
        }
    }
}

@Composable
internal fun SplitRoomPulse(room: ScoreRoom, compactPlay: Boolean) {
    val plan = room.plan
    val beat by remember(plan, room.clock) { derivedStateOf(structuralEqualityPolicy()) {
        readBeat(plan, room.clock.doubleValue, showPosition = true)
    } }
    val colors = MaterialTheme.colorScheme
    val base = colors.surfaceVariant
    val light = colors.secondary.takeIf { contrast(it, base) >= 2.5f } ?: colors.onSurface
    val team = room.team?.takeIf { room.host && compactPlay }
    val tempo = beat.tempo + " BPM"
    Row(Modifier.fillMaxWidth().height(50.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().background(base, RoundedCornerShape(15.dp))
            .padding(horizontal = 9.dp).clearAndSetSemantics {
                contentDescription = room.name + "，" + tempo + "，" + beat.caption
            }) {
            val narrow = maxWidth < 170.dp
            val tempoLabel = if (maxWidth < 126.dp) beat.tempo else tempo
            val label = if (narrow) beat.caption.replace("第 ", "").replace(" ", "") else beat.caption
            val font = with(LocalDensity.current) {
                minOf(12.dp * fontScale.coerceIn(1f, 1.15f), maxWidth / (if (narrow) 11f else 14f)).toSp()
            }
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(tempoLabel, color = colors.onSurface,
                        fontSize = font, lineHeight = font * 1.3f, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(label, color = colors.onSurface, fontSize = font, lineHeight = font * 1.3f,
                        fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                Spacer(Modifier.height(4.dp))
                BeatLampRow(beat, room.accent, light, light, colors.onSurface)
            }
        }
        if (team != null) ScoreKey(if (plan.isPlaying) Key.Pause else Key.Play,
            if (room.personal) "练习" else "全队", iconScale = 1.2f, action = team.toggle)
    }
}

/** 分栏固定两排。第一排控制房间启停，第二排的左右两对键始终直接可点。 */
@Composable
internal fun VideoRoomPanel(room: ScoreRoom) {
    val team = room.team?.takeIf { room.host } ?: return
    val plan = room.plan
    val color = MaterialTheme.colorScheme.onSurface
    val base = MaterialTheme.colorScheme.surfaceVariant
    Column(Modifier.fillMaxWidth().videoArea(VideoArea.TEAM).padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TransportControls(true, plan.isPlaying, compact = true, looping = team.range != null,
            onStop = team.rewind, onPlayPause = team.toggle)
        BoxWithConstraints(Modifier.fillMaxWidth().height(48.dp).background(base, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center) {
            val label = if (room.personal) "练习" else "全队"
            val cell = minOf(maxWidth / (if (plan.grid.singleBeat) 2 else 4), 80.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StepGroup(plan.grid, false, team.move, color, cell, team.endUs > 0, scope = label, includeFour = false)
                StepGroup(plan.grid, true, team.move, color, cell, team.endUs > 0, scope = label, includeFour = false)
            }
        }
    }
}

/** 上下两组共用同一格宽与中心，最外两格上方是回开头和范围，下方是 ±4 节。 */
@Composable
internal fun VideoRoomStrip(room: ScoreRoom, strip: RoomStrip, touched: () -> Unit) {
    val team = room.team?.takeIf { room.host } ?: return
    val label = if (room.personal) "练习" else "全队"
    val grid = room.plan.grid
    val move: (BackStep, Boolean) -> Unit = { step, forward -> touched(); team.move(step, forward) }
    val cell = strip.cell.dp
    Box(Modifier.fillMaxSize().videoArea(VideoArea.TEAM)
        .background(ScoreInk.copy(alpha = .88f), RoundedCornerShape(18.dp)),
        contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ScoreKey(Key.Rewind, label, width = cell) { touched(); team.rewind() }
            StepGroup(grid, false, move, Color.White, cell, team.endUs > 0, scope = label, includeFour = false)
            ScoreKey(if (room.plan.isPlaying) Key.Pause else Key.Play, label, width = cell) { touched(); team.toggle() }
            StepGroup(grid, true, move, Color.White, cell, team.endUs > 0, scope = label, includeFour = false)
            Box(Modifier.width(cell), contentAlignment = Alignment.Center) {
                val font = with(LocalDensity.current) { 12.dp.toSp() }
                Text(label, color = Color.White, fontSize = font, lineHeight = font * 1.3f, fontWeight = FontWeight.Bold)
            }
        }
    }
}

internal data class DockLayout(
    val fullModes: Boolean, val modeInHeader: Boolean, val playInHeader: Boolean,
    val cell: Float, val inlineInfo: Boolean, val infoHeight: Int
) {
    val height get() = 48 + infoHeight
}

/** 主操作始终同排，空间不足时先合并模式选择，再把模式和播放移到信息栏。 */
internal fun videoDockLayout(width: Float, height: Float, seek: Boolean, singleBeat: Boolean = false): DockLayout {
    val count = if (singleBeat) 4 else 6
    val keys = (count + 1) * 48
    val full = width >= keys + 48 + 144 + 4
    val modeAbove = width < keys + 48 + 60 + 4
    val playAbove = width < keys + 48 + 4
    val available = width - 48 - (if (modeAbove) 0 else if (full) 144 else 60) - (if (playAbove) 0 else 48)
    val cell = ((available - 2) / count).coerceIn(1f, 48f)
    val inline = full && width >= keys + 48 + 144 + 142 + (if (seek) 112 else 0)
    val info = when {
        inline -> 0
        modeAbove || seek -> 48
        height < 190f -> 22
        else -> 26
    }
    return DockLayout(full, modeAbove, playAbove, cell, inline, info)
}

@Composable
private fun CompactModes(player: ScorePlayback) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val font = with(LocalDensity.current) { 12.dp.toSp() }
    Box(Modifier.width(60.dp).height(48.dp).videoArea(VideoArea.MODE), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().clip(CircleShape).clickable(role = Role.Button) { open = true },
            contentAlignment = Alignment.Center) {
            Text(player.mode.shortLabel + " ▾", fontSize = font, lineHeight = font * 1.25f,
                color = inkFor(colors.primary), fontWeight = FontWeight.Bold,
                modifier = Modifier.background(colors.primary, CircleShape).padding(horizontal = 8.dp, vertical = 8.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false },
            shadowElevation = 0.dp, shape = RoundedCornerShape(18.dp)) {
            for (option in VideoMode.entries) DropdownMenuItem(text = {
                Text(option.label + if (option == player.mode) "  ✓" else "")
            }, onClick = {
                open = false
                if (option != player.mode) player.changeMode(option)
            })
        }
    }
}

@Composable
private fun VideoInfo(player: ScorePlayback, modifier: Modifier, rail: Boolean, singleLine: Boolean) {
    if (rail) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            val time by remember(player) { derivedStateOf {
                val pos = player.seek.preview?.toDouble() ?: player.position.doubleValue
                fmtTime(pos) + " / " + fmtTime(player.endUs.toDouble())
            } }
            val font = with(LocalDensity.current) { 12.dp.toSp() }
            Text(time, color = Color.White, maxLines = 1, fontSize = font, lineHeight = font * 1.2f)
            ScoreRail(player, Modifier.weight(1f))
        }
    } else ClockReadout(player, modifier, singleLine)
}

@Composable
internal fun VideoDock(player: ScorePlayback, playing: Boolean, expand: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().videoArea(VideoArea.DOCK)
        .background(ScoreInk.copy(alpha = .86f), RoundedCornerShape(16.dp))) {
        val seek = player.canSeek(playing)
        val layout = videoDockLayout(maxWidth.value, maxHeight.value, seek, player.stepGrid.singleBeat)
        val mode = @Composable {
            if (layout.fullModes) VideoModeSwitch(player.mode, player.changeMode, Modifier.width(144.dp), darkDeck = true)
            else CompactModes(player)
        }
        Column(Modifier.fillMaxWidth()) {
            if (!layout.inlineInfo) {
                Row(Modifier.fillMaxWidth().height(layout.infoHeight.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (layout.modeInHeader) mode()
                    VideoInfo(player, Modifier.weight(1f).padding(horizontal = 4.dp), seek, !layout.modeInHeader)
                    if (layout.playInHeader && player.showLocalPlay) {
                        ScoreKey(if (playing) Key.Pause else Key.Play, player.toggleLabel,
                            enabled = player.canToggle, action = player.toggle)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!layout.modeInHeader) mode()
                if (layout.inlineInfo) {
                    ClockReadout(player, Modifier.width(134.dp))
                    if (seek) ScoreRail(player, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                }
                Box(if (layout.inlineInfo) Modifier else Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    TransportKeys(player, playing, {}, split = false, stepWidth = layout.cell.dp,
                        playInHeader = layout.playInHeader)
                }
                ScoreKey(Key.Expand, action = expand)
            }
        }
    }
}

/** 在同一 Compose 窗口绘制，不创建抢走触摸的弹窗。坐标来自实际模式键，兼容用户自定义位置。 */
internal enum class VideoArea { MODE, DOCK, TEAM, CAPTION, NOTICE }
internal class VideoBounds {
    val areas = mutableStateMapOf<Any, IntRect>()
}
internal val LocalVideoBounds = staticCompositionLocalOf<VideoBounds?> { null }

@Composable
internal fun Modifier.videoArea(tag: Any): Modifier {
    val bounds = LocalVideoBounds.current ?: return this
    DisposableEffect(bounds, tag) {
        onDispose { bounds.areas.remove(tag) }
    }
    return onGloballyPositioned {
        val r = it.boundsInRoot()
        if (r.isEmpty) bounds.areas.remove(tag)
        else bounds.areas[tag] = IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
    }
}

internal fun warningPosition(stage: IntRect, anchor: IntRect?, size: IntSize, gap: Int,
                             occupied: Collection<IntRect> = emptyList()): IntOffset {
    val center = anchor?.center?.x ?: stage.center.x
    val x = (center - size.width / 2).coerceIn(stage.left, maxOf(stage.left, stage.right - size.width))
    val above = (anchor?.top ?: stage.bottom) - gap - size.height
    val below = (anchor?.bottom ?: stage.top) + gap
    val avoid = occupied + listOfNotNull(anchor)
    val xs = listOf(x, stage.left, stage.right - size.width) +
        avoid.flatMap { listOf(it.right + gap, it.left - size.width - gap) }
    val ys = listOf(above, below, stage.top, stage.bottom - size.height) +
        avoid.flatMap { listOf(it.top - gap - size.height, it.bottom + gap) }
    var best: IntOffset? = null
    var distance = Int.MAX_VALUE
    for (y in ys) for (left in xs) {
        if (left < stage.left || left + size.width > stage.right || y < stage.top || y + size.height > stage.bottom) continue
        val rect = IntRect(left, y, left + size.width, y + size.height)
        if (avoid.any { it.overlaps(rect) }) continue
        val score = kotlin.math.abs(left - x) + kotlin.math.abs(y - above)
        if (score < distance) {
            distance = score
            best = IntOffset(left - stage.left, y - stage.top)
        }
    }
    // 极窄窗口实在放不下仍然绕开模式键。提示不接管触摸，也不移动任何控件。
    if (best != null) return best
    val y = if (above >= stage.top) above else below
    return IntOffset(x - stage.left, (y - stage.top).coerceIn(0, (stage.height - size.height).coerceAtLeast(0)))
}

@Composable
internal fun rememberTempoWarning(player: ScorePlayback): Boolean {
    val grid = player.room.plan.grid
    if (player.isGp || player.mode != VideoMode.BEAT || !grid.variableTempo) return false
    val segment by remember(player) { derivedStateOf {
        val now = grid.fractionalBeat(player.room.display.doubleValue)
        grid.tempoWarningAt(now, player.diff ?: 0)
    } }
    var showing by remember(grid) { mutableStateOf(false) }
    // 已在对拍时提前四拍提醒，切入窗口时同样提醒。窗口内反复移拍不重置计时。
    LaunchedEffect(grid, segment) {
        if (segment != null) {
            showing = true
            delay(2200)
            showing = false
        } else if (showing) {
            delay(800)
            showing = false
        }
    }
    return showing
}

@Composable
internal fun TempoWarning(bounds: VideoBounds, modifier: Modifier) {
    var stage by remember { mutableStateOf(IntRect.Zero) }
    var bubbleSize by remember { mutableStateOf(IntSize.Zero) }
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    val font = with(LocalDensity.current) { (13.dp * fontScale.coerceIn(1f, 1.25f)).toSp() }
    val position by remember(bounds, gap) { derivedStateOf {
        warningPosition(stage, bounds.areas[VideoArea.MODE], bubbleSize, gap, bounds.areas.values)
    } }
    Box(modifier.onGloballyPositioned {
        val r = it.boundsInRoot()
        stage = IntRect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
    }) {
        Text("⚠ 变速段不建议使用对拍模式", color = Color.White,
            fontSize = font, lineHeight = font * 1.35f, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.absoluteOffset { position }
                .graphicsLayer { alpha = if (bubbleSize == IntSize.Zero || stage == IntRect.Zero) 0f else 1f }
                .onGloballyPositioned { bubbleSize = it.size }
                .semantics { liveRegion = LiveRegionMode.Polite }
                .background(Color(0xB81A1B21), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp))
    }
}
