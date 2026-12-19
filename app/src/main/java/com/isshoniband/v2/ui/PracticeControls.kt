package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.*

/** 选完两点即恢复普通书签操作。改端点时取消会恢复原来的区间。 */
internal class PracticePicker(private val current: PracticeLoop?) {
    var a by mutableStateOf(current?.a)
        private set
    var b by mutableStateOf(current?.b)
        private set
    var picking by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf("")
        private set
    val checked get() = current != null || picking != null

    fun choose(side: String) {
        picking = side
        error = ""
    }

    fun cancel() {
        a = current?.a
        b = current?.b
        picking = null
        error = ""
    }

    fun reconcile(book: RoomBookmarks, grid: Grid, endUs: Long) {
        if (picking == null) return
        fun valid(id: String?) = id == null || book.items.any { it.id == id && it.exactUs(grid).insideSong(endUs) }
        if (book.items.isEmpty() || !valid(a) || !valid(b)) cancel()
    }

    fun pick(id: String, book: RoomBookmarks, grid: Grid, endUs: Long) {
        val target = book.items.find { it.id == id }?.exactUs(grid) ?: return
        if (endUs > 0 && target > endUs) {
            error = "这个书签超出了歌曲时长"
            return
        }
        if (picking == "A") {
            a = id
            if (book.range(id, b.orEmpty(), grid, endUs) == null) {
                b = null
                choose("B")
                return
            }
        } else if (picking == "B") {
            if (book.range(a.orEmpty(), id, grid, endUs) == null) {
                error = "终点要晚于起点"
                return
            }
            b = id
        } else return
        if (Session.configureLoop(a.orEmpty(), b.orEmpty())) {
            picking = null
            error = ""
        } else error = "请重新选择循环范围"
    }
}

@Composable
internal fun PracticeControls(picker: PracticePicker, book: RoomBookmarks, onExpand: () -> Unit) {
    SwitchLine("循环练习", picker.checked) { on ->
        if (on) {
            onExpand()
            if (!Session.useSavedLoop()) picker.choose("A")
        } else {
            picker.cancel()
            Session.endLoop()
        }
    }
    if (!picker.checked) return
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (side in listOf("A", "B")) {
            val first = side == "A"
            val id = if (first) picker.a else picker.b
            val item = book.items.find { it.id == id }
            val name = item?.let { it.name.ifBlank { bookmarkTime(it.positionMs) } }
                ?: if (first) "起点" else "终点"
            val focus = picker.picking == side
            Surface(
                onClick = { onExpand(); picker.choose(side) },
                enabled = first || picker.a != null,
                modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                shape = CircleShape,
                color = if (focus) colors.primary else colors.surfaceVariant,
                contentColor = if (focus) colors.onPrimary else colors.onSurface
            ) {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(side, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.width(8.dp))
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    if (picker.picking != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val hint = if (picker.picking == "A") "点下方书签选起点" else "选终点，或播放到结尾再添加书签"
            Text(picker.error.ifBlank { hint }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = if (picker.error.isBlank()) colors.onSurfaceVariant else colors.error)
            TextButton(onClick = picker::cancel, colors = textActionColors()) { Text("取消") }
        }
    }
}
