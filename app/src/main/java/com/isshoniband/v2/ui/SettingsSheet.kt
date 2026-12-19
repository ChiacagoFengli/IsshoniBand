package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// null 为普通弹层，false 为首页单栏，true 为首页右栏。只消费一层，编辑弹窗独立。
internal val LocalHomeSide = androidx.compose.runtime.staticCompositionLocalOf<Boolean?> { null }

/** 统一的全高面板。只有正文滚动，键盘打开时完成按钮仍在顶部。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SheetFrame(
    title: String,
    onDismiss: () -> Unit,
    onSave: (() -> Unit)? = null,
    canSave: Boolean = true,
    closeLabel: String = "完成",
    saveLabel: String = "保存",
    preventHide: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val home = LocalHomeSide.current
    val inSide = home == true
    val frame: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = if (inSide) 0.dp else if (home != null) 20.dp else 16.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (onSave != null) {
                    TextButton(colors = textActionColors(), onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(4.dp))
                }
                Button(elevation = null, border = buttonEdge(), onClick = onSave ?: onDismiss, enabled = canSave) {
                    Text(if (onSave != null) saveLabel else if (home != null) "返回" else closeLabel)
                }
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalHomeSide provides null) { content() }
        }
    }
    if (inSide) {
        androidx.activity.compose.BackHandler(onBack = onDismiss)
        frame()
        return
    }
    val colors = MaterialTheme.colorScheme
    val blocked = androidx.compose.runtime.rememberUpdatedState(preventHide)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { next ->
            next != androidx.compose.material3.SheetValue.Hidden || !blocked.value
        }),
        sheetMaxWidth = if (home != null) 520.dp else 880.dp,
        shape = RectangleShape,
        containerColor = colors.background,
        contentColor = colors.onBackground,
        contentWindowInsets = { WindowInsets.safeDrawing },
        dragHandle = null
    ) {
        frame()
    }
}

@Composable
internal fun SettingsSheet(
    title: String,
    onDismiss: () -> Unit,
    onSave: (() -> Unit)? = null,
    canSave: Boolean = true,
    closeLabel: String = "完成",
    saveLabel: String = "保存",
    preventHide: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    SheetFrame(title, onDismiss, onSave, canSave, closeLabel, saveLabel, preventHide) {
        ScrollColumn(
            Modifier.weight(1f).fillMaxWidth(), Modifier.padding(top = 6.dp, bottom = 24.dp),
            outer = ScrollGutter, content = content
        )
    }
}

@Composable
internal fun SheetColumns(
    first: @Composable ColumnScope.() -> Unit,
    second: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 600.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f), content = first)
                Column(Modifier.weight(1f), content = second)
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                first()
                second()
            }
        }
    }
}

@Composable
internal fun SwitchLine(
    title: String,
    checked: Boolean,
    detail: String = "",
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange
        ).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotBlank()) SupportingText(detail, Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked, onCheckedChange = null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedBorderColor = if (MaterialTheme.colorScheme.run { needsEdge(primary) }) {
                    MaterialTheme.colorScheme.outline
                } else MaterialTheme.colorScheme.primary
            )
        )
    }
}

@Composable
internal fun MiniSlider(
    label: String,
    value: Int,
    enabled: Boolean = true,
    onValueChange: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Text(
                "$value%", style = MaterialTheme.typography.titleSmall,
                color = if (enabled) MaterialTheme.colorScheme.run { legible(primary) } else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = value.toFloat(), onValueChange = { onValueChange(it.toInt()) },
            valueRange = 0f..100f, enabled = enabled, colors = sliderColors(),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }
        )
    }
}

@Composable
internal fun sliderColors() = SliderDefaults.colors(
    thumbColor = MaterialTheme.colorScheme.primary,
    activeTrackColor = MaterialTheme.colorScheme.primary,
    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
)

@Composable
internal fun NameDialog(
    title: String,
    detail: String,
    placeholder: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    nameLabel: String = "预设名"
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            ScrollColumn(background = MaterialTheme.colorScheme.surface) {
                SupportingText(detail)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    colors = fieldColors(),
                    value = name, onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text(nameLabel) },
                    placeholder = { Text(placeholder) }, singleLine = true
                )
            }
        },
        confirmButton = {
            Button(elevation = null, border = buttonEdge(), onClick = { onSave(name.trim()) }, enabled = name.isNotBlank()) { Text("保存") }
        },
        dismissButton = { TextButton(colors = textActionColors(), onClick = onDismiss) { Text("取消") } }
    )
}
