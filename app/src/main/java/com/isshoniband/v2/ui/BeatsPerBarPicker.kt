package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.BeatsPerBarRange
import com.isshoniband.v2.sync.Grid

/** 一拍始终对应一个 BPM 脉冲。中间可直选，左右可逐拍增减。 */
@Composable
internal fun BeatsPerBarPicker(grid: Grid, enabled: Boolean, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val count = grid.beatsPerBar
    val colors = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = colors.surfaceVariant) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun step(delta: Int) {
                TextButton(
                    onClick = { onSelect(count + delta) },
                    enabled = enabled && count + delta in BeatsPerBarRange, colors = textActionColors(),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(48.dp).semantics {
                        contentDescription = if (delta < 0) "每小节减少一拍" else "每小节增加一拍"
                    }
                ) { Text(if (delta < 0) "−" else "+", style = MaterialTheme.typography.titleMedium) }
            }
            step(-1)
            TextButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 2.dp), colors = textActionColors()) {
                Text(grid.meterLabel, color = colors.onSurface.copy(alpha = if (enabled) 1f else .6f),
                    style = MaterialTheme.typography.titleSmall)
            }
            step(1)
        }
    }
    if (open && enabled) {
        AlertDialog(onDismissRequest = { open = false }, title = { Text("每小节拍数") },
            text = {
                ScrollColumn(outer = ScrollGutter, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Choices(BeatsPerBarRange.map { if (it == 1) "单拍" else "$it 拍" },
                        count - BeatsPerBarRange.first) { index ->
                        open = false
                        if (index + BeatsPerBarRange.first != count) onSelect(index + BeatsPerBarRange.first)
                    }
                    SupportingText("单拍时每拍一样响，不区分小节。改变拍数不会改变 BPM。")
                }
            },
            confirmButton = { TextButton({ open = false }, colors = textActionColors()) { Text("取消") } })
    }
}
