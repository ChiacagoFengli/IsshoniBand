package com.isshoniband.v2.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

internal object SoftwarePrefs {
    private lateinit var prefs: SharedPreferences
    var screenMode by mutableStateOf(ScreenMode.FOREGROUND)
        private set
    var askAfterImport by mutableStateOf(true)
        private set
    var gestures by mutableStateOf(emptySet<ScoreGesture>())
        private set

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("software", Context.MODE_PRIVATE)
        screenMode = ScreenMode.entries.getOrNull(prefs.getInt("screenMode", 0)) ?: ScreenMode.FOREGROUND
        askAfterImport = prefs.getBoolean("askAfterImport", true)
        val names = prefs.getStringSet("gestures", emptySet()).orEmpty()
        gestures = ScoreGesture.entries.filter { it.name in names }.toSet()
    }

    fun chooseMode(mode: Int) {
        screenMode = ScreenMode.entries[mode]
        prefs.edit().putInt("screenMode", mode).apply()
    }

    fun ask(enabled: Boolean) {
        askAfterImport = enabled
        prefs.edit().putBoolean("askAfterImport", enabled).apply()
    }

    fun select(gesture: ScoreGesture, enabled: Boolean) {
        val next = gestures.toggleGesture(gesture, enabled)
        gestures = next
        prefs.edit().putStringSet("gestures", next.map { it.name }.toSet()).apply()
    }
}

@Composable
internal fun ScreenAwake(playing: Boolean) {
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mode = SoftwarePrefs.screenMode
    DisposableEffect(view, lifecycle, mode, playing) {
        val previous = view.keepScreenOn
        val observer = LifecycleEventObserver { _, _ ->
            view.keepScreenOn = mode.keepsAwake(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED), playing)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            view.keepScreenOn = previous
        }
    }
}

@Composable
internal fun SoftwareSettings(mode: Int, onAppearance: () -> Unit, onTry: () -> Unit, onDismiss: () -> Unit) {
    SettingsSheet("软件设置", onDismiss) {
        Panel {
            SettingRow(
                "外观", value = when (mode) {
                    Appearance.LIGHT -> "浅色"
                    Appearance.DARK -> "深色"
                    else -> "跟随系统"
                },
                leading = { ColorSample(LocalPalette.current, Modifier.size(22.dp)) },
                onClick = onAppearance
            )
        }
        SectionLabel("屏幕常亮")
        Panel(inset = 12.dp) {
            Choices(ScreenMode.entries.map { it.label }, SoftwarePrefs.screenMode.ordinal,
                onSelect = SoftwarePrefs::chooseMode)
            SupportingText("切到后台后恢复系统超时，随时可按电源键锁屏。", Modifier.padding(top = 8.dp))
        }
        SectionLabel("节拍识别")
        Panel(inset = 12.dp) {
            SwitchLine("导入音/视频后询问是否识别节拍", SoftwarePrefs.askAfterImport,
                "关闭后仍可在歌曲设置中识别并试听。", onChange = SoftwarePrefs::ask)
        }
        SectionLabel("全屏看谱手势")
        Panel(inset = 12.dp) {
            SupportingText("轻点画面显示播放和全屏按钮。也可从画面内用以下手势直接打开菜单。")
            for (gesture in ScoreGesture.entries) {
                val checked = gesture in SoftwarePrefs.gestures
                SwitchLine(gesture.label, checked,
                    detail = if (gesture == ScoreGesture.THREE_DOWN) "部分手机会优先触发系统截图。" else "",
                    enabled = true
                ) { SoftwarePrefs.select(gesture, it) }
            }
            Button(onClick = onTry, modifier = Modifier.fillMaxWidth(), border = buttonEdge()) {
                Text("试用手势")
            }
        }
    }
}
