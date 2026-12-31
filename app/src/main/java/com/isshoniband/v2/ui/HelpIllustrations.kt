package com.isshoniband.v2.ui

import android.graphics.Paint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.gp.GpCourse
import kotlin.math.roundToInt

internal data class GuidePoint(val x: Int, val y: Int, val label: String)

// Coordinates are percentages of the figure. Draw on the fitted bitmap, not the whole panel.
internal fun guidePoints(art: String): List<GuidePoint> = when (art) {
    "members" -> listOf(GuidePoint(57, 5, "修改房间名"), GuidePoint(60, 59, "成员状态"), GuidePoint(62, 78, "复制地址"))
    "appearance" -> listOf(GuidePoint(35, 12, "明暗模式"), GuidePoint(23, 22, "预览"), GuidePoint(21, 43, "长按色卡"))
    "gpcontrols" -> listOf(GuidePoint(11, 86, "切换模式"), GuidePoint(62, 72, "本机进度"), GuidePoint(53, 87, "本机播放"))
    "home" -> listOf(GuidePoint(43, 24, "创建排练房"), GuidePoint(90, 24, "个人练习"), GuidePoint(76, 41, "加入排练房"))
    "join" -> listOf(GuidePoint(82, 5, "重新搜索"), GuidePoint(75, 21, "选择房间"), GuidePoint(70, 43, "填写地址"))
    "room" -> listOf(GuidePoint(85, 49, "拍点灯"), GuidePoint(35, 67, "播放状态"), GuidePoint(89, 82, "播放和暂停"))
    "song" -> listOf(GuidePoint(42, 20, "全队节拍器"), GuidePoint(76, 37, "点数字改速度"), GuidePoint(90, 73, "预备拍"))
    "pause" -> listOf(GuidePoint(70, 66, "房间进度"), GuidePoint(46, 67, "起拍提示"), GuidePoint(43, 91, "播放"))
    "marks" -> listOf(GuidePoint(56, 19, "在此处添加"), GuidePoint(58, 48, "定位和编辑"), GuidePoint(82, 48, "删除整个标签"))
    "arrange" -> listOf(GuidePoint(12, 18, "曲目标签"), GuidePoint(12, 64, "变拍"), GuidePoint(88, 79, "仅本小节"))
    "caption" -> listOf(GuidePoint(88, 18, "音轨标签"), GuidePoint(88, 64, "文字提示"), GuidePoint(75, 76, "选择秒或拍"))
    "studio" -> listOf(GuidePoint(42, 36, "本机播放位置"), GuidePoint(21, 73, "按住录音或重录"), GuidePoint(11, 90, "跟曲试听"))
    "both" -> listOf(GuidePoint(56, 17, "音视频分轨"), GuidePoint(56, 35, "GP 乐谱"), GuidePoint(87, 62, "进入 GP 模式"))
    "gp" -> listOf(GuidePoint(67, 15, "GP 乐谱"), GuidePoint(28, 24, "导入"), GuidePoint(42, 47, "单独看谱"))
    "tracks" -> listOf(GuidePoint(70, 20, "已选声部"), GuidePoint(70, 32, "其他声部"))
    "flow" -> listOf(GuidePoint(23, 44, "当前小节"), GuidePoint(32, 53, "当前拍"), GuidePoint(51, 15, "下一小节和遍次"))
    "cursor" -> listOf(GuidePoint(10, 7, "全屏"), GuidePoint(20, 56, "乐谱定位"), GuidePoint(59, 30, "当前拍"))
    "locate" -> listOf(GuidePoint(70, 18, "谱面位置"), GuidePoint(78, 27, "切换遍次"), GuidePoint(49, 50, "房间小节和拍"))
    "sound" -> listOf(GuidePoint(35, 17, "本机节拍声"), GuidePoint(56, 29, "仅预备拍"), GuidePoint(36, 87, "音量与震动"))
    "preferences" -> listOf(GuidePoint(63, 14, "换一份谱"), GuidePoint(67, 32, "乐谱定位"), GuidePoint(18, 49, "谱面大小"))
    "files" -> listOf(GuidePoint(36, 13, "本机分轨"), GuidePoint(55, 22, "导入"), GuidePoint(47, 49, "试听或定位"))
    "library" -> listOf(GuidePoint(25, 23, "导入曲目包"), GuidePoint(87, 73, "添加 GP 谱"), GuidePoint(65, 81, "导出曲目包"))
    "share" -> listOf(GuidePoint(49, 13, "我的共享"), GuidePoint(20, 51, "共享当前曲目"), GuidePoint(19, 78, "共享分轨"))
    "transfer" -> listOf(GuidePoint(13, 13, "附近设备"), GuidePoint(65, 13, "收件箱"), GuidePoint(66, 37, "选择接收设备"))
    "align" -> listOf(GuidePoint(46, 16, "当前位置与标记"), GuidePoint(77, 52, "标记当前位置"), GuidePoint(47, 95, "标记对应乐谱"))
    "video" -> listOf(GuidePoint(21, 31, "主机移拍"), GuidePoint(45, 75, "本机模式"), GuidePoint(95, 76, "进入全屏"))
    "rescue" -> listOf(GuidePoint(78, 69, "前进 1 拍"), GuidePoint(23, 66, "对拍"), GuidePoint(35, 66, "同步"))
    "full" -> listOf(GuidePoint(69, 22, "编辑布局"), GuidePoint(87, 44, "直接全屏"), GuidePoint(24, 53, "控制条时长"))
    "editor" -> listOf(GuidePoint(59, 87, "编辑控件"), GuidePoint(12, 17, "拍点组"), GuidePoint(90, 19, "完成"))
    "gesture" -> listOf(GuidePoint(72, 49, "手势开关"), GuidePoint(29, 87, "试用手势"))
    "mixer" -> listOf(GuidePoint(70, 18, "分轨音乐"), GuidePoint(90, 46, "节拍器"), GuidePoint(68, 79, "节拍震动"))
    "device" -> listOf(GuidePoint(86, 23, "声音补偿"), GuidePoint(18, 42, "延迟校准"), GuidePoint(84, 60, "震动补偿"))
    "calibrate" -> listOf(GuidePoint(70, 13, "当前补偿"), GuidePoint(18, 36, "跟拍校准"), GuidePoint(18, 44, "从当前值试听"))
    "tuner" -> listOf(GuidePoint(88, 28, "音高指示"), GuidePoint(71, 51, "自动识别"), GuidePoint(18, 79, "麦克风权限"))
    "soft" -> listOf(GuidePoint(59, 14, "检查更新"), GuidePoint(50, 22, "外观"), GuidePoint(65, 69, "存储管理"))
    "storage" -> listOf(GuidePoint(70, 22, "本机分轨"), GuidePoint(70, 29, "收件箱"), GuidePoint(53, 48, "波形缓存"))
    "about" -> listOf(GuidePoint(64, 42, "使用说明"), GuidePoint(64, 50, "反馈问题"), GuidePoint(64, 67, "开源许可"))
    else -> emptyList()
}

