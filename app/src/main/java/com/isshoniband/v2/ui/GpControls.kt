package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.sync.*
import kotlin.math.ceil
import kotlin.math.roundToLong

private val GpDeck = Color(0xff181f2b)

@Composable
internal fun GpControls(r: GpReading, state: SessionState?, plan: RoomPlan) {
    val d = r.doc ?: return
    val canFollow = r.aligned && r.connected
    if (!r.canNavigate) {
        if (!r.full) Text(r.manual + "，仅看谱", style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(12.dp), textAlign = TextAlign.Center)
        return
    }
    val free = r.play.mode == VideoMode.FREE
    if (!free && !canFollow) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (!r.connected) "等待房间重新同步" else if (plan.isPlaying) "待定位 · 暂停后核对首拍"
                else "${d.course.meter}/4 · ${r.gridForScore().tempoLabel} BPM", modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge)
            if (!r.full && !r.restricted) TextButton(onClick = { r.switch(VideoMode.FREE) }) { Text("自由") }
            if (!plan.isPlaying && r.connected) TextButton(onClick = r::alignAt) { Text("乐谱定位") }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().background(GpDeck).padding(horizontal = 4.dp)) {
        val wide = maxWidth >= 605.dp
        val stepWidth = ((maxWidth - 48.dp) / 6).coerceIn(30.dp, 48.dp)
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!r.full) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(max = 840.dp)) {
                if (state != null) VideoModeSwitch(r.play.mode, r::switch,
                    Modifier.width(if (wide) 200.dp else 150.dp), darkDeck = true)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    GpReadout(r, d, state, plan)
                }
                if (wide) GpKeys(r, plan, 44.dp)
            }
            if (!r.full && (free || r.host && state != null && state.roomEndUs > 0L &&
                    !plan.isPlaying && r.play.mode == VideoMode.SYNC)) {
                GpSeek(r, d, plan, state, free)
            }
            if (!wide || r.full) Row(verticalAlignment = Alignment.CenterVertically) {
                if (r.full && wide) Box(Modifier.width(236.dp)) { GpReadout(r, d, state, plan) }
                GpKeys(r, plan, stepWidth)
            }
        }
    }
}

@Composable
private fun GpReadout(r: GpReading, doc: GpDocument, state: SessionState?, plan: RoomPlan) {
    val track = doc.chart.tracks[r.view.track]
    val active = remember(doc.course, track) { doc.course.nextActive(track) }
    val cursor = r.cursor
    val where = doc.course.at(cursor)
    val waiting = r.play.mode == VideoMode.BEAT && !r.play.joined
    val label = when {
        waiting -> if (plan.isPlaying) "点播放进场" else "等待起拍"
        cursor < 0 -> "还等 " + ceil(-cursor).toInt() + " 拍"
        where == null -> "已到谱尾"
        else -> where.label()
    }
    val info = when {
        r.play.mode == VideoMode.FREE -> "自由 · ${r.gridForScore().tempoLabel} BPM"
        r.play.joined -> "拍差 " + (if (r.play.shift > 0) "+" else "") + r.play.shift
        !plan.isPlaying -> (if (r.host && state?.personal == false) "全队 · " else "") +
            startHint(plan.grid, r.previewRoom ?: plan.positionUs, state?.practice)
        plan.isPlaying && r.roomPoint < plan.targetUs && plan.loop == null ->
            "预备 " + ceil((plan.targetUs - r.roomPoint) / plan.grid.beatUs).toInt() + " 拍"
        where != null && active[where.visit] > where.visit ->
            "休止 · 还等 " + ceil(active[where.visit] * doc.course.meter - cursor).toInt() + " 拍"
        where != null && active[where.visit] < 0 -> "本声部后面休止"
        else -> plan.grid.tempoLabel + " BPM"
    }
    Column(Modifier.padding(horizontal = 4.dp, vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(info, color = Color(0xffa5daff), style = MaterialTheme.typography.labelSmall,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun GpSeek(r: GpReading, doc: GpDocument, plan: RoomPlan, room: SessionState?, free: Boolean) {
    val length = if (free) (doc.course.length - .001) else (room?.roomEndUs ?: 0L).toDouble()
    val value = if (free) r.preview ?: r.cursor else r.previewRoom?.toDouble() ?: plan.positionUs.toDouble()
    Slider(modifier = Modifier.widthIn(max = 780.dp).fillMaxWidth().padding(horizontal = 14.dp),
        value = (value / length.coerceAtLeast(1.0)).coerceIn(0.0, 1.0).toFloat(),
        onValueChange = { part ->
            if (free) r.preview = part * length
            else r.previewRoom = room?.practice?.constrain((part * length).roundToLong()) ?: (part * length).roundToLong()
        },
        onValueChangeFinished = {
            if (free) r.preview?.let {
                r.play = r.play.copy(head = it, sinceUs = r.play.sinceUs?.let { Clock.nowUs() })
            } else if (r.host && !r.syncRunning) r.previewRoom?.let { Session.seekTo(it) }
            r.preview = null
            r.previewRoom = null
            r.follow()
        }
    )
}

@Composable
private fun GpKeys(r: GpReading, plan: RoomPlan, width: Dp) {
    val mode = r.play.mode
    val following = mode == VideoMode.BEAT && r.play.joined
    val playing = if (mode == VideoMode.FREE) r.play.sinceUs != null else mode == VideoMode.SYNC && plan.isPlaying
    val grid = r.gridForScore()
    val scope = if (mode == VideoMode.SYNC && !plan.isPlaying && r.host) "房间" else "本机乐谱"
    // Match the video deck. A paused sync transport can only move the host's room timeline.
    val roomMove = mode == VideoMode.SYNC && !plan.isPlaying && r.host && r.connected
    val canStep = if (roomMove) r.state.roomEndUs > 0L else r.canMove
    val move: (BackStep, Boolean) -> Unit = { step, forward ->
        if (roomMove) {
            if (r.plan === plan && !plan.isPlaying && r.connected && r.play.mode == VideoMode.SYNC)
                Session.stepBy(step, forward)?.let(r.notify)
        } else r.move(step, forward)
    }
    val canToggle = when (mode) {
        VideoMode.FREE -> true
        VideoMode.BEAT -> !following && !r.restricted && r.connected && plan.isPlaying
        VideoMode.SYNC -> r.host && r.connected
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        StepGroup(grid, false, move, Color.White, width, canStep, scope = scope)
        if (following || mode == VideoMode.SYNC && !r.host) {
            Text("跟随", modifier = Modifier.width(48.dp), textAlign = TextAlign.Center,
                color = Color.White, style = MaterialTheme.typography.labelMedium)
        } else ScoreKey(if (playing) Key.Pause else Key.Play,
            if (mode == VideoMode.SYNC) "房间" else "本机乐谱", enabled = canToggle, action = r::togglePlay)
        StepGroup(grid, true, move, Color.White, width, canStep, scope = scope)
    }
}
