package com.omarea.krscript.config

import android.content.Context
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile
import com.omarea.krscript.FileOwner
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream

class PathAnalysis(private var context: Context, private var parentDir: String = "") {
    private val ASSETS_FILE = "file:///android_asset/"

    // 解析路径时自动获得
    private var currentAbsPath: String = ""

    fun getCurrentAbsPath(): String {
        return currentAbsPath
    }

    fun parsePath(filePath: String): InputStream? {
        try {
            if (filePath.startsWith(ASSETS_FILE)) {
                currentAbsPath = filePath
                return context.assets.open(filePath.substring(ASSETS_FILE.length))
            } else {
                return getFileByPath(filePath)
            }
        } catch (ex: Exception) {
            return null
        }
    }

    // TODO:处理 ../ 、 ./
    private fun pathConcat(parent: String, target: String): String {
        val isAssets = parent.startsWith(ASSETS_FILE)
        val parentDir = if (isAssets) parent.substring(ASSETS_FILE.length) else parent
        val parentSlices = ArrayList(parentDir.split("/"))
        if (target.startsWith("../") && parentSlices.size > 0) {
            val targetSlices = ArrayList(target.split("/"))
            while (true) {
                val step = targetSlices.firstOrNull()
                if (step != null && step == ".." && parentSlices.size > 0) {
                    parentSlices.removeAt(parentSlices.size - 1)
                    targetSlices.removeAt(0)
                } else {
                    break
                }
            }
            return pathConcat((if (isAssets) ASSETS_FILE  else "" )+ parentSlices.joinToString("/"), targetSlices.joinToString("/"))
        }

        return (if (isAssets) ASSETS_FILE  else "" )+ ( when {
            !(parentDir.isEmpty() || parentDir.endsWith("/")) -> parentDir + "/"
            else -> parentDir
        } + (if (target.startsWith("./")) target.substring(2) else target))
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    private fun useRootOpenFile(filePath: String): InputStream? {
        if (RootFile.fileExists(filePath)) {
            val dir = File(FileWrite.getPrivateFilePath(context, "kr-script"))
            if (!dir.exists()) {
                dir.mkdirs()
            }

            val cacheFile = try {
                File.createTempFile("outside_", ".cache", dir)
            } catch (ex: Exception) {
                return null
            }
            val cachePath = cacheFile.absolutePath
            val fileOwner = FileOwner(context).fileOwner
            val qFilePath = shellQuote(filePath)
            val qCachePath = shellQuote(cachePath)
            val qOwner = shellQuote("$fileOwner:$fileOwner")
            // createTempFile 已创建空文件，必须显式检查 cp 是否成功，否则会把空文件当成配置内容读取
            val result = KeepShellPublic.doCmdSync(
                    "if cp -f $qFilePath $qCachePath; then\n" +
                            "chown $qOwner $qCachePath\n" +
                            "chmod 600 $qCachePath\n" +
                            "echo 1\n" +
                            "fi\n")
            if (result.trim() == "1" && cacheFile.exists() && cacheFile.canRead()) {
                // 调用方关闭流时删除临时缓存，避免每次以 root 读取配置都在 kr-script/ 留下永久的 outside_*.cache
                return object : FilterInputStream(cacheFile.inputStream()) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            cacheFile.delete()
                        }
                    }
                }
            }
            cacheFile.delete()
        }
        return null
    }

    // 在assets里查找文件
    private fun findAssetsResource(filePath: String): InputStream? {
        // 解析成绝对路径
        val relativePath = pathConcat(parentDir, filePath)
        try {
            try {
                // 首先在assets里查找相对路径
                val simplePath = relativePath.substring(ASSETS_FILE.length)
                context.assets.open(simplePath).run {
                    currentAbsPath = relativePath
                    return this
                }
            } catch (ex: java.lang.Exception) {
                // 然后再尝试再assets里查找绝对路径
                context.assets.open(filePath).run {
                    currentAbsPath = ASSETS_FILE + filePath
                    return this
                }
            }
        } catch (ex: java.lang.Exception) {
            return null
        }
    }

    // 在磁盘上查找文件
    private fun findDiskResource(filePath: String): InputStream? {
        if (parentDir.isNotEmpty()) {
            // 解析成绝对路径
            val relativePath = pathConcat(parentDir, filePath)
            // 尝试使用普通权限读取文件
            File(relativePath).run {
                if (exists() && canRead()) {
                    currentAbsPath = absolutePath
                    return inputStream()
                }
            }
            useRootOpenFile(relativePath)?.run {
                return this
            }
        }

        // 路径相对于当前配置文件没找到文件的话，继续查找相对于数据文件根目录的文件
        val privatePath = File( pathConcat(FileWrite.getPrivateFileDir(context), filePath)).absolutePath
        File(privatePath).run {
            if (exists() && canRead()) {
                currentAbsPath = absolutePath
                return inputStream()
            }
        }
        useRootOpenFile(privatePath)?.run {
            return this
        }

        return null
    }

    private fun getFileByPath(filePath: String): InputStream? {
        try {
            if (filePath.startsWith("/")) {
                currentAbsPath = filePath
                val javaFileInfo = File(filePath)
                if (javaFileInfo.exists() && javaFileInfo.canRead()) {
                    return javaFileInfo.inputStream()
                } else {
                    return useRootOpenFile(filePath)
                }
            } else {
                // 如果当前配置文件来源于 assets，则查找依赖资源时也只去assets查找
                if (parentDir.isNotEmpty() && parentDir.startsWith(ASSETS_FILE)) {
                    return findAssetsResource(filePath)
                } else {
                    return findDiskResource(filePath)
                }
            }
        } catch (ex: java.lang.Exception) {
            ex.printStackTrace()
        }
        return null
    }
}
