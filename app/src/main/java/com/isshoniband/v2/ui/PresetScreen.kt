package com.isshoniband.v2.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.DevicePreset
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.prefs.TrackPreset
import com.isshoniband.v2.sync.Session
import java.util.Locale

internal fun TrackPreset.summary() = String.format(
    Locale.US, "%d BPM · 每小节 %d 拍 · 首拍 %.2f s · 预备 %d 小节",
    bpm, beatsPerBar, anchorUs / 1_000_000.0, countInBars
) + if (bookmarks.isEmpty()) "" else " · ${bookmarks.size} 个书签"

internal fun DevicePreset.summary(): String {
    val vibration = if (hapticEnabled) "$hapticStrength%（${signedMs(hapticOffsetMs)}）" else "关"
    return "延迟 $audioOffsetMs ms · 震动 $vibration · 节拍器 $metronomeVolume%"
}

@Composable
fun PresetScreen(context: Context) {
    val store = remember { PresetStore(context) }
    var tracks by remember { mutableStateOf(store.tracks()) }
    var alignments by remember { mutableStateOf(store.alignments()) }
    var devices by remember { mutableStateOf(store.devices()) }
    var editing by remember { mutableStateOf<DevicePreset?>(null) }
    var tab by remember { mutableIntStateOf(0) }

    NavigationScaffold(title = { Text("预设管理") }, onBack = Session::goHome) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 720.dp).fillMaxSize().padding(horizontal = 16.dp).padding(top = 6.dp)
            ) {
                Box(Modifier.fillMaxWidth().besideNavigationCapsule()) {
                    Choices(listOf("曲目", "音轨对齐", "设备"), tab) { tab = it }
                }
                val empty = when (tab) {
                    0 -> tracks.isEmpty()
                    1 -> alignments.isEmpty()
                    else -> devices.isEmpty()
                }
                val hint = when (tab) {
                    0 -> "主机在「歌曲设置」里保存和套用速度、拍号、首拍位置和预备拍。"
                    1 -> "在排练房的「音轨对齐」里保存。进晚了按 ＋，进早了按 −。"
                    else -> "在「设备设置」里保存和切换耳机的延迟、震动和节拍器音量。"
                }
                androidx.compose.runtime.key(tab) {
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(top = 18.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        if (empty) {
                            EmptyState(
                                symbol = listOf(Symbol.Metronome, Symbol.Align, Symbol.Headphones)[tab],
                                title = listOf("还没有曲目预设", "还没有对齐预设", "还没有设备预设")[tab],
                                detail = hint
                            )
                        } else {
                            SupportingText(hint, Modifier.padding(horizontal = 4.dp))
                            Panel {
                                when (tab) {
                                    0 -> tracks.forEachIndexed { index, preset ->
                                        if (index > 0) PanelDivider(16.dp)
                                        PresetRow(
                                            name = preset.name, detail = preset.summary(),
                                            selected = preset.name == store.selectedTrack(),
                                            onDelete = {
                                                store.deleteTrack(preset.name)
                                                tracks = store.tracks()
                                            }
                                        )
                                    }
                                    1 -> alignments.forEachIndexed { index, preset ->
                                        if (index > 0) PanelDivider(16.dp)
                                        PresetRow(
                                            name = preset.name, detail = signedMs(preset.trackStartOffsetMs),
                                            selected = preset.name == store.selectedAlignment(),
                                            onDelete = {
                                                store.deleteAlignment(preset.name)
                                                alignments = store.alignments()
                                            }
                                        )
                                    }
                                    else -> devices.forEachIndexed { index, preset ->
                                        if (index > 0) PanelDivider(16.dp)
                                        PresetRow(
                                            name = preset.name, detail = preset.summary(),
                                            selected = preset.name == store.selectedDevice(),
                                            edit = true, onClick = { editing = preset },
                                            onDelete = {
                                                store.deleteDevice(preset.name)
                                                devices = store.devices()
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editing?.let { original ->
        var draft by remember(original) { mutableStateOf(original) }
        val name = draft.name.trim()
        val conflict = name != original.name && devices.any { it.name == name }
        SettingsSheet(
            title = "修改设备预设",
            onDismiss = { editing = null },
            canSave = name.isNotEmpty() && !conflict,
            onSave = {
                store.saveDevice(draft.copy(name = name))
                if (name != original.name) store.deleteDevice(original.name)
                devices = store.devices()
                editing = null
            }
        ) {
            OutlinedTextField(
                colors = fieldColors(),
                value = draft.name, onValueChange = { draft = draft.copy(name = it) },
                label = { Text("预设名") }, singleLine = true, isError = conflict,
                modifier = Modifier.fillMaxWidth()
            )
            if (conflict) {
                Text("这个名字已被使用。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(16.dp))
            DeviceControls(draft) { draft = it }
        }
    }
}

@Composable
internal fun PresetRow(
    name: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean = true,
    edit: Boolean = false,
    onClick: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null
) {
    var confirm by remember(name) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val click = if (onClick == null) Modifier else Modifier.clickable(
        enabled = enabled, onClickLabel = if (edit) "编辑预设" else "套用预设",
        role = Role.Button, onClick = onClick
    )
    Row(
        Modifier.fillMaxWidth().background(if (selected) colors.surfaceVariant else colors.surface),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).then(click).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics { if (selected) stateDescription = "已选中" },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall,
                    color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                SupportingText(detail)
            }
            if (selected || edit) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    if (edit) Icons.Filled.Edit else Icons.Filled.Check,
                    contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.legible(colors.primary, if (selected) colors.surfaceVariant else colors.surface)
                )
            }
        }
        if (onDelete != null) {
            IconButton(onClick = { confirm = true }) {
                Icon(Icons.Outlined.Delete, "删除预设 $name", Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            }
        }
    }
    if (confirm && onDelete != null) {
        ConfirmDeletion("预设", name, onDismiss = { confirm = false }) {
            confirm = false
            onDelete()
        }
    }
}
