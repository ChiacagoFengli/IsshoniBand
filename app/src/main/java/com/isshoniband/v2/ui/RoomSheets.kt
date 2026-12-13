package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.audio.Gain
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.RoomBpmRange
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import com.isshoniband.v2.sync.stepTempo
import java.util.Locale

private val BpmSliderRange = RoomBpmRange.first.toFloat()..300f

/** 主机负责房间节拍。文件定位在各自设备上完成。 */
@Composable
internal fun SongSheet(
    plan: RoomPlan,
    selectedSong: String,
    store: PresetStore,
    currentTrack: String,
    onPreview: () -> Unit,
    onReference: () -> Unit,
    onDismiss: () -> Unit
) {
    val grid = plan.grid
    val locked = plan.isPlaying
    SettingsSheet("歌曲设置", onDismiss) {
        if (locked) {
            Notice("暂停后可调整节拍和乐谱定位。")
            Spacer(Modifier.height(12.dp))
        }
        Panel {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SwitchLine("全队节拍器", grid.active, "关闭后，全队的拍声和震动都会停止。", enabled = !locked) {
                    Session.setGrid(grid.copy(active = it))
                }
            }
        }
        SheetColumns(
            first = {
                SectionLabel("速度")
                Panel(inset = 14.dp) {
                    Row(
                        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Text(
                            grid.tempoLabel, style = MaterialTheme.typography.displaySmall,
                            modifier = Modifier.alignByBaseline()
                        )
                        Text(
                            "BPM", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.alignByBaseline()
                        )
                    }
                    Slider(
                        value = grid.effectiveBpm.toFloat().coerceIn(BpmSliderRange),
                        onValueChange = { Session.setGrid(Session.plan.value.grid.withManualTempo(it.toInt())) },
                        valueRange = BpmSliderRange, enabled = !locked, colors = sliderColors(),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "每分钟拍数" }
                    )
                    StepButtons(listOf(10, 1), !locked, "BPM") { delta ->
                        Session.setGrid(Session.plan.value.grid.stepTempo(delta))
                    }
                }
            },
            second = {
                SectionLabel("拍号与预备拍")
                Panel(inset = 14.dp) {
                    Text("每小节 ${grid.beatsPerBar} 拍", style = MaterialTheme.typography.titleSmall)
                    StepButtons(listOf(1), !locked, "拍") { delta ->
                        Session.setGrid(grid.copy(beatsPerBar = grid.beatsPerBar + delta))
                    }
                    Spacer(Modifier.height(8.dp))
                    SupportingText("预备拍", Modifier.padding(bottom = 6.dp))
                    val bars = listOf(0, 1, 2, 4)
                    Choices(
                        labels = bars.map { if (it == 0) "无" else "$it 小节" },
                        selected = bars.indexOf(grid.countInBars), enabled = !locked && grid.active
                    ) { Session.setGrid(grid.copy(countInBars = bars[it])) }
                }
            }
        )
        Spacer(Modifier.height(14.dp))
        Panel(inset = 14.dp) {
            Button(
                border = buttonEdge(),
                onClick = if (currentTrack.isBlank()) onReference else onPreview,
                enabled = !locked, modifier = Modifier.fillMaxWidth()
            ) { Text(if (currentTrack.isBlank()) "选参考音轨识别节拍" else "乐谱定位与节拍识别") }
            if (currentTrack.isNotBlank()) {
                androidx.compose.material3.TextButton(
                    onClick = onReference, enabled = !locked, colors = textActionColors(), modifier = Modifier.fillMaxWidth()
                ) { Text("其他参考音轨") }
            }
            SupportingText(if (currentTrack.isBlank()) "用完整混音或鼓轨确定歌曲速度。" else "参考音轨 · $currentTrack")
        }
        SectionLabel("曲目预设")
        TrackPresetList(store = store, grid = grid, locked = locked, selected = selectedSong)
    }
}

