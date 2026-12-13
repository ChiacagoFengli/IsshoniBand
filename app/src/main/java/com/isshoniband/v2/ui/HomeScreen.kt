package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isshoniband.v2.BuildConfig
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.SessionState

private enum class HomePanel { CREATE, NAME, DEVICE, TEST, SOFTWARE, APPEARANCE, TRIAL }

@Composable
fun HomeScreen(state: SessionState) {
    val context = LocalContext.current.applicationContext
    val prefs = remember { LocalPrefs(context) }
    val store = remember { PresetStore(context) }
    var panel by rememberSaveable { mutableStateOf<HomePanel?>(null) }
    var audioOffset by remember { mutableIntStateOf(prefs.audioOffsetMs) }
    var hapticOffset by remember { mutableIntStateOf(prefs.hapticOffsetMs) }
    var hapticEnabled by remember { mutableStateOf(prefs.hapticEnabled) }
    var hapticStrength by remember { mutableIntStateOf(prefs.hapticStrength) }
    var metroVolume by remember { mutableIntStateOf(prefs.metronomeVolume) }
    val selectedDevice = remember(store, panel) { store.activeDevice() }
    val trackCount = remember { localTracks(context).size }
    val mode by Appearance.mode.collectAsState()
    val palette = LocalPalette.current

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val wide = maxWidth >= 620.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
        val short = maxHeight < 500.dp
        val start: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(if (short) 10.dp else 14.dp)) {
                HomeHeader(state.selfName, onName = { panel = HomePanel.NAME })
                CreateRoomCover(compact = short, onClick = { panel = HomePanel.CREATE })
                JoinRoomButton()
                if (state.error.isNotBlank()) Notice(state.error, error = true)
            }
        }
        val tools: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Panel {
                    SettingRow("本地曲库", Symbol.Library, value = "$trackCount 条分轨", onClick = Session::goLibrary)
                    PanelDivider()
                    SettingRow("预设管理", Symbol.Sliders, onClick = Session::goPresets)
                }
                Panel {
                    SettingRow(
                        "设备设置", Symbol.Headphones,
                        detail = deviceSummary(
                            selectedDevice, audioOffset, hapticOffset, hapticEnabled, hapticStrength, metroVolume
                        ),
                        onClick = { panel = HomePanel.DEVICE }
                    )
                    PanelDivider()
                    SettingRow("延迟测试", Symbol.Pulse, onClick = { panel = HomePanel.TEST })
                    PanelDivider()
                    SettingRow(
                        "软件设置",
                        leading = { ColorSample(palette, Modifier.size(22.dp)) },
                        onClick = { panel = HomePanel.SOFTWARE }
                    )
                }
                Text(
                    "v${BuildConfig.VERSION_NAME}",
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
        ScrollColumn(
            Modifier.widthIn(max = if (wide) 960.dp else 520.dp).fillMaxWidth(),
            Modifier.padding(horizontal = if (maxWidth < 360.dp) 16.dp else 20.dp,
                vertical = if (short) 12.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            if (wide) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Box(Modifier.weight(1f)) { start() }
                    Box(Modifier.weight(1f)) { tools() }
                }
            } else {
                start()
                tools()
            }
        }
    }

    val close = { panel = null }
    when (panel) {
        HomePanel.CREATE -> HomeNameDialog(
            title = "创建排练房", label = "房间名", placeholder = "例如，周五排练",
            initial = "", confirm = "创建", onDismiss = close
        ) { name ->
            close()
            Session.createRoom(name.ifBlank { "排练房" })
        }
        HomePanel.NAME -> HomeNameDialog(
            title = "我的名字", label = "房间里显示的名字", placeholder = "例如，吉他手",
            initial = state.selfName, confirm = "保存", onDismiss = close
        ) { name ->
            Session.setName(name)
            close()
        }
        HomePanel.DEVICE -> DeviceSettingsDialog(
            store = store,
            audioOffset = audioOffset,
            hapticOffset = hapticOffset,
            hapticEnabled = hapticEnabled,
            hapticStrength = hapticStrength,
            metroVolume = metroVolume,
            onAudioOffsetChange = {
                audioOffset = it
                prefs.audioOffsetMs = it
            },
            onHapticOffsetChange = {
                hapticOffset = it
                prefs.hapticOffsetMs = it
            },
            onHapticEnabledChange = {
                hapticEnabled = it
                prefs.hapticEnabled = it
            },
            onHapticStrengthChange = {
                hapticStrength = it
                prefs.hapticStrength = it
            },
            onMetroVolumeChange = {
                metroVolume = it
                prefs.metronomeVolume = it
            },
            onStartLatencyTest = { panel = HomePanel.TEST },
            onDismiss = close
        )
        HomePanel.TEST -> LatencyTestDialog(onDismiss = close)
        HomePanel.SOFTWARE -> SoftwareSettings(mode, { panel = HomePanel.APPEARANCE }, { panel = HomePanel.TRIAL }, close)
        HomePanel.APPEARANCE -> AppearanceSheet(mode, onDismiss = { panel = HomePanel.SOFTWARE })
        HomePanel.TRIAL -> {
            val exit = { panel = HomePanel.SOFTWARE }
            ScoreMenuDemo(exit)
        }
        null -> Unit
    }
}

