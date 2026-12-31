package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp

@Composable
internal fun ActionPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    content: @Composable RowScope.() -> Unit
) {
    val c = MaterialTheme.colorScheme
    val ink = if (danger) c.error else c.onSurface
    val fill = ink.copy(alpha = if (danger) .12f else .09f).compositeOver(c.surface)
    Button(onClick = onClick, modifier = modifier.padding(horizontal = 2.dp),
        enabled = enabled, elevation = null, contentPadding = contentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = c.legible(ink, fill)),
        content = content)
}

@Composable
internal fun EditHint() {
    Icon(Icons.Default.Edit, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun OffsetInput(value: String, change: (String) -> Unit) {
    val n = value.toIntOrNull()
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        fun step(delta: Int) = change(((n ?: 0) + delta).coerceIn(-60000,60000).toString())
        ActionPill({ step(-1) }, Modifier.size(48.dp), enabled = n != -60000,
            contentPadding = PaddingValues(0.dp)) { Text("−") }
        OutlinedTextField(value, { if (it.matches(Regex("[+-]?[0-9]{0,5}"))) change(it) },
            label = { Text("偏移（毫秒）") }, singleLine = true, isError = n !in -60000..60000,
            modifier = Modifier.weight(1f), colors = fieldColors())
        ActionPill({ step(1) }, Modifier.size(48.dp), enabled = n != 60000,
            contentPadding = PaddingValues(0.dp)) { Text("＋") }
    }
    SupportingText("负数提前，正数延后 · 每次微调 1 毫秒")
}
