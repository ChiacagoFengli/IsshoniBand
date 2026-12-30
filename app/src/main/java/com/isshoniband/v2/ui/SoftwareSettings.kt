package com.isshoniband.v2.ui

import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.viewmodel.compose.viewModel
import com.isshoniband.v2.update.UpdateViewModel
import com.isshoniband.v2.BuildConfig
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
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

    var startFullscreen by mutableStateOf(false)
        private set
    var followOrientation by mutableStateOf(false)
        private set
    var controlsSeconds by mutableIntStateOf(DefaultVideoSeconds)
        private set

    private var landscapeLayout by mutableStateOf(ControlLayout())
    private var portraitLayout by mutableStateOf(ControlLayout())

    fun layout(landscape: Boolean) = if (landscape) landscapeLayout else portraitLayout

    fun saveLayouts(landscape: ControlLayout, portrait: ControlLayout) {
        prefs.edit().putString("score.layout.landscape", landscape.encode())
            .putString("score.layout.portrait", portrait.encode()).apply()
        landscapeLayout = landscape
        portraitLayout = portrait
    }

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("software", Context.MODE_PRIVATE)
        screenMode = ScreenMode.entries.getOrNull(prefs.getInt("screenMode", 0)) ?: ScreenMode.FOREGROUND
        askAfterImport = prefs.getBoolean("askAfterImport", true)
        startFullscreen = prefs.getBoolean("video.fullscreen", false)
        followOrientation = prefs.getBoolean("video.rotate", false)
        controlsSeconds = controlTimeout(prefs.getInt("video.seconds", DefaultVideoSeconds))
        landscapeLayout = ControlLayout.read(prefs.getString("score.layout.landscape", null))
        portraitLayout = ControlLayout.read(prefs.getString("score.layout.portrait", null))
        val names = prefs.getStringSet("gestures", emptySet()).orEmpty()
        gestures = ScoreGesture.entries.filter { it.name in names }.toSet()
    }

    fun videoMode(fullscreen: Boolean) {
        startFullscreen = fullscreen
        prefs.edit().putBoolean("video.fullscreen", fullscreen).apply()
    }

    fun rotate(enabled: Boolean) {
        followOrientation = enabled
        prefs.edit().putBoolean("video.rotate", enabled).apply()
    }

    fun videoTimeout(seconds: Int) {
        controlsSeconds = controlTimeout(seconds)
        prefs.edit().putInt("video.seconds", controlsSeconds).apply()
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
internal fun SoftwareSettings(
    mode: Int, onAppearance: () -> Unit, onScreen: () -> Unit, onVideo: () -> Unit,
    onStorage: () -> Unit, onAbout: () -> Unit, onDismiss: () -> Unit
) {
    val updates = viewModel<UpdateViewModel>().updates
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    SettingsSheet("软件设置", onDismiss) {
        Panel {
            SettingRow("检查更新", value = "v${BuildConfig.VERSION_NAME}", onClick = updates::check)
            PanelDivider()
            SettingRow(
                "外观", value = when (mode) {
                    Appearance.LIGHT -> "浅色"
                    Appearance.DARK -> "深色"
                    else -> "跟随系统"
                },
                leading = { ColorSample(LocalPalette.current, Modifier.size(22.dp)) },
                onClick = onAppearance
            )
            PanelDivider()
            SettingRow("屏幕常亮", value = SoftwarePrefs.screenMode.label, onClick = onScreen)
            PanelDivider()
            val gestures = SoftwarePrefs.gestures
            SettingRow("全屏模式设置", detail = "拍点、按钮布局 · " + when (gestures.size) {
                0 -> "手势未开启"
                1 -> gestures.first().label
                else -> "已启用 ${gestures.size} 种手势"
            }, onClick = onVideo)
        }
        SectionLabel("节拍识别")
        Panel(inset = 12.dp) {
            SwitchLine("导入后询问节拍识别", SoftwarePrefs.askAfterImport,
                "关闭后仍可在「编排」中识别并试听。", onChange = SoftwarePrefs::ask)
        }
        Panel(Modifier.padding(top = 16.dp)) {
            SettingRow("存储管理", onClick = onStorage)
            PanelDivider(16.dp)
            SettingRow("关于一休尼帮多", onClick = onAbout)
        }
    }
    UpdatePrompt(updates) { url ->
        runCatching { browser.openUri(url) }.onFailure {
            Toast.makeText(context, "无法打开链接，请检查浏览器。", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun ScreenSettings(onDismiss: () -> Unit) {
    SettingsSheet("屏幕常亮", onDismiss, closeLabel = "返回") {
        Panel(inset = 12.dp) {
            Choices(ScreenMode.entries.map { it.label }, SoftwarePrefs.screenMode.ordinal,
                onSelect = SoftwarePrefs::chooseMode)
            SupportingText("切到后台后恢复系统超时，随时可按电源键锁屏。", Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
internal fun VideoSettings(onTry: () -> Unit, onEdit: () -> Unit, onDismiss: () -> Unit) {
    SettingsSheet("全屏模式设置", onDismiss, closeLabel = "返回") {
        SectionLabel("拍点与按钮")
        Panel {
            SettingRow("编辑全屏布局", Symbol.Sliders, detail = "横竖屏分别保存", onClick = onEdit)
            PanelDivider(12.dp)
            Column(Modifier.padding(horizontal = 12.dp)) {
                SwitchLine("跟随设备旋转", SoftwarePrefs.followOrientation, "关闭时看谱优先使用横屏。", onChange = SoftwarePrefs::rotate)
            }
        }
        SectionLabel("进入视频谱或 GP 谱时")
        Panel(inset = 12.dp) {
            Choices(listOf("先显示菜单", "直接全屏"), if (SoftwarePrefs.startFullscreen) 1 else 0) {
                SoftwarePrefs.videoMode(it == 1)
            }
        }
        SectionLabel("全屏控制条")
        Panel(inset = 12.dp) {
            Choices(controlDurations.map { if (it == 0) "常显" else "$it 秒" },
                controlDurations.indexOf(SoftwarePrefs.controlsSeconds)) { SoftwarePrefs.videoTimeout(controlDurations[it]) }
        }
        SectionLabel("全屏看谱手势")
        Panel(inset = 12.dp) {
            SupportingText("轻点画面显示控制条，以下手势打开菜单。")
            for (gesture in ScoreGesture.entries) {
                val checked = gesture in SoftwarePrefs.gestures
                SwitchLine(gesture.label, checked,
                    detail = if (gesture == ScoreGesture.THREE_DOWN) "部分手机会优先触发系统截图。" else "",
                    enabled = true
                ) { SoftwarePrefs.select(gesture, it) }
            }
            Button(elevation = null, onClick = onTry, modifier = Modifier.fillMaxWidth(), border = buttonEdge()) {
                Text("试用手势")
            }
        }
    }
}
