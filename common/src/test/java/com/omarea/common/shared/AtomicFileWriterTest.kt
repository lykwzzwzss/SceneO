package com.omarea.common.shared

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AtomicFileWriterTest {
    private val tempDirs = ArrayList<File>()

    private fun newTempDir(): File {
        val dir = Files.createTempDirectory("atomic-writer-test").toFile()
        tempDirs.add(dir)
        return dir
    }

    @After
    fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun tempFiles(dir: File): List<String> =
            (dir.list() ?: emptyArray()).filter { it.startsWith(".atomic-") }.toList()

    @Test
    fun writeBytes_createsParentDirectoriesAndFile() {
        val root = newTempDir()
        val file = File(root, "a/b/objects/config.dat")
        val bytes = byteArrayOf(1, 2, 3, 4, -1)
        AtomicFileWriter.writeBytes(file, bytes)
        assertTrue(file.isFile)
        assertTrue(file.readBytes().contentEquals(bytes))
        assertTrue(tempFiles(file.parentFile!!).isEmpty())
    }

    @Test
    fun writeBytes_overwritesExistingFile() {
        val dir = newTempDir()
        val file = File(dir, "config.dat")
        file.writeText("old-content-that-is-longer")
        AtomicFileWriter.writeBytes(file, "new".toByteArray())
        assertEquals("new", file.readText())
        assertTrue(tempFiles(dir).isEmpty())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun write_whenWriterThrows_keepsOldContentAndDeletesTemp() {
        val dir = newTempDir()
        val file = File(dir, "config.dat")
        file.writeText("old-content")
        try {
            AtomicFileWriter.write(file) { out ->
                out.write("partial".toByteArray())
                throw IOException("simulated failure")
            }
            fail("expected IOException")
        } catch (expected: IOException) {
            assertEquals("simulated failure", expected.message)
        }
        assertEquals("old-content", file.readText())
        assertTrue(tempFiles(dir).isEmpty())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun write_whenTargetIsNonEmptyDirectory_cleansTempAndKeepsDirectory() {
        val dir = newTempDir()
        val target = File(dir, "target")
        assertTrue(target.mkdirs())
        val child = File(target, "keep.txt")
        child.writeText("keep")
        try {
            AtomicFileWriter.writeBytes(target, "new".toByteArray())
            fail("expected IOException")
        } catch (expected: IOException) {
        }
        assertTrue(target.isDirectory)
        assertEquals("keep", child.readText())
        assertTrue(tempFiles(dir).isEmpty())
    }

    private data class Payload(val id: Int, val text: String) : Serializable

    @Test
    fun objectStreamWithoutClosingUnderlyingStream_roundTripsAfterSync() {
        val dir = newTempDir()
        val file = File(dir, "objects.dat")
        val expected = Payload(7, "scene")
        // 与 ObjectStorage.save 相同：只 flush，不关闭底层流，由 AtomicFileWriter 负责 sync/close
        AtomicFileWriter.write(file) { out ->
            val objectOutputStream = ObjectOutputStream(out)
            objectOutputStream.writeObject(expected)
            objectOutputStream.flush()
        }
        val loaded = ObjectInputStream(file.inputStream()).use { it.readObject() as Payload }
        assertEquals(expected, loaded)
        assertTrue(tempFiles(dir).isEmpty())
    }

    @Test
    fun concurrentWritesToSameFileNeverProduceMixedContent() {
        val dir = newTempDir()
        val file = File(dir, "race.bin")
        val payloads = (0 until 4).map { id -> String(CharArray(16 * 1024) { ('A' + id) }) }
        AtomicFileWriter.writeBytes(file, payloads[0].toByteArray())
        val threads = 4
        val rounds = 25
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        try {
            val futures = (0 until threads).map { id ->
                pool.submit {
                    start.await(10, TimeUnit.SECONDS)
                    repeat(rounds) {
                        AtomicFileWriter.writeBytes(file, payloads[id].toByteArray())
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val actual = file.readText()
        assertEquals(payloads[0].length, actual.length)
        assertTrue("mixed or torn content detected", payloads.contains(actual))
        assertTrue("leftover temp files: " + tempFiles(dir), tempFiles(dir).isEmpty())
        assertEquals(listOf("race.bin"), dir.list()!!.toList())
    }
}
