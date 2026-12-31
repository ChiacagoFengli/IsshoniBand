package com.isshoniband.v2.ui

import java.io.File
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class HelpTopicsTest {
    private val assets = File("src/main/assets/help")
    private val topics = Json.decodeFromString<List<HelpTopic>>(assets.resolve("topics.json").readText())

    @Test fun manualIsSelfContained() {
        val ids = topics.map { it.id }.toSet()
        assertEquals(ids.size, topics.size)
        assertTrue(ids.containsAll(listOf("start", "gp", "gprepeat", "rescue", "delay", "update")))
        assertEquals(8, topics.groupBy { it.group }.size)
        topics.forEach { t ->
            assertTrue(t.id, t.title.isNotBlank() && t.entry.isNotBlank() && t.caption.isNotBlank())
            assertTrue(t.id, t.steps.size >= 2 && t.steps.none(String::isBlank) && t.tip.isNotBlank())
            assertTrue(t.id, t.related.isNotEmpty() && t.id !in t.related && ids.containsAll(t.related))
            val points = guidePoints(t.art)
            assertTrue(t.id, points.size in 1..3 && points.all { it.x in 1..99 && it.y in 1..99 && it.label.isNotBlank() })
            assertTrue(t.id, guideLegend(points).contains("①"))
            val pic = assets.resolve(t.art + ".webp")
            assertTrue(t.id, pic.length() > 100)
            val header = pic.inputStream().use { stream -> ByteArray(12).also { stream.read(it) } }
            assertEquals("WEBP", String(header, 8, 4, Charsets.US_ASCII))
        }
    }

    @Test fun gpInstructionsMatchTheSharedPlayer() {
        val guide = topics.associateBy { it.id }
        val start = guide.getValue("gp")
        assertTrue(start.steps.any { "进入 GP 模式" in it })
        assertTrue(start.steps.any { "选 GP 谱" in it })
        assertTrue(guide.getValue("gpview").steps.any { "直接全屏" in it })
        assertTrue(guide.getValue("gpteam").steps.any { "进入视频模式" in it })
        assertTrue(guide.getValue("full").tip.contains("GP"))
        assertFalse(topics.any { "「打开乐谱」" in it.toString() || "「控制」" in it.toString() })
    }

    @Test fun searchFindsFirstActionForCommonQuestions() {
        mapOf("视频慢一拍" to "rescue", "慢1拍" to "rescue", "没有声音" to "sound",
            "没声音" to "sound", "第二遍" to "gprepeat", "gp 谱 导入" to "gp",
            "0 ms" to "delay", "选分轨" to "openpart", "下载更新" to "update",
            "标记当前位置" to "align", "点按对齐首拍" to "align", "撤销微调" to "preview", "横向滚动" to "gpflow", "下一小节" to "gpflow", "逐行翻谱" to "gpflow",
            "双指下滑" to "gesture", "GP 定位" to "gpanchor", "GP谱怎么全屏" to "gpview", "两点校正" to "drift"
        ).forEach { (query, id) -> assertEquals(query, id, topics.searchHelp(query).firstOrNull()?.id) }
        assertEquals(topics, topics.searchHelp(" "))
        assertTrue(topics.searchHelp("zzzzzzz").isEmpty())
    }

    @Test fun labelAndStudioHelp() {
        val guide = topics.associateBy { it.id }
        assertTrue(guide.getValue("join").steps.any { "3.5.5" in it })
        assertTrue(guide.getValue("package").tip.contains("语音"))
        assertTrue(guide.getValue("mark").steps.any { "仅移除语音" in it })
        assertTrue(guide.getValue("studio").steps.any { "本机" in it })
        mapOf("书签" to "mark", "在此处添加" to "mark", "录音" to "studio", "文字提示" to "cue",
            "变拍标签" to "arrange", "变速标签" to "arrange").forEach { (query, id) ->
            assertEquals(query, id, topics.searchHelp(query).firstOrNull()?.id)
        }
    }
}
