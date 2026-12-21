package com.omarea.common.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class ShellQuoteTest {
    @Test
    fun plainValue_isWrappedInSingleQuotes() {
        assertEquals("'/system/bin'", ShellQuote.quote("/system/bin"))
        assertEquals("''", ShellQuote.quote(""))
    }

    @Test
    fun singleQuote_isClosedEscapedAndReopened() {
        assertEquals("'a'\\''b'", ShellQuote.quote("a'b"))
        assertEquals("''\\'''", ShellQuote.quote("'"))
    }

    @Test
    fun shellMetacharacters_stayLiteralInsideSingleQuotes() {
        val value = "\$HOME \"x\" `id` a;b|c&d\nnext"
        val quoted = ShellQuote.quote(value)
        assertEquals("'" + value + "'", quoted)
        assertEquals(true, quoted.startsWith("'"))
        assertEquals(true, quoted.endsWith("'"))
    }

    @Test
    fun pathWithQuote_keepsSuffixAfterQuotedQuote() {
        assertEquals("'/data/用户'\\''s dir/page.xml'", ShellQuote.quote("/data/用户's dir/page.xml"))
    }
}
