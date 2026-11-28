package com.omarea.audit

import com.omarea.common.shared.FilePathResolver
import com.omarea.krscript.config.Suffix2Mime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.regex.Pattern

class Batch4AuditFixesTest {

    @Test
    fun suffix2Mime_handlesMultiValueExtensions() {
        val mapper = Suffix2Mime()
        assertEquals("image/jpeg", mapper.toMime("jpg"))
        assertEquals("image/jpeg", mapper.toMime("jpeg"))
        assertEquals("image/jpeg", mapper.toMime("jpe"))
        assertEquals("application/x-tar", mapper.toMime("tar"))
        assertEquals("application/x-tar", mapper.toMime("tgz"))
        assertEquals("text/html", mapper.toMime("html"))
        assertEquals("text/html", mapper.toMime("htm"))
        assertEquals("", mapper.toMime("unknown_ext"))
    }

    @Test
    fun filePathResolver_generateFileName_stripsTraversal() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "scene_test_resolver")
        tempDir.mkdirs()
        try {
            val file = FilePathResolver.generateFileName("../../etc/passwd", tempDir)
            assertNotNull(file)
            assertEquals("passwd", file!!.name)
            assertEquals(tempDir.canonicalPath, file.parentFile!!.canonicalPath)
            assertNull(FilePathResolver.generateFileName(null, tempDir))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun progressPattern_rejectsMalformedInput() {
        val pattern = Pattern.compile("^progress:\\[-?\\d+/\\d+]$")
        assertTrue(pattern.matcher("progress:[50/100]").matches())
        assertTrue(pattern.matcher("progress:[-1/100]").matches())
        assertEquals(false, pattern.matcher("progress:[--1/100]").matches())
        assertEquals(false, pattern.matcher("progress:[1\\2/100]").matches())
    }
}
