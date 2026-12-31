package com.isshoniband.v2.ui
import com.isshoniband.v2.sync.arrangementLabel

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
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.prefs.TrackPreset
import java.util.Locale

internal fun TrackPreset.summary() = grid().let { "${it.arrangementLabel} · ${it.countInLabel}" } +
    if (bookmarks.isEmpty()) "" else " · ${bookmarks.size} 个书签"

internal fun DevicePreset.summary() = "延迟 $audioOffsetMs ms · 震动补偿 ${signedMs(hapticOffsetMs)}"

@Composable
fun PresetScreen(context: Context, onBack: () -> Unit) {
    val store = remember { PresetStore(context) }
    val prefs = remember { LocalPrefs(context) }
    var alignments by remember { mutableStateOf(store.alignments()) }
    var devices by remember { mutableStateOf(store.devices()) }
    var editing by remember { mutableStateOf<DevicePreset?>(null) }
    var tab by remember { mutableIntStateOf(2) }

    SheetFrame("设备预设", onBack, closeLabel = "返回") {
        Column(Modifier.fillMaxSize().padding(top = 6.dp)) {
            Box(Modifier.fillMaxWidth()) {
                if (alignments.isNotEmpty() || tab == 1)
                    Choices(listOf("设备", "旧版偏移"), if (tab == 2) 0 else 1) { tab = if (it == 0) 2 else 1 }
            }
            val empty = when (tab) {
                1 -> alignments.isEmpty()
                else -> devices.isEmpty()
            }
            val hint = when (tab) {
                1 -> "旧预设未记录对应文件，仅供查阅。请在「乐谱定位」里选好对应的拍点。"
                else -> "在「耳机与延迟」里保存和切换耳机延迟与震动补偿。"
            }
            androidx.compose.runtime.key(tab) {
                ScrollColumn(
                    Modifier.weight(1f).fillMaxWidth(), Modifier.padding(top = 18.dp, bottom = 24.dp), outer = ScrollGutter,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (empty) {
                        EmptyState(
                            symbol = listOf(Symbol.Metronome, Symbol.Align, Symbol.Headphones)[tab],
                            title = listOf("还没有曲目预设", "没有旧版偏移", "还没有设备预设")[tab],
                            detail = hint
                        )
                    } else {
                        SupportingText(hint, Modifier.padding(horizontal = 4.dp))
                        Panel {
                            when (tab) {
                                1 -> alignments.forEachIndexed { index, preset ->
                                    if (index > 0) PanelDivider(16.dp)
                                    PresetRow(
                                        name = preset.name, detail = signedMs(preset.trackStartOffsetMs),
                                        selected = false,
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
                                        selected = preset.name == store.selectedDevice() &&
                                            preset.audioOffsetMs == prefs.audioOffsetMs &&
                                            preset.hapticOffsetMs == prefs.hapticOffsetMs,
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

    androidx.compose.runtime.CompositionLocalProvider(LocalHomeSide provides null) {
    editing?.let { original ->
        var draft by remember(original) { mutableStateOf(original) }
        val name = draft.name.trim()
        val conflict = name != original.name && devices.any { it.name == name }
        SettingsSheet(
            title = "修改设备预设",
            onDismiss = { editing = null },
            canSave = name.isNotEmpty() && !conflict,
            onSave = {
                store.editDevice(original, draft.copy(name = name), prefs)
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
