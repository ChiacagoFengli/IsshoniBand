package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.Session
import java.io.File

/** 曲目和独立文件使用相同的两个入口。只进入相应房间，不触发播放。 */
@Composable
internal fun LibraryStartButtons(
    song: String = "", part: File? = null, enabled: Boolean,
    score: com.isshoniband.v2.gp.GpFile? = null, beforeStart: () -> Unit = {}
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        val action: @Composable (Boolean, Modifier) -> Unit = { solo, modifier ->
            Button(
                onClick = {
                    beforeStart()
                    Session.startFromLibrary(solo, song, part, score)
                },
                enabled = enabled, modifier = modifier.heightIn(min = 46.dp),
                border = buttonEdge(secondary = !solo), elevation = null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (solo) colors.primary else colors.secondary,
                    contentColor = if (solo) colors.onPrimary else colors.onSecondary),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            ) {
                BandIcon(if (solo) Symbol.Person else Symbol.People, Modifier.size(19.dp), LocalContentColor.current)
                Spacer(Modifier.width(6.dp))
                Text(if (solo) "个人练习" else "创建排练房")
            }
        }
        if (maxWidth >= 258.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                action(false, Modifier.weight(1f))
                action(true, Modifier.weight(1f))
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            action(false, Modifier.fillMaxWidth())
            action(true, Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun LibraryNaming(
    title: String, initial: String, detail: String, onDismiss: () -> Unit, save: (String) -> String?
) {
    var value by remember(initial) { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            ScrollColumn(background = MaterialTheme.colorScheme.surface) {
                if (detail.isNotBlank()) {
                    SupportingText(detail)
                    Spacer(Modifier.height(12.dp))
                }
                OutlinedTextField(value = value, onValueChange = { value = it; error = null },
                    label = { Text("名称") }, singleLine = true, colors = fieldColors(),
                    isError = error != null, modifier = Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { error = save(value.trim()) }, enabled = value.isNotBlank(),
                border = buttonEdge(), elevation = null) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss, colors = textActionColors()) { Text("取消") } }
    )
}
