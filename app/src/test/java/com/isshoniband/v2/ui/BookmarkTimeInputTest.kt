package com.isshoniband.v2.ui

import com.isshoniband.v2.sync.MaxBookmarkMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookmarkTimeInputTest {
    @Test
    fun 毫秒输入和长曲目往返不丢精度() {
        listOf(0L, 1L, 10L, 999L, 60_000L, 12_345_678L, MaxBookmarkMs).forEach { ms ->
            assertEquals(ms, BookmarkTimeInput.from(ms).toMillisOrNull())
        }
        assertEquals(BookmarkTimeInput("1", "03", "004"), BookmarkTimeInput.from(63_004))
        assertEquals(3_663_004L, BookmarkTimeInput("61", "3", "4").toMillisOrNull())
    }

    @Test
    fun 空白和非法秒数不可保存() {
        listOf(
            BookmarkTimeInput("", "00", "001"), BookmarkTimeInput("0", "", "0"),
            BookmarkTimeInput("1", "22", ""), BookmarkTimeInput("3", "60", "001"),
            BookmarkTimeInput("3", "10", "1000"), BookmarkTimeInput("-1", "10", "000"),
            BookmarkTimeInput("huge", "00", "000"), BookmarkTimeInput(Long.MAX_VALUE.toString(), "0", "0")
        ).forEach {
            assertNull(it.toMillisOrNull())
            assertEquals(it, it.shifted(10))
        }
    }

    @Test
    fun 加减跨分钟并限制在可表示范围() {
        val part = BookmarkTimeInput("0", "59", "995")
        assertEquals(BookmarkTimeInput("1", "00", "005"), part.shifted(10))
        assertEquals(part, part.shifted(1000).shifted(-1000))
        assertEquals(part, part.shifted(100).shifted(-100))
        assertEquals(0L, BookmarkTimeInput.from(5L).shifted(-10).toMillisOrNull())
        assertEquals(MaxBookmarkMs, BookmarkTimeInput.from(MaxBookmarkMs).shifted(1000).toMillisOrNull())
    }
}
