package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isshoniband.v2.sync.VideoMode

internal val ScoreInk = Color(0xff161b27)

/** 编辑器与看谱共用同一个布局和控件。手势由外层决定，不在演奏时注册拖动。 */
@Composable
internal fun ScoreGroup(
    group: ControlGroup, placement: Placement, split: Boolean,
    player: ScorePlayback, playing: Boolean, touched: () -> Unit, open: () -> Unit,
    marks: (() -> Unit)?, modifier: Modifier = Modifier
) {
    val base = LocalDensity.current
    val scale = placement.scale
    val factor = if (group == ControlGroup.PULSE) scale else scale.coerceAtLeast(1f)
    val small = scale.coerceAtMost(1f)
    val alpha = placement.opacity / 100f
    val density = remember(base, factor, small) {
        Density(base.density * factor, base.fontScale.coerceIn(.95f, 1.1f) * small.coerceAtLeast(.9f))
    }
    Box(modifier.videoArea(group).clip(RoundedCornerShape(18.dp * factor))
        .background(ScoreInk.copy(alpha = .52f + .42f * alpha)), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalDensity provides density) {
            Box(Modifier.fillMaxSize().alpha(.86f + .14f * alpha), contentAlignment = Alignment.Center) {
                when (group) {
                    ControlGroup.PULSE -> RoomPulse(player.room)
                    ControlGroup.MODE -> VideoModeSwitch(player.mode, { touched(); player.changeMode(it) },
                        Modifier.fillMaxWidth().padding(horizontal = 3.dp), darkDeck = true, shortScale = small)
                    ControlGroup.KEYS -> if (player.isGp) TransportKeys(player, playing, touched, split, small)
                    else BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        TransportKeys(player, playing, touched, split = false, iconScale = small,
                            stepWidth = videoKeyWidth(maxWidth.value).dp)
                    }
                    ControlGroup.TIME -> ScoreTime(player, playing)
                    ControlGroup.ACTIONS -> Row(verticalAlignment = Alignment.CenterVertically) {
                        ScoreKey(Key.Marks, enabled = marks != null, iconScale = small) { touched(); marks?.invoke() }
                        ScoreKey(Key.Shrink, action = open, iconScale = small)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomPulse(room: ScoreRoom) {
    val plan = room.plan
    val grid = plan.grid
    val beat by remember(plan, room.clock) {
        derivedStateOf(structuralEqualityPolicy()) { readBeat(plan, room.clock.doubleValue) }
    }
    val color = MaterialTheme.colorScheme.primary
    val accent = if (contrast(color, ScoreInk) >= 4.5f) color else lerp(color, Color.White, .62f)
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp).semantics {
        contentDescription = "房间节拍器 ${beat.tempo} BPM，${beat.caption}"
    }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("房间", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Text("${beat.tempo} BPM", color = Color.White, fontSize = 11.sp)
            Text(beat.caption, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BeatLampRow(beat, room.accent, accent, Color.White, Color.White)
    }
}

/** 灯数和亮度随编排变化，外层高度始终固定。分栏与全屏均使用房间时钟。 */
@Composable
internal fun BeatLampRow(beat: BeatReading, accent: Boolean, light: Color, downbeat: Color, idle: Color) {
    Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        repeat(beat.count.coerceIn(1, 12)) { i ->
            val lit = beat.active == i
            val strong = beat.count > 1 && i == 0 && accent
            val lamp = when {
                lit && strong -> downbeat
                lit -> light
                else -> idle.copy(alpha = if (strong) .42f else .2f)
            }
            Box(Modifier.weight(1f).height(if (lit) 11.dp else 5.dp).background(lamp, CircleShape))
        }
    }
}

@Composable
private fun ScoreTime(player: ScorePlayback, playing: Boolean) {
    val time by remember(player) {
        derivedStateOf {
            val now = player.seek.preview?.toDouble() ?: player.position.doubleValue
            val end = if (player.endUs > 0) fmtTime(player.endUs.toDouble()) else "–:––"
            "${fmtTime(now)} / $end"
        }
    }
    val detail by remember(player, playing) {
        derivedStateOf {
            when {
                player.mode == VideoMode.BEAT -> alignmentLabel(player.diff, player.kind.title)
                player.mode == VideoMode.FREE -> player.scoreInfo?.invoke() ?: "自由播放"
                !playing && (!player.isGp || player.canControl) ->
                    startHint(player.grid, player.seek.preview ?: player.position.doubleValue.toLong(), player.practice)
                else -> player.scoreInfo?.invoke() ?: scoreLabel(player.grid, player.position.doubleValue.toLong())
            }
        }
    }
    val seek = player.canSeek(playing)
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(if (seek) 1.2f else 1f)) {
            Text(time, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            val caption = when {
                seek && !player.independent -> detail
                player.mode == VideoMode.BEAT && !player.following -> player.toggleLabel
                else -> player.scope
            }
            Text(caption, color = Color.White.copy(alpha = .86f), fontSize = 11.sp,
                lineHeight = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (seek) ScoreRail(player, Modifier.weight(1f)) else {
            Text(detail, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, modifier = Modifier.weight(1f), textAlign = TextAlign.End,
                overflow = TextOverflow.Ellipsis)
        }
    }
}

internal fun ScorePlayback.entryLabel(): String? = when {
    isGp -> scoreInfo?.invoke()?.takeIf { it.startsWith("还等") || it.startsWith("休止") || it == "已到谱尾" }
    following -> scoreEntryLabel(trackStartUs, room.display.doubleValue)
    independent -> null
    else -> scoreEntryLabel(trackStartUs, seek.preview?.toDouble() ?: position.doubleValue)
}

@Composable
private fun ScoreStatus(player: ScorePlayback, modifier: Modifier) {
    val entry by remember(player) { derivedStateOf { player.entryLabel() } }
    val retry = player.room.retryAudio
    val status = player.room.status
    if (retry == null && status == null && entry == null) return
    val action = if (retry == null) Modifier else Modifier.clickable(role = Role.Button, onClick = retry)
    val font = with(LocalDensity.current) { (12.dp * fontScale.coerceIn(1f, 1.1f)).toSp() }
    Column(modifier.videoArea(VideoArea.NOTICE).clip(RoundedCornerShape(14.dp)).background(ScoreInk.copy(alpha = .93f)).then(action)
        .padding(horizontal = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        val label = if (retry != null) "本机无声 · 点此重试" else status
        if (label != null) Text(label, fontSize = font, lineHeight = font * 1.4f,
            color = if (retry != null) Color(0xffffd29b) else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        entry?.let { Text(it, fontSize = font, lineHeight = font * 1.4f, color = Color.White, maxLines = 1) }
    }
}

internal fun Modifier.controlBox(box: ControlBox) = this.offset(box.x.dp, box.y.dp).size(box.w.dp, box.h.dp)

@Composable
internal fun ScoreOverlay(
    player: ScorePlayback, playing: Boolean, buttons: Boolean, touched: () -> Unit,
    open: () -> Unit, marks: (() -> Unit)?
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val prefs = SoftwarePrefs.layout(maxWidth >= maxHeight)
        val showTeam = !player.isGp && player.room.host && player.room.team != null
        val reserve = if (showTeam) RoomStripSpace.dp else 0.dp
        val geometry = remember(maxWidth, maxHeight, prefs, reserve, player.isGp) {
            safeControls(maxWidth.value, (maxHeight - reserve).value.coerceAtLeast(1f), prefs, video = !player.isGp)
        }
        if (buttons && showTeam) {
            val strip = geometry.roomStrip()
            Box(Modifier.controlBox(strip.box)) {
                VideoRoomStrip(player.room, strip, touched)
            }
        }
        val visible = remember(buttons, prefs.showPulse, player.standalone) {
            ControlGroup.entries.filterTo(linkedSetOf()) { group ->
                when (group) {
                    ControlGroup.PULSE -> prefs.showPulse && !player.standalone
                    ControlGroup.MODE -> buttons && !player.standalone
                    else -> buttons
                }
            }
        }
        Box(Modifier.fillMaxSize().padding(top = reserve)) {
        if (geometry.valid) {
            for (group in visible) key(group) {
                ScoreGroup(group, geometry.layout[group], geometry.split, player, playing, touched, open, marks,
                    Modifier.controlBox(geometry.boxes.getValue(group)))
            }
            val notice = remember(geometry, visible) { geometry.notice(visible) }
            ScoreStatus(player, if (notice != null) Modifier.controlBox(notice)
                else Modifier.align(Alignment.TopEnd).padding(top = if (ControlGroup.PULSE in visible) 52.dp else 0.dp)
                    .widthIn(max = 230.dp).height(52.dp))
        } else {
            // 极窄分屏保留所有操作，允许滚动，不把按键压在相邻控件之下。
            Column(Modifier.align(Alignment.BottomCenter).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ScoreStatus(player, Modifier.height(52.dp))
                for (group in visible) key(group) {
                    val box = geometry.boxes.getValue(group)
                    Box(Modifier.horizontalScroll(rememberScrollState())) {
                        ScoreGroup(group, Placement(), geometry.split, player, playing, touched, open, marks,
                            Modifier.size(box.w.dp, box.h.dp))
                    }
                }
            }
        }
        }
    }
}
