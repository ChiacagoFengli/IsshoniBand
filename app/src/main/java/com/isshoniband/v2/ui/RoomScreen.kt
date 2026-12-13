package com.isshoniband.v2.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.AlignmentPreset
import com.isshoniband.v2.prefs.DevicePreset
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.Role
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState
import kotlinx.coroutines.delay
import java.util.Locale

internal fun fmtTime(us: Double): String {
    val total = (us / 1_000_000.0).toInt().coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
}

private enum class RoomPanel { LEAVE, SONG, MIX, TRACK, ALIGNMENT }

private val RoomLandscapeSidePadding = 10.dp
internal val RoomLandscapeTopPadding = 8.dp
private val RoomLandscapeBottomPadding = 8.dp
private val RoomSingleColumnWidth = 580.dp

private fun roomUsesSplit(width: Dp, height: Dp, fontScale: Float): Boolean {
    val extraScale = (fontScale - 1f).coerceAtLeast(0f)
    return width >= 440.dp + 110.dp * extraScale && height >= 216.dp + 36.dp * extraScale
}

internal fun roomLandscapeDeckStart(width: Dp, height: Dp, fontScale: Float): Dp {
    val deckWidth = width - RoomLandscapeSidePadding * 2
    val deckHeight = height - RoomLandscapeTopPadding - RoomLandscapeBottomPadding
    return if (roomUsesSplit(deckWidth, deckHeight, fontScale)) {
        RoomLandscapeSidePadding
    } else {
        RoomLandscapeSidePadding + (deckWidth - RoomSingleColumnWidth).coerceAtLeast(0.dp) / 2
    }
}

