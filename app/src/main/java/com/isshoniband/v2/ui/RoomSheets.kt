package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.audio.Gain
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.rehearsal.RoomController
import com.isshoniband.v2.prefs.DevicePreset
import com.isshoniband.v2.sync.CountInBeatRange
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
    currentTrack: String,
    personal: Boolean,
    onPreview: () -> Unit,
    onReference: () -> Unit,
    onDismiss: () -> Unit,
    tempoOnly: Boolean = false
) {
    val grid = plan.grid
    val locked = plan.isPlaying
    SettingsSheet(if (tempoOnly) "节拍器编排" else "编排", onDismiss) {
        if (locked) {
            Notice("暂停后可调整节拍和乐谱定位。")
            Spacer(Modifier.height(12.dp))
        }
        if (!personal) Panel {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                SectionLabel("全队节拍器")
                Choices(listOf("各自选择", "仅限预备拍", "全部关闭"),
                    if (!grid.active) 2 else if (grid.countOnly) 1 else 0, !locked) {
                    Session.setGrid(grid.copy(active = it != 2, countOnly = it == 1))
                }
                if (!grid.active || grid.countOnly) SupportingText(
                    when {
                        !grid.active -> "拍声和震动已关，音视频仍按预备时长起播。"
                        grid.totalCountInBeats == 0 -> "未设预备拍，不会听到拍声。"
                        else -> "进入正式段后，拍声和震动停止。"
                    }, Modifier.padding(vertical = 8.dp)
                )
            }
        }
        SheetColumns(
            first = {
                SectionLabel("速度")
                Panel(inset = 14.dp) {
                    TempoInput(grid, !locked, Modifier.fillMaxWidth(), large = true) {
                        Session.setGrid(Session.plan.value.grid.withManualTempo(it))
                    }
                    Slider(
                        value = grid.effectiveBpm.toFloat().coerceIn(BpmSliderRange),
                        onValueChange = { Session.setGrid(Session.plan.value.grid.withManualTempo(it.toInt())) },
                        valueRange = BpmSliderRange, enabled = !locked, colors = sliderColors(),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "每分钟拍数" }
                    )
                    Row(Modifier.fillMaxWidth()) {
                        for (step in listOf(-10, -1, 1, 10)) {
                            TempoStep(step, grid, Modifier.weight(1f), enabled = !locked, filled = true) {
                                Session.setGrid(Session.plan.value.grid.stepTempo(it))
                            }
                        }
                    }
                }
            },
            second = {
                SectionLabel("每小节拍数与预备拍")
                Panel(inset = 14.dp) {
                    BeatsPerBarPicker(grid, !locked) { count ->
                        Session.setGrid(Session.plan.value.grid.withBeats(count))
                    }
                    Spacer(Modifier.height(8.dp))
                    val beats = grid.totalCountInBeats
                    SupportingText("预备拍 · 共 $beats 拍",
                        Modifier.padding(bottom = 6.dp))
                    val bars = listOf(0, 1, 2, 4)
                    Choices(
                        labels = bars.map { if (it == 0) "无" else if (grid.singleBeat) "$it 拍" else "$it 小节" },
                        selected = bars.indexOfFirst { it * grid.beatsPerBar == beats }, enabled = !locked
                    ) { Session.setGrid(Session.plan.value.grid.copy(countInBars = bars[it], countInBeats = null)) }
                    Row(Modifier.fillMaxWidth()) {
                        for (step in listOf(-1, 1)) {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    val current = Session.plan.value.grid
                                    Session.setGrid(current.withCountInBeats(current.totalCountInBeats + step))
                                },
                                enabled = !locked && (beats + step) in CountInBeatRange,
                                colors = textActionColors(), modifier = Modifier.weight(1f)
                            ) { Text(if (step < 0) "−1 拍" else "+1 拍") }
                        }
                    }
                }
            }
        )
        Spacer(Modifier.height(14.dp))
        if (!tempoOnly) Panel(inset = 14.dp) {
            Button(
                elevation = null, border = buttonEdge(),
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
        if (selectedSong.isNotBlank()) SupportingText("已自动保存到《$selectedSong》", Modifier.padding(top = 12.dp))
    }
}

@Composable
internal fun TrackSoundSwitch(ctrl: RoomController) {
    val colors = MaterialTheme.colorScheme
    MaterialTheme(colorScheme = colors.copy(primary = colors.secondary, onPrimary = colors.onSecondary)) {
        SwitchLine(if (ctrl.hasVideo) "视频声音" else "分轨音乐", !ctrl.trackMuted) {
            ctrl.setTrackMuted(!it)
        }
    }
}

@Composable
internal fun AccentSwitch(ctrl: RoomController) {
    SwitchLine("首拍重音", ctrl.accentEnabled) { if (it != ctrl.accentEnabled) ctrl.toggleAccent() }
}

internal fun clickSummary(grid: com.isshoniband.v2.sync.Grid, muted: Boolean, countOnly: Boolean, volume: Int) = when {
    !grid.active -> "全队节拍器已关"
    muted -> "本机节拍声已关"
    volume == 0 -> "节拍音量为零"
    (grid.countOnly || countOnly) && grid.totalCountInBeats == 0 -> "未设预备拍，本曲无拍声"
    grid.countOnly || countOnly -> "节拍声仅在预备拍响起"
    else -> "节拍声全程播放"
}