internal fun guideLegend(labels: List<GuidePoint>) = labels.mapIndexed { i, point ->
    "①②③"[i] + " " + point.label
}.joinToString("   ")

@Composable
internal fun HelpImage(picture: ImageBitmap, caption: String, labels: List<GuidePoint>, modifier: Modifier) {
    Image(picture, caption, modifier = modifier.drawWithCache {
        val fit = minOf(size.width / picture.width, size.height / picture.height)
        val w = picture.width * fit
        val h = picture.height * fit
        val radius = minOf(10.dp.toPx(), w * .044f, h * .06f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = radius * 1.35f
            isFakeBoldText = true
        }
        onDrawWithContent {
            drawContent()
            drawIntoCanvas { canvas ->
                labels.forEachIndexed { i, point ->
                    val x = (size.width - w) * .5f + w * point.x / 100
                    val y = (size.height - h) * .5f + h * point.y / 100
                    paint.color = android.graphics.Color.WHITE
                    canvas.nativeCanvas.drawCircle(x, y, radius, paint)
                    paint.color = 0xffa22406.toInt()
                    canvas.nativeCanvas.drawCircle(x, y, radius * .87f, paint)
                    paint.color = android.graphics.Color.WHITE
                    canvas.nativeCanvas.drawText((i + 1).toString(), x, y - (paint.ascent() + paint.descent()) / 2, paint)
                }
            }
        }
    })
}

@Composable
private fun Highlight(text: String, selected: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.background(if (selected) colors.primary else colors.surfaceVariant, MaterialTheme.shapes.small)
        .padding(vertical = 9.dp, horizontal = 2.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelMedium,
            color = if (selected) inkFor(colors.primary) else colors.onSurfaceVariant)
    }
}

@Composable
internal fun RepeatIllustration() {
    // Use the reader's actual beat mapping so the diagram and the on-stage readout agree.
    val course = remember { GpCourse(4, listOf(0, 1, 2, 3, 0, 1, 2, 3, 4, 5)) }
    var beat by rememberSaveable { mutableIntStateOf(24) }
    val place = course.at(beat - 8.0)
    val bar = beat / 4 + 1
    val phase = beat % 4 + 1
    Panel(inset = 14.dp) {
        Text("试一试 · 前奏两小节，主歌唱两遍", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))
        Text("房间　第 $bar 小节 · 第 $phase 拍", style = MaterialTheme.typography.bodyLarge)
        Text("谱面　" + (place?.label() ?: "等前奏结束"), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf("前奏", "主歌 1", "主歌 2", "副歌").forEachIndexed { i, text ->
                val start = listOf(0, 8, 24, 40, 48)
                Highlight(text, beat in start[i] until start[i + 1], Modifier.weight(1f))
            }
        }
        Slider(value = beat.toFloat(), onValueChange = { beat = it.roundToInt() }, valueRange = 0f..47f, steps = 46)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { beat-- }, enabled = beat > 0) { Text("退 1 拍") }
            TextButton(onClick = { beat = 24 }) { Text("第二遍") }
            TextButton(onClick = { beat++ }, enabled = beat < 47) { Text("进 1 拍") }
        }
        SupportingText("从房间第 3 小节开始对谱。拖动滑块，看上下两行怎么变。这里只演示，不会开播。")
    }
}

@Composable
internal fun StartIllustration() {
    Panel(inset = 14.dp) {
        Text("停在 17.5 秒 · 120 BPM · 每小节 4 拍", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Highlight("12 秒\n开始数拍", false, Modifier.weight(1f))
            Highlight("16 秒\n第 9 小节进", true, Modifier.weight(1f))
            Highlight("17.5 秒\n原暂停处", false, Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        SupportingText("预备 8 拍正好 4 秒。拖进度条、按进退键或跳到同一条书签，进场位置相同。")
    }
}
