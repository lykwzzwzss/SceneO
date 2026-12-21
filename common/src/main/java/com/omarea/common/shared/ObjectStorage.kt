package com.omarea.common.shared

import android.content.Context
import android.widget.Toast
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.util.concurrent.ConcurrentHashMap

open class ObjectStorage<T : Serializable>(private val context: Context) {
    companion object {
        // 同一路径的读写删在进程内串行化；不同 ObjectStorage 实例操作同一文件也共用同一把锁
        private val fileLocks = ConcurrentHashMap<String, Any>()

        private fun lockFor(file: File): Any {
            val key = file.absolutePath
            val existing = fileLocks[key]
            if (existing != null) return existing
            val created = Any()
            return fileLocks.putIfAbsent(key, created) ?: created
        }
    }

    private val objectStorageDir = "objects/"
    protected fun getSaveDir(configFile: String): String {
        return FileWrite.getPrivateFilePath(context, objectStorageDir + configFile)
    }

    @Suppress("UNCHECKED_CAST")
    public open fun load(configFile: String): T? {
        val file = File(getSaveDir(configFile))
        synchronized(lockFor(file)) {
            if (!file.exists()) return null
            try {
                ObjectInputStream(file.inputStream()).use { input ->
                    return input.readObject() as T?
                }
            } catch (ex: Exception) {
                return null
            }
        }
    }

    public open fun save(obj: T?, configFile: String): Boolean {
        val file = File(getSaveDir(configFile))
        synchronized(lockFor(file)) {
            if (obj == null) {
                return try {
                    !file.exists() || file.delete()
                } catch (ex: Exception) {
                    false
                }
            }
            return try {
                // 临时文件写入并 fsync 后原子替换：写入/序列化失败不会破坏旧文件，也不会留下半个新文件
                AtomicFileWriter.write(file) { out ->
                    val objectOutputStream = ObjectOutputStream(out)
                    objectOutputStream.writeObject(obj)
                    objectOutputStream.flush()
                }
                true
            } catch (ex: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    com.omarea.common.ui.AppToast.show(context, "存储配置失败！", Toast.LENGTH_SHORT)
                }
                false
            }
        }
    }

    public open fun remove(configFile: String) {
        val file = File(getSaveDir(configFile))
        synchronized(lockFor(file)) {
            if (file.exists()) {
                file.delete()
            }
        }
    }

    public open fun exists(configFile: String): Boolean {
        val file = File(getSaveDir(configFile))
        synchronized(lockFor(file)) {
            return file.exists()
        }
    }
}