@Composable
private fun TrackPresetList(store: PresetStore, grid: Grid, locked: Boolean, selected: String) {
    var tracks by remember { mutableStateOf(store.tracks()) }
    var save by remember { mutableStateOf(false) }
    if (tracks.isNotEmpty()) {
        Panel {
            tracks.forEachIndexed { index, preset ->
                if (index > 0) PanelDivider(16.dp)
                val next = preset.grid(grid.active).copy(anchorUs = 0L)
                PresetRow(
                    name = preset.name, detail = preset.summary(),
                    selected = selected == preset.name && grid == next, enabled = !locked,
                    onClick = { Session.selectSong(preset.name) },
                    onDelete = {
                        Session.deleteSong(preset.name)
                        tracks = store.tracks()
                    }
                )
            }
        }
        if (locked) SupportingText("暂停后可套用曲目预设。", Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(8.dp))
    }
    FilledTonalButton(border = buttonEdge(secondary = true), onClick = { save = true }, modifier = Modifier.fillMaxWidth()) {
        Text("存为曲目预设")
    }
    if (save) {
        NameDialog(
            title = "保存曲目预设",
            detail = String.format(
                Locale.US, "%s BPM · 每小节 %d 拍 · 预备 %d 小节",
                grid.tempoLabel, grid.beatsPerBar, grid.countInBars
            ),
            placeholder = "歌名",
            onSave = { name ->
                Session.saveSong(name)
                tracks = store.tracks()
                save = false
            },
            onDismiss = { save = false }
        )
    }
}

@Composable
internal fun MySettingsSheet(ctrl: RoomController, store: PresetStore, onDismiss: () -> Unit) {
    var showDevice by remember { mutableStateOf(false) }
    val selectedDevice = remember(store, showDevice) { store.activeDevice() }
    SettingsSheet("本机设置", onDismiss) {
        SupportingText("这里只调自己听到的声音。手机音量键控制总音量。", Modifier.padding(horizontal = 4.dp))
        if (ctrl.hasVideo) {
            SwitchLine("视频静音", ctrl.videoMuted, "关闭后，视频声音跟随下方的分轨音量。", onChange = ctrl::muteVideo)
        }
        SheetColumns(
            first = {
                MixerChannel(
                    "分轨音乐", ctrl.musicMuted, ctrl.musicVolume, ctrl.musicGainDb,
                    ctrl::updateMusicMuted, ctrl::updateMusicVolume, ctrl::updateMusicGain
                )
            },
            second = {
                MixerChannel(
                    "节拍器", ctrl.metroMuted, ctrl.metroVolume, ctrl.metroGainDb,
                    ctrl::updateMetroMuted, ctrl::updateMetroVolume, ctrl::updateMetroGain
                )
            }
        )
        Spacer(Modifier.height(14.dp))
        Panel {
            SettingRow(
                "设备设置", Symbol.Headphones, detail = ctrl.deviceSummary(selectedDevice),
                onClick = { showDevice = true }
            )
        }
        if (ctrl.hapticEnabled && !ctrl.haptics.supportsAccent) {
            SupportingText("这台手机的震动只有一种力度。", Modifier.padding(top = 10.dp))
        }
        SupportingText(
            String.format(
                Locale.US, "音频时间戳%s · 音乐误差 %.1f ms",
                if (ctrl.player.timestampOk) "可用" else "不可用", ctrl.player.lastMusicErrorMs
            ),
            Modifier.padding(start = 4.dp, top = 16.dp)
        )
    }
    if (showDevice) {
        DeviceSettingsDialog(
            store = store,
            audioOffset = ctrl.audioOffsetMs,
            hapticOffset = ctrl.hapticOffsetMs,
            hapticEnabled = ctrl.hapticEnabled,
            hapticStrength = ctrl.hapticStrength,
            metroVolume = ctrl.metroVolume,
            onAudioOffsetChange = ctrl::updateAudioOffset,
            onHapticOffsetChange = ctrl::updateHapticOffset,
            onHapticEnabledChange = ctrl::updateHapticEnabled,
            onHapticStrengthChange = ctrl::updateHapticStrength,
            onMetroVolumeChange = ctrl::updateMetroVolume,
            onDismiss = { showDevice = false }
        )
    }
}

@Composable
private fun MixerChannel(
    title: String, muted: Boolean, volume: Int, gain: Int,
    onMute: (Boolean) -> Unit, onVolume: (Int) -> Unit, onGain: (Int) -> Unit
) {
    Spacer(Modifier.height(14.dp))
    Panel(inset = 14.dp) {
        SwitchLine(title, !muted) { onMute(!it) }
        MiniSlider("音量", volume, enabled = !muted, onValueChange = onVolume)
        SupportingText("增益（dB）", Modifier.padding(bottom = 8.dp))
        val steps = Gain.STEPS_DB
        Choices(
            labels = steps.map { if (it == 0) "原声" else "+$it" },
            selected = steps.indexOf(gain), enabled = !muted
        ) { onGain(steps[it]) }
    }
}
