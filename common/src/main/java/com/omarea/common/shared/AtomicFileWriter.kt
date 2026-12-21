package com.omarea.common.shared

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap

/**
 * 原子文件写入：同目录唯一临时文件 -> 写入并 fsync -> 原子 rename 覆盖目标。
 * 任一步骤失败都会删除临时文件，目标文件保持修改前的完整内容。
 */
object AtomicFileWriter {
    // 同一目标路径的写在进程内串行：并发写同一文件时不会在 rename 阶段互相争抢（Windows 上会抛 AccessDeniedException），
    // 也保证最终内容是某一次完整写入的结果。跨进程仍依赖唯一临时文件 + 原子 rename。
    private val fileLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(file: File): Any {
        val key = file.absolutePath
        val existing = fileLocks[key]
        if (existing != null) return existing
        val created = Any()
        return fileLocks.putIfAbsent(key, created) ?: created
    }

    @JvmStatic
    @Throws(IOException::class)
    fun write(file: File, writer: (FileOutputStream) -> Unit) {
        val target = file.absoluteFile
        synchronized(lockFor(target)) {
            writeLocked(target, writer)
        }
    }

    @Throws(IOException::class)
    private fun writeLocked(target: File, writer: (FileOutputStream) -> Unit) {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Cannot create parent directory: $parent")
        }
        // createTempFile 在同目录生成唯一文件名，并发写同一目标时互不覆盖临时文件
        val temp = File.createTempFile(".atomic-", ".tmp", parent)
        var moved = false
        try {
            FileOutputStream(temp).use { out ->
                writer(out)
                out.flush()
                out.fd.sync()
            }
            moveReplace(temp, target)
            moved = true
            // 目录 fsync 为尽力而为：部分文件系统/平台不允许以只读方式打开目录
            syncDirectory(parent)
        } finally {
            if (!moved) {
                try {
                    temp.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeBytes(file: File, bytes: ByteArray) {
        write(file) { out -> out.write(bytes) }
    }

    @Throws(IOException::class)
    private fun moveReplace(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            // 极少数文件系统不支持 ATOMIC_MOVE，退化为同文件系统 rename（仍为整体替换）
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun syncDirectory(dir: File?) {
        if (dir == null) return
        try {
            FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: Exception) {
        }
    }
}
