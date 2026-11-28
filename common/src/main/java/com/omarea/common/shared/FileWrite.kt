package com.omarea.common.shared

import android.content.Context
import android.content.res.AssetManager
import android.os.Environment
import android.util.Log
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException

/**
 * 提供公共方法，向外置存储读写文件
 * Created by helloklf on 2016/8/27.
 */
object FileWrite {
    val SDCardDir: String = Environment.getExternalStorageDirectory().absolutePath

    fun writeFile(context: Context, file: String, hasExtName: Boolean): String? {
        val baseUrl = "${SDCardDir}/Android/data/${context.packageName}/"

        try {
            val inputStream = if (file.startsWith("file:///android_asset/")) {
                context.assets.open(file.substring("file:///android_asset/".length))
            } else {
                context.assets.open(file)
            }

            val dir = File(baseUrl)
            if (!dir.exists())
                dir.mkdirs()
            val filePath = baseUrl + if (hasExtName)
                file
            else
                file.substring(0, if (file.lastIndexOf(".") > 0) file.lastIndexOf(".") else file.length)

            inputStream.use { ins ->
                FileOutputStream(filePath).use { fileOutputStream ->
                    ins.copyTo(fileOutputStream, 20480)
                }
            }
            val writedFile = File(filePath)
            writedFile.setWritable(true)
            writedFile.setExecutable(true)
            writedFile.setReadable(true)
            return filePath
        } catch (e: FileNotFoundException) {
            e.printStackTrace()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        return null
    }

    fun getPrivateFileDir(context: Context): String {
        return context.filesDir.absolutePath + "/"
    }

    fun getPrivateFilePath(context: Context, outName: String): String {
        return getPrivateFileDir(context) + (if (outName.startsWith("/")) outName.substring(1, outName.length) else outName)
    }
    fun writePrivateFile(file: String, outName: String, context: Context): String? {
        return writePrivateFile(context.assets, file, outName, context);
    }

    fun writePrivateFile(assetManager: AssetManager, file: String, outName: String, context: Context): String? {
        try {
            val inputStream = if (file.startsWith("file:///android_asset/")) {
                assetManager.open(file.substring("file:///android_asset/".length))
            } else {
                assetManager.open(file)
            }

            val dir = File(getPrivateFileDir(context))
            if (!dir.exists())
                dir.mkdirs()
            val filePath = getPrivateFilePath(context, outName)
            val fileDir = File(filePath).parentFile
            if (!fileDir.exists())
                fileDir.mkdirs()

            inputStream.use { ins ->
                FileOutputStream(filePath).use { fileOutputStream ->
                    ins.copyTo(fileOutputStream, 20480)
                }
            }
            val writedFile = File(filePath)
            writedFile.setWritable(true)
            writedFile.setExecutable(true)
            writedFile.setReadable(true)
            return filePath
            //getApplicationContext().getClassLoader().getResourceAsStream("");
        } catch (e: IOException) {
            Log.e("writePrivateFile", "" + e.message)
            e.printStackTrace()
        }
        return null
    }

    fun writePrivateFile(bytes: ByteArray, outName: String, context: Context): Boolean {
        try {
            val dir = File(getPrivateFileDir(context))
            if (!dir.exists())
                dir.mkdirs()
            val filePath = getPrivateFilePath(context, outName)
            val fileDir = File(filePath).parentFile
            if (!fileDir.exists())
                fileDir.mkdirs()

            FileOutputStream(filePath).use { fileOutputStream ->
                fileOutputStream.write(bytes, 0, bytes.size)
            }
            File(filePath).setExecutable(true, false)
            //getApplicationContext().getClassLoader().getResourceAsStream("");
            val writedFile = File(filePath)
            writedFile.setWritable(true)
            writedFile.setExecutable(true)
            writedFile.setReadable(true)
            return true
        } catch (e: IOException) {
            e.printStackTrace()
            return false
        }
    }

    fun writePrivateShellFile(file: String, outName: String, context: Context): String? {
        val data = parseText(context, file)
        if (data.size > 0 && writePrivateFile(data, outName, context)) {
            return getPrivateFilePath(context, outName)
        }
        return null
    }

    //Dos转Unix，避免\r\n导致的脚本无法解析
    private fun parseText(context: Context, fileName: String): ByteArray {
        try {
            val assetManager = context.assets
            val datas = assetManager.open(fileName).use { it.readBytes() }
            val codes = String(datas, Charsets.UTF_8).replace("\r\n", "\n").replace("\r\t", "\t")
            return codes.toByteArray(Charsets.UTF_8)
        } catch (ex: Exception) {
            Log.e("script-parse", "" + ex.message)
            return ByteArray(0)
        }
    }
}
