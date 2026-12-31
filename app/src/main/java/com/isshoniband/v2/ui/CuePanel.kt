package com.isshoniband.v2.ui

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.CueStudio
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.*
import java.util.UUID

@Composable
internal fun CueCaption(ctrl: RoomController, plan: RoomPlan, position: DoubleState,
                        inVideo: Boolean = false, modifier: Modifier = Modifier) {
    if (ctrl.cueLanes.isEmpty()) return
    val local by ctrl.videoPlayback.collectAsState()
    val video = local?.audio
    val strict = ctrl.trackTiming
    val lines = remember(ctrl.cueLanes, plan.grid, video, strict) {
        ctrl.cueLanes.filter { it.enabled }.flatMap { it.cues }.mapNotNull { cue ->
            cue.captionWindow(plan.grid, video, strict)
        }.sortedBy { it.start }
    }
    if (lines.isEmpty()) return
    val gate = remember(ctrl, ctrl.cueSong, lines) { CueGate() }
    var caption by remember { mutableStateOf("") }
    LaunchedEffect(plan, video, strict, lines, position) {
        caption = ""
        if (!video.cuePlaying(plan)) return@LaunchedEffect
        val free = video != null && video.timing == null
        val active = if (free) video!!.plan else plan
        while (isActive) {
            val host = if (free) Clock.nowUs().toDouble() else Session.hostNowUs().toDouble()
            val turn = active.turnAt(host)
            val t = active.timelineAtHostUs(host)
            val now = video.cueUs(t, strict)
            val entry = gate.at(active, turn, video, strict, now, now)
            caption = lines.asSequence().takeWhile { it.start <= now }.filter { it.visible(entry, now) }
                .map { it.text }.distinct().take(3).joinToString("  ·  ")
            delay(33)
        }
    }
    if (caption.isEmpty()) return
    val body = @Composable {
        Surface(Modifier.widthIn(max = 460.dp).videoArea(VideoArea.CAPTION), shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = .88f)) {
            Text(caption, Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.inverseOnSurface, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    if (inVideo) Box(modifier, contentAlignment = Alignment.TopCenter) { body() }
    else Popup(alignment = Alignment.TopCenter) {
        Box(Modifier.statusBarsPadding().padding(top = 8.dp)) { body() }
    }
}

@Composable
internal fun StudioTracks(studio: CueStudio, state: SessionState, playing: Boolean, close: () -> Unit) {
    val ctrl = studio.ctrl
    val ctx = LocalContext.current
    val host = state.role == Role.HOST
    val lanes = ctrl.cueLanes
    val grid = studio.grid
    val editable = !ctrl.loading && studio.available
    val canSwitch = editable && !playing && studio.edit?.dirty != true
    var selected by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf<CueLane?>(null) }
    var media by remember(selected) { mutableStateOf(false) }
    val lane = lanes.find { it.id == selected }
    fun change(next: List<CueLane>): Boolean {
        val saved = studio.compatible() && Session.setLanes(next)
        if (!saved) Toast.makeText(ctx, "未保存，请检查提示数量、名称和语音容量", Toast.LENGTH_LONG).show()
        return saved
    }
    fun update(next: CueLane) = change(lanes.map { if (it.id == next.id) next else it })
    // 每一层都用新弹层。返回时不会留下已经滑到屏幕外的遮罩。
    key(selected) {
        SettingsSheet(lane?.name ?: "管理音轨标签", {
            if (lane != null) selected = "" else close()
        }, closeLabel = if (lane == null) "完成" else "返回") {
            if (lane == null) {
                SectionLabel("新标签保存到")
                ActionPill(onClick = { studio.destination = null; close() }, enabled = studio.edit == null) {
                    Text((if (studio.destination == null) "✓ " else "") + "当前分轨")
                }
                if (studio.edit != null) SupportingText("结束当前编辑后可切换保存位置")
                if (!host) {
                    SectionLabel("主机编排仅本次使用")
                    ActionPill(enabled = canSwitch, onClick = {
                        val title = Session.copyRoomArrangement()
                        if (title.isNotEmpty()) Toast.makeText(ctx,"已另存为 " + title, Toast.LENGTH_SHORT).show()
                    }) { Text("另存主机编排到本机") }
                    val presets = remember(ctrl.cueSong, state.exchangeStatus) {
                        PresetStore(ctx).librarySnapshot().tracks.filter { it.lanes.isNotEmpty() }
                    }
                    if (presets.isNotEmpty()) {
                        SupportingText("使用本地曲目的提示，不修改房间编排")
                        (listOf("") + presets.map { it.name }).forEach { name ->
                            ActionPill(enabled = canSwitch, onClick = { ctrl.cueSong = name; Session.refreshLanes(); close() }) {
                                Text((if (ctrl.cueSong == name) "✓ " else "") + name.ifBlank { "独立分轨" })
                            }
                        }
                    }
                }
                if (lanes.isNotEmpty()) SectionLabel("个人提示 · 可多选")
                lanes.forEach { l ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(l.enabled, { update(l.copy(enabled = it)) })
                        Column(Modifier.weight(1f).clickable { selected = l.id }.padding(8.dp)) {
                            Text((if (studio.destination == l.id) "✓ " else "") + l.name + "  ›")
                            SupportingText(l.media.ifEmpty { "空轨" } + " · " + l.cues.size + " 条提示")
                            val bad = l.cues.count { it.time(grid) == null }
                            if (bad > 0) Text("已跳过 " + bad + " 条无效提示", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                ActionPill(onClick = {
                    val fresh = CueLane(UUID.randomUUID().toString(), "提示轨 " + (lanes.size + 1))
                    if (change(lanes + fresh)) { selected = fresh.id; if (studio.edit == null) studio.destination = fresh.id }
                }) { Text("新建空轨用于提示") }
            } else {
                var title by remember(lane.id) { mutableStateOf(lane.name) }
                OutlinedTextField(title, { title = it.take(100) }, singleLine = true,
                    label = { Text("提示轨名称") }, trailingIcon = {
                        if (title.isNotBlank() && title != lane.name) ActionPill(onClick = {
                            update(lane.copy(name = title.trim()))
                        }) { Text("改名") }
                    })
                SupportingText(lane.media.ifBlank { "空轨 · 仅本机播放" })
                ActionPill(enabled = editable, onClick = { media = !media }) {
                    Text(if (media) "收起" else if (lane.media.isBlank()) "关联媒体" else "更换或移除媒体")
                }
                if (media) {
                    SupportingText("提示跟随本机视频，未选视频时跟随房间。")
                    val files = remember { localTracks(ctx) }
                    files.forEach { file ->
                        ActionPill(enabled = editable, onClick = { update(lane.copy(media = file.name)); media = false }) { Text(file.name) }
                    }
                    if (lane.media.isNotEmpty()) ActionPill(enabled = editable, onClick = {
                        update(lane.copy(media = "")); media = false
                    }, danger = true) { Text("移除媒体，保留提示") }
                }
                ActionPill(enabled = studio.edit == null, onClick = { studio.destination = lane.id; close() }) {
                    Text("用于新标签")
                }
                ActionPill(enabled = studio.edit?.original?.lane?.id != lane.id && studio.edit?.destination != lane.id,
                    onClick = { remove = lane }, danger = true) { Text("删除提示轨") }
            }
        }
    }
    remove?.let { old ->
        ConfirmDeletion("提示轨", old.name, onDismiss = { remove = null }) {
            if (change(lanes - old)) {
                if (studio.destination == old.id) studio.destination = null
                selected = ""
            }
            remove = null
        }
    }
}