@Composable
fun RoomScreen(state: SessionState, context: Context) {
    val controller by Session.controller.collectAsState()
    val ctrl = controller ?: return
    val plan by Session.plan.collectAsState()
    val isHost = state.role == Role.HOST
    val store = remember { PresetStore(context) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val transfer = remember(ctrl) { TrackTransfer() }
    var panel by remember(ctrl) { mutableStateOf<RoomPanel?>(null) }
    val close = { panel = null }
    var bookmarkEditor by remember(ctrl) { mutableStateOf<BookmarkDraft?>(null) }

    // 面板关闭时再读一次预设，同样的参数也可能对应不同的名称。
    val selectedAlignment = remember(store, panel) {
        val name = store.selectedAlignment()
        if (name.isBlank()) null else store.alignments().firstOrNull { it.name == name }
    }
    val selectedDevice = remember(store, panel) { store.activeDevice() }

    // 把时钟的读取留在拍点和进度条内部，避免每一帧都重组成员、设置和弹窗。
    val position = remember(ctrl, plan) { mutableDoubleStateOf(ctrl.timelineNowUs()) }
    LaunchedEffect(ctrl, plan) {
        if (plan.isPlaying) {
            while (true) {
                position.doubleValue = ctrl.timelineNowUs()
                delay(33)
            }
        }
    }

    NavigationScaffold(
        title = { RoomTitle(state) },
        onBack = { panel = RoomPanel.LEAVE },
        backLabel = "离开",
        backDescription = if (isHost) "结束排练房" else "离开排练房",
        anchorToRoomDeck = true,
        bottomBar = {
            if (!landscape) {
                Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 4.dp) {
                    Box(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.widthIn(max = 540.dp)) {
                            TransportControls(isHost, plan.isPlaying, compact = false)
                        }
                    }
                }
            }
        }
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize()
                .padding(horizontal = if (landscape) RoomLandscapeSidePadding else 16.dp)
                .padding(
                    top = if (landscape) RoomLandscapeTopPadding else 4.dp,
                    bottom = if (landscape) RoomLandscapeBottomPadding else 0.dp
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            val split = landscape && roomUsesSplit(maxWidth, maxHeight, LocalDensity.current.fontScale)
            val deck: @Composable (Modifier) -> Unit = { modifier ->
                BeatDeck(plan, position, ctrl.accentEnabled, ctrl::toggleAccent, landscape, isHost, modifier)
            }
            val details: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (landscape) RoomTitle(state, Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                    StatusBanner(state, plan.isPlaying)
                    TrackPanel(ctrl, state, plan, position, transfer, onEditMark = { bookmarkEditor = it }) {
                        panel = RoomPanel.TRACK
                    }
                    RoomSettings(
                        ctrl, plan, isHost, selectedAlignment, selectedDevice,
                        onAlignment = { panel = RoomPanel.ALIGNMENT },
                        onSong = { panel = RoomPanel.SONG },
                        onMix = { panel = RoomPanel.MIX }
                    )
                    MembersPanel(state)
                }
            }
            if (split) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    deck(Modifier.weight(1f).fillMaxHeight())
                    Box(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                        details()
                    }
                }
            } else {
                Column(
                    Modifier.widthIn(max = RoomSingleColumnWidth).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    deck(Modifier)
                    details()
                }
            }
        }
    }

    bookmarkEditor?.let { draft ->
        if (isHost && draft.revision == state.bookmarks.revision &&
            state.bookmarks.items.any { it.id == draft.mark.id }
        ) {
            BookmarkEditor(draft) { bookmarkEditor = null }
        }
    }

    when (panel) {
        RoomPanel.LEAVE -> {
            val label = if (isHost) "结束排练房" else "离开排练房"
            AlertDialog(
                onDismissRequest = close,
                title = { Text("$label？") },
                text = if (isHost) ({ Text("所有成员都会断开连接。") }) else null,
                confirmButton = {
                    TextButton(colors = textActionColors(), onClick = Session::leaveRoom) {
                        Text(if (isHost) "结束" else "离开", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(colors = textActionColors(), onClick = close) { Text("取消") } }
            )
        }
        RoomPanel.SONG -> if (isHost) SongSheet(plan, position, state.roomEndUs, state.bookmarks.presetName, store, close)
        RoomPanel.MIX -> MySettingsSheet(ctrl, store, close)
        RoomPanel.ALIGNMENT -> AlignmentSheet(ctrl, store, close)
        RoomPanel.TRACK -> TrackPicker(
            onPick = { file ->
                if (ctrl.loadTrack(file) && isHost) Session.shareTrack(file, file.name)
                close()
            },
            onDismiss = close
        )
        null -> Unit
    }
}

private fun syncLabel(state: SessionState): String = when {
    state.reconnecting -> "重连中"
    !state.connected -> "连接中"
    !state.clockReady -> "对时中…"
    else -> String.format(Locale.US, "已同步 · 往返 %.0f ms", state.rttMs)
}

@Composable
private fun RoomTitle(state: SessionState, modifier: Modifier = Modifier) {
    val host = state.role == Role.HOST
    val status = if (host) "主机" else "成员 · ${syncLabel(state)}"
    val colors = MaterialTheme.colorScheme
    val statusColor = when {
        state.reconnecting || state.error.isNotEmpty() -> colors.error
        state.clockReady -> colors.primary
        else -> colors.secondary
    }
    Column(modifier) {
        Text(
            state.roomName.ifBlank { "排练房" }, style = MaterialTheme.typography.titleMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(statusColor, CircleShape).colorEdge(statusColor, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(
                "${state.members.size} 人 · $status", style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusBanner(state: SessionState, playing: Boolean) {
    val text = when {
        state.error.isNotBlank() -> state.error
        state.role == Role.CLIENT && state.reconnecting -> if (playing) "正在重连，播放继续。" else "正在重连…"
        state.role == Role.CLIENT && state.connected && !state.clockReady -> "正在对时，同步后开始播放。"
        else -> return
    }
    Notice(text, error = state.error.isNotBlank())
}

internal fun RoomController.deviceSummary(preset: DevicePreset?): String =
    deviceSummary(preset, audioOffsetMs, hapticOffsetMs, hapticEnabled, hapticStrength, metroVolume)

@Composable
private fun RoomSettings(
    ctrl: RoomController,
    plan: RoomPlan,
    isHost: Boolean,
    selectedAlignment: AlignmentPreset?,
    selectedDevice: DevicePreset?,
    onAlignment: () -> Unit,
    onSong: () -> Unit,
    onMix: () -> Unit
) {
    val grid = plan.grid
    val song = if (!grid.active) "节拍器已关" else {
        val count = if (grid.countInBars == 0) "无预备拍" else "预备 ${grid.countInBars} 小节"
        String.format(Locale.US, "每小节 %d 拍 · 首拍 %.2f s · %s", grid.beatsPerBar, grid.anchorUs / 1_000_000.0, count)
    }
    fun level(muted: Boolean, volume: Int, gain: Int): String = when {
        muted -> "静音"
        gain > 0 -> "$volume% +$gain dB"
        else -> "$volume%"
    }
    val music = level(ctrl.musicMuted, ctrl.musicVolume, ctrl.musicGainDb)
    val metro = level(ctrl.metroMuted, ctrl.metroVolume, ctrl.metroGainDb)
    val alignment = selectedAlignment?.takeIf { it.trackStartOffsetMs == ctrl.trackOffsetMs }
    val offset = signedMs(ctrl.trackOffsetMs)
    Panel {
        SettingRow(
            "音轨对齐", Symbol.Align,
            detail = if (alignment != null) "$offset · ${alignment.name}" else offset,
            onClick = onAlignment
        )
        PanelDivider()
        SettingRow(
            if (isHost) "歌曲设置" else "歌曲设置 · 跟随主机",
            Symbol.Metronome, detail = song, onClick = if (isHost) onSong else null
        )
        PanelDivider()
        SettingRow(
            "本机设置", Symbol.Headphones,
            detail = "分轨 $music · 节拍器 $metro\n${ctrl.deviceSummary(selectedDevice)}",
            onClick = onMix
        )
    }
}

@Composable
private fun MembersPanel(state: SessionState) {
    val colors = MaterialTheme.colorScheme
    Panel(inset = 16.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BandIcon(Symbol.People, Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("房间成员", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(8.dp))
            SupportingText("${state.members.size} 人")
        }
        if (state.members.isEmpty()) {
            SupportingText(
                if (state.role == Role.HOST) "等待成员加入" else "正在获取成员列表…",
                Modifier.padding(top = 12.dp)
            )
        }
        state.members.forEach { member ->
            val host = member.id == "host"
            val self = member.id == state.selfId
            val avatarColor = if (host) colors.secondaryContainer else colors.primaryContainer
            val label = listOfNotNull(
                if (host) "主机" else null,
                if (self) "我" else null,
                if (!member.ready) "对时中" else null
            ).joinToString(" · ")
            Row(
                Modifier.fillMaxWidth().padding(top = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(34.dp).background(avatarColor, CircleShape).colorEdge(avatarColor, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        member.name.takeIf { it.isNotBlank() }?.let { it.substring(0, it.offsetByCodePoints(0, 1)) }.orEmpty(),
                        style = MaterialTheme.typography.titleSmall, maxLines = 1,
                        color = if (host) colors.onSecondaryContainer else colors.onPrimaryContainer
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            member.name, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (label.isNotBlank()) {
                            Text(
                                label, modifier = Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelSmall,
                                color = if (member.ready) colors.onSurfaceVariant else colors.error
                            )
                        }
                    }
                    Text(
                        member.trackName.ifBlank { "未选分轨" }, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                if (member.endUs > 0) {
                    SupportingText(fmtTime(member.endUs.toDouble()), Modifier.padding(start = 6.dp))
                }
            }
        }
        if (state.role == Role.HOST && state.hostIp.isNotBlank()) {
            val context = LocalContext.current
            val address = "${state.hostIp}:${state.hostPort}"
            SupportingText(
                "房间地址  $address",
                Modifier.clickable(onClickLabel = "复制房间地址") {
                    val copied = runCatching {
                        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                        clipboard.setPrimaryClip(ClipData.newPlainText("房间地址", address))
                    }.isSuccess
                    Toast.makeText(
                        context, if (copied) "已复制到剪贴板" else "复制失败，请重试", Toast.LENGTH_SHORT
                    ).show()
                }.padding(top = 14.dp, bottom = 10.dp)
            )
        }
    }
}

