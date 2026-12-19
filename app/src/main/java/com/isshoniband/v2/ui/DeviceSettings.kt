package com.isshoniband.v2.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.prefs.DevicePreset
import com.isshoniband.v2.prefs.PresetStore

/** 首页和房间即时生效。预设编辑页传入草稿，只在保存时提交。 */
@Composable
internal fun DeviceControls(
    device: DevicePreset,
    onStartLatencyTest: (() -> Unit)? = null,
    onChange: (DevicePreset) -> Unit
) {
    var showInfo by remember { mutableStateOf(false) }
    SheetColumns(
        first = {
            Panel(inset = 14.dp) {
                OffsetStepper(
                    label = "延迟补偿", value = device.audioOffsetMs, signed = false,
                    onValueChange = { onChange(device.copy(audioOffsetMs = it)) },
                    onInfo = { showInfo = true }, max = 2500, bigStep = 100
                )
                if (onStartLatencyTest != null) {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(elevation = null, border = buttonEdge(secondary = true), onClick = onStartLatencyTest, modifier = Modifier.fillMaxWidth()) {
                        Text("延迟校准")
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        },
        second = {
            Panel(inset = 14.dp) {
                OffsetStepper(
                    label = "震动补偿", value = device.hapticOffsetMs,
                    hint = "震动晚了就减，早了就加。",
                    onValueChange = { onChange(device.copy(hapticOffsetMs = it)) },
                    min = -300, max = 300, bigStep = 50
                )
            }
        }
    )
    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            title = { Text("延迟补偿") },
            text = {
                SupportingText(
                    "系统已经补偿了一部分延迟。如果耳机里的拍声还是比大家慢，就把数值调大。换耳机后可以重新测。"
                )
            },
            confirmButton = { TextButton(colors = textActionColors(), onClick = { showInfo = false }) { Text("知道了") } }
        )
    }
}

@Composable
internal fun DeviceSettingsDialog(
    store: PresetStore,
    audioOffset: Int,
    hapticOffset: Int,
    onAudioOffsetChange: (Int) -> Unit,
    onHapticOffsetChange: (Int) -> Unit,
    onStartLatencyTest: (() -> Unit)? = null,
    onManagePresets: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var devices by remember { mutableStateOf(store.devices()) }
    var selected by remember { mutableStateOf(store.selectedDevice()) }
    var save by remember { mutableStateOf(false) }
    val current = DevicePreset(selected, audioOffset, hapticOffset)
    fun applyDevice(next: DevicePreset) {
        if (next.audioOffsetMs != audioOffset) onAudioOffsetChange(next.audioOffsetMs)
        if (next.hapticOffsetMs != hapticOffset) onHapticOffsetChange(next.hapticOffsetMs)
    }

    SettingsSheet(if (onManagePresets == null) "延迟补偿" else "耳机与延迟", onDismiss) {
        DeviceControls(current, onStartLatencyTest, ::applyDevice)
        if (onManagePresets != null) {
            SettingRow("设备预设", Symbol.Sliders, value = "管理", onClick = onManagePresets)
        } else SectionLabel("设备预设")
        if (devices.isNotEmpty()) {
            Panel {
                devices.forEachIndexed { index, device ->
                    if (index > 0) PanelDivider(16.dp)
                    PresetRow(
                        name = device.name, detail = device.summary(), selected = device == current,
                        onClick = {
                            applyDevice(device)
                            store.selectDevice(device.name)
                            selected = device.name
                        },
                        onDelete = {
                            store.deleteDevice(device.name)
                            devices = store.devices()
                            selected = store.selectedDevice()
                        }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        FilledTonalButton(elevation = null, border = buttonEdge(secondary = true), onClick = { save = true }, modifier = Modifier.fillMaxWidth()) {
            Text("存为设备预设")
        }
    }
    if (save) {
        SaveDevicePresetDialog(
            devices = devices,
            onSave = { name ->
                store.saveDevice(current.copy(name = name))
                devices = store.devices()
                selected = name
                save = false
            },
            onDismiss = { save = false }
        )
    }
}

@Composable
internal fun SaveDevicePresetDialog(
    devices: List<DevicePreset>, onSave: (String) -> Unit, onDismiss: () -> Unit
) {
    var newName by remember { mutableStateOf("") }
    var overwrite by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保存设备预设") },
        text = {
            ScrollColumn(background = MaterialTheme.colorScheme.surface) {
                OutlinedTextField(
                    colors = fieldColors(),
                    value = newName, onValueChange = { newName = it },
                    label = { Text("预设名") }, placeholder = { Text("例如，有线耳机") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                if (devices.isNotEmpty()) {
                    SectionLabel("更新已有预设")
                    devices.forEach { device ->
                        Row(
                            Modifier.fillMaxWidth().clickable { overwrite = device.name }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(device.name, modifier = Modifier.weight(1f))
                            Text("覆盖", color = MaterialTheme.colorScheme.run { legible(primary) })
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                elevation = null, border = buttonEdge(),
                onClick = {
                    val name = newName.trim()
                    if (devices.any { it.name == name }) overwrite = name else onSave(name)
                },
                enabled = newName.isNotBlank()
            ) { Text("保存") }
        },
        dismissButton = { TextButton(colors = textActionColors(), onClick = onDismiss) { Text("取消") } }
    )
    overwrite?.let { name ->
        AlertDialog(
            onDismissRequest = { overwrite = null },
            title = { Text("覆盖设备预设？") },
            text = { Text("用当前设置替换「$name」里的参数。") },
            confirmButton = { TextButton(colors = textActionColors(), onClick = { onSave(name) }) { Text("覆盖") } },
            dismissButton = { TextButton(colors = textActionColors(), onClick = { overwrite = null }) { Text("取消") } }
        )
    }
}

internal fun PresetStore.activeDevice(): DevicePreset? {
    val name = selectedDevice()
    return if (name.isBlank()) null else devices().firstOrNull { it.name == name }
}

internal fun deviceSummary(preset: DevicePreset?, audioOffset: Int, hapticOffset: Int): String {
    if (preset != null && preset.audioOffsetMs == audioOffset && preset.hapticOffsetMs == hapticOffset) {
        return "${preset.name} · $audioOffset ms"
    }
    return "耳机 $audioOffset ms · 震动 ${signedMs(hapticOffset)}"
}