@Composable
internal fun RoomSoundControls(
    ctrl: RoomController,
    plan: RoomPlan,
    selectedDevice: DevicePreset?,
    onMix: () -> Unit,
    onDevice: () -> Unit,
    showAccent: Boolean
) {
    val grid = plan.grid
    Panel {
        Column(Modifier.padding(15.dp)) {
            Text("本机节拍声", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(10.dp))
            Choices(
                listOf("全程播放", "仅预备拍", "关闭"),
                if (ctrl.metroMuted) 2 else if (ctrl.countOnly) 1 else 0,
                onSelect = ctrl::setClickPreference
            )
            val hint = when {
                !ctrl.personal && !grid.active -> "编排已关拍声，本机偏好保留。"
                !ctrl.metroMuted && (grid.countOnly || ctrl.countOnly) && grid.totalCountInBeats == 0 -> "当前曲目未设预备拍，不会响起节拍声。"
                !ctrl.personal && grid.countOnly && !ctrl.metroMuted -> "编排仅开启了预备拍。"
                !ctrl.metroMuted && ctrl.metroVolume == 0 -> "节拍音量为零，可在下方调整。"
                else -> ""
            }
            if (hint.isNotEmpty()) SupportingText(hint, Modifier.padding(top = 6.dp))
            if (showAccent && !grid.singleBeat) AccentSwitch(ctrl)
        }
        PanelDivider(16.dp)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 310.dp * LocalDensity.current.fontScale
            val track = if (ctrl.hasVideo) "视频" else "分轨"
            val levels = "$track ${ctrl.musicVolume}% · 节拍 ${ctrl.metroVolume}%"
            SettingRow(
                "音量与震动", detail = if (compact) levels else "",
                value = if (compact) "" else levels, onClick = onMix
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Panel {
        val summary = deviceSummary(selectedDevice, ctrl.audioOffsetMs, ctrl.hapticOffsetMs)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 330.dp * LocalDensity.current.fontScale || summary.length > 16
            SettingRow(
                "延迟补偿", Symbol.Headphones, detail = if (compact) summary else "",
                value = if (compact) "" else summary, onClick = onDevice
            )
        }
    }
}

@Composable
internal fun RoomDeviceSheet(ctrl: RoomController, store: PresetStore, onDismiss: () -> Unit) {
    DeviceSettingsDialog(
        store = store,
        audioOffset = ctrl.audioOffsetMs,
        hapticOffset = ctrl.hapticOffsetMs,
        onAudioOffsetChange = ctrl::updateAudioOffset,
        onHapticOffsetChange = ctrl::updateHapticOffset,
        onDismiss = onDismiss
    )
}

@Composable
internal fun MySettingsSheet(ctrl: RoomController, onDismiss: () -> Unit) {
    SettingsSheet("音量与震动", onDismiss) {
        SupportingText("只影响本机，手机音量键控制总音量。", Modifier.padding(horizontal = 4.dp))
        SheetColumns(
            first = {
                MixerChannel(
                    if (ctrl.hasVideo) "视频声音" else "分轨音乐", ctrl.musicVolume, ctrl.musicGainDb,
                    ctrl::updateMusicVolume, ctrl::updateMusicGain
                )
            },
            second = {
                MixerChannel(
                    "节拍器", ctrl.metroVolume, ctrl.metroGainDb,
                    ctrl::updateMetroVolume, ctrl::updateMetroGain
                )
            }
        )
        Spacer(Modifier.height(14.dp))
        Panel(inset = 14.dp) {
            SwitchLine("节拍震动", ctrl.hapticEnabled, onChange = ctrl::updateHapticEnabled)
            if (ctrl.hapticEnabled) {
                MiniSlider("震动力度", ctrl.hapticStrength, onValueChange = ctrl::updateHapticStrength)
                if (!ctrl.haptics.supportsAccent) {
                    SupportingText("这台手机的震动只有一种力度。")
                }
            }
        }
        SupportingText(
            String.format(
                Locale.US, "音频时间戳%s · 音乐误差 %.1f ms",
                if (ctrl.player.timestampOk) "可用" else "不可用", ctrl.player.lastMusicErrorMs
            ),
            Modifier.padding(start = 4.dp, top = 16.dp)
        )
    }
}

@Composable
private fun MixerChannel(
    title: String, volume: Int, gain: Int, onVolume: (Int) -> Unit, onGain: (Int) -> Unit
) {
    Spacer(Modifier.height(14.dp))
    Panel(inset = 14.dp) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        MiniSlider("音量", volume, onValueChange = onVolume)
        SupportingText("增益（dB）", Modifier.padding(bottom = 8.dp))
        val steps = Gain.STEPS_DB
        Choices(
            labels = steps.map { if (it == 0) "原声" else "+$it" },
            selected = steps.indexOf(gain)
        ) { onGain(steps[it]) }
    }
}
