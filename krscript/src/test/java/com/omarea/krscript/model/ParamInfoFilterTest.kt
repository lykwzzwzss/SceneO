package com.omarea.krscript.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParamInfoFilterTest {
    @Test
    fun unlimitedOrNullSource_returnsSource() {
        assertNull(ParamInfoFilter.limitSource(null, 3, 1, 10))
        val text = "abcdef"
        assertEquals(text, ParamInfoFilter.limitSource(text, 100, 0, -1))
    }

    @Test
    fun insertionWithinLimit_isAcceptedUnchanged() {
        val text = "ab"
        assertEquals(text, ParamInfoFilter.limitSource(text, 3, 0, 5))
        assertEquals(text, ParamInfoFilter.limitSource(text, 2, 0, 4))
    }

    @Test
    fun insertionExceedingRemainingRoom_isTruncatedNotAcceptedWhole() {
        // 目标已有 3 个字符，maxLength=5，一次粘贴 4 个字符只应写入前 2 个
        assertEquals("ab", ParamInfoFilter.limitSource("abcd", 3, 0, 5))
        assertEquals("a", ParamInfoFilter.limitSource("a", 0, 0, 1))
    }

    @Test
    fun replacingSelection_usesReplacedLength() {
        // 选中 2 个字符替换为 3 个字符，长度 4→5，允许
        val text = "xyz"
        assertEquals(text, ParamInfoFilter.limitSource(text, 4, 2, 5))
        // 不允许时的截断：剩余额度 = 5 - (4 - 2) = 3
        assertEquals("xy", ParamInfoFilter.limitSource("xyz", 4, 2, 4))
    }

    @Test
    fun noRemainingRoom_rejectsInsertion() {
        assertEquals("", ParamInfoFilter.limitSource("a", 5, 0, 5))
        assertEquals("", ParamInfoFilter.limitSource("a", 6, 0, 5))
    }
}