@Composable
private fun HomeHeader(name: String, onName: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BandMark(Modifier.size(40.dp))
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text("一休尼帮多", style = MaterialTheme.typography.titleLarge)
            Text(
                "IsshoniBand", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium, letterSpacing = 0.3.sp
            )
        }
        val nameHeight = with(LocalDensity.current) { maxOf(38.dp, MaterialTheme.typography.labelMedium.lineHeight.toDp() + 12.dp) }
        Surface(
            onClick = onName, color = colors.surface, shape = CircleShape,
            modifier = Modifier.widthIn(max = 118.dp).semantics { contentDescription = "修改我的名字" }
        ) {
            Row(
                Modifier.height(nameHeight).padding(start = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    name, modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                EndDisc(nameHeight, colors.onSurfaceVariant) {
                    Icon(Icons.Filled.Edit, null, Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun CreateRoomCover(compact: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.primary,
        contentColor = colors.onPrimary,
        modifier = Modifier.fillMaxWidth().colorEdge(colors.primary, MaterialTheme.shapes.extraLarge)
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val discSize = minOf(maxWidth * 0.64f, 276.dp)
            val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
            val visibleDisc = minOf(maxWidth * 0.44f, (maxWidth - 176.dp * scale).coerceAtLeast(0.dp))
            if (visibleDisc >= 56.dp) {
                Box(Modifier.matchParentSize()) {
                    Vinyl(
                        Modifier.align(Alignment.CenterEnd)
                            .offset(x = discSize - visibleDisc, y = 8.dp)
                            .requiredSize(discSize)
                    )
                }
            }
            Column(
                Modifier.fillMaxWidth()
                    .padding(end = if (visibleDisc >= 56.dp) visibleDisc else 0.dp)
                    .padding(start = 20.dp, top = 18.dp, bottom = 18.dp)
            ) {
                Text("创建排练房", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(4.dp))
                Text("我来控制播放和节拍", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(if (compact) 14.dp else 28.dp))
                Box(
                    Modifier.size(40.dp).background(colors.onPrimary, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Add, null, tint = colors.primary, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}

@Composable
private fun JoinRoomButton() {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = Session::goJoin,
        shape = MaterialTheme.shapes.large,
        color = colors.secondary, contentColor = colors.onSecondary,
        modifier = Modifier.fillMaxWidth().colorEdge(colors.secondary, MaterialTheme.shapes.large)
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BandIcon(Symbol.Radio, Modifier.size(28.dp), colors.onSecondary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("加入排练房", style = MaterialTheme.typography.titleMedium)
                Text("查找同一 Wi-Fi 下的房间", style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null)
        }
    }
}

@Composable
private fun HomeNameDialog(
    title: String, label: String, placeholder: String, initial: String,
    confirm: String, onDismiss: () -> Unit, onSubmit: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                colors = fieldColors(),
                value = text, onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(label) }, placeholder = { Text(placeholder) }
            )
        },
        confirmButton = {
            Button(border = buttonEdge(), onClick = { onSubmit(text.trim()) }, enabled = initial.isBlank() || text.isNotBlank()) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(colors = textActionColors(), onClick = onDismiss) { Text("取消") } }
    )
}
