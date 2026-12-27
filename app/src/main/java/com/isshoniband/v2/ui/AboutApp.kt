package com.isshoniband.v2.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.isshoniband.v2.BuildConfig
import com.isshoniband.v2.R
import com.isshoniband.v2.update.PROJECT_URL
import com.isshoniband.v2.update.UpdateViewModel

@Composable
internal fun AboutApp(onLicenses: () -> Unit, onDismiss: () -> Unit) {
    val updates = viewModel<UpdateViewModel>().updates
    val help = remember { mutableStateOf(false) }
    if (help.value) {
        HelpManual { help.value = false }
        return
    }
    val browser = LocalUriHandler.current
    val context = LocalContext.current
    fun open(url: String) {
        runCatching { browser.openUri(url) }.onFailure {
            Toast.makeText(context, "无法打开链接，请检查浏览器。", Toast.LENGTH_SHORT).show()
        }
    }
    SettingsSheet("关于一休尼帮多", onDismiss, closeLabel = "返回") {
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null,
                Modifier.size(88.dp).background(Color(0xFFFCFDFF), RoundedCornerShape(22.dp)))
            Text("一休尼帮多", style = MaterialTheme.typography.headlineSmall)
            SupportingText("IsshoniBand  ·  v${BuildConfig.VERSION_NAME}")
        }
        Panel {
            SettingRow("使用说明", onClick = { help.value = true })
            PanelDivider()
            SettingRow("检查更新", onClick = updates::check)
            PanelDivider()
            SettingRow("反馈问题", onClick = { open("$PROJECT_URL/issues") })
            PanelDivider()
            SettingRow("项目主页", value = "GitHub", onClick = { open(PROJECT_URL) })
            PanelDivider()
            SettingRow("开源许可", onClick = onLicenses)
        }
    }
    UpdatePrompt(updates, ::open)
}

@Composable
internal fun DependencyLicenses(onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val notes = remember(assets) {
        listOf("third-party-notices.txt", "gp/LICENSE", "gp/Bravura-OFL.txt").joinToString("\n\n") {
            assets.open(it).bufferedReader().use { reader -> reader.readText() }
        }
    }
    SettingsSheet("开源许可", onDismiss, closeLabel = "返回") {
        SectionLabel("第三方组件")
        Panel(inset = 16.dp) {
            SelectionContainer { Text(notes, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
