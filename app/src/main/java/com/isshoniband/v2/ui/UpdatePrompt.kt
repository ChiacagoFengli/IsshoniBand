package com.isshoniband.v2.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.isshoniband.v2.BuildConfig
import com.isshoniband.v2.update.LATEST_URL
import com.isshoniband.v2.update.UpdateSession
import com.isshoniband.v2.update.UpdateState
import com.isshoniband.v2.update.installIntent

@Composable
internal fun UpdatePrompt(updates: UpdateSession, open: (String) -> Unit) {
    val status by updates.state.collectAsStateWithLifecycle()
    if (status == UpdateState.Closed) return
    val context = LocalContext.current
    fun canInstall() = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    fun install() {
        val ready = updates.state.value as? UpdateState.Ready ?: return
        runCatching {
            check(ready.file.isFile && ready.file.length() == ready.info.size)
            context.startActivity(installIntent(context, ready.file))
        }.onFailure { updates.installUnavailable() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (canInstall()) install()
        else Toast.makeText(context, "未允许安装，可稍后重试。", Toast.LENGTH_SHORT).show()
    }
    UpdateDialog(status, updates::close, updates::check, updates::download, open) {
        if (canInstall()) install()
        else runCatching {
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
        }.onFailure { updates.installUnavailable() }
    }
}

@Composable
internal fun UpdateDialog(
    status: UpdateState, close: () -> Unit, check: () -> Unit, download: () -> Unit,
    open: (String) -> Unit, install: () -> Unit
) {
    val title = when (status) {
        UpdateState.Closed -> return
        UpdateState.Checking -> "正在检查更新…"
        UpdateState.Current -> "已是最新版本"
        is UpdateState.Available -> "发现新版本"
        is UpdateState.Downloading -> if (status.percent < 100) "正在下载  ${status.percent}%" else "正在校验安装包…"
        is UpdateState.Ready -> "可以安装  v${status.info.versionName}"
        is UpdateState.Failed -> "更新未完成"
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (status) {
                    UpdateState.Closed -> Unit
                    UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    UpdateState.Current -> Text("一休尼帮多  v${BuildConfig.VERSION_NAME}")
                    is UpdateState.Available -> {
                        SupportingText("v${BuildConfig.VERSION_NAME}  →  v${status.info.versionName}    ·    ${sizeText(status.info.size)}")
                        status.info.notes.forEach { line -> Text("•  $line", style = MaterialTheme.typography.bodyMedium) }
                    }
                    is UpdateState.Downloading -> LinearProgressIndicator(
                        progress = { status.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    is UpdateState.Ready -> Text("安装包已通过校验。")
                    is UpdateState.Failed -> Text(status.message)
                }
                val browserUrl = when (status) {
                    is UpdateState.Failed -> status.retryDownload?.apkUrl ?: LATEST_URL
                    is UpdateState.Ready -> status.info.apkUrl
                    else -> null
                }
                if (browserUrl != null) {
                    TextButton(onClick = { open(browserUrl) }, colors = textActionColors()) {
                        Text(if (browserUrl == LATEST_URL) "打开发布页" else "浏览器下载")
                    }
                }
            }
        },
        confirmButton = {
            val (label, action) = when (status) {
                is UpdateState.Available -> "下载更新" to download
                is UpdateState.Ready -> "立即安装" to install
                is UpdateState.Failed -> "重试" to if (status.retryDownload == null) check else download
                UpdateState.Current -> "完成" to close
                else -> "取消" to close
            }
            Button(onClick = action, border = buttonEdge(), elevation = null) { Text(label) }
        },
        dismissButton = {
            if (status is UpdateState.Available || status is UpdateState.Ready || status is UpdateState.Failed)
                TextButton(onClick = close, colors = textActionColors()) { Text("关闭") }
        }
    )
}
