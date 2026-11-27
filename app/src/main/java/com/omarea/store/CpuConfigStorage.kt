package com.omarea.store

import android.content.Context
import com.omarea.common.shared.ObjectStorage
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.ShellExecutor
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.model.CpuStatus
import java.io.File

/**
 * 存储和读取CPU配置，在开机自启动时用于修改CPU频率和调度
 * Created by Hello on 2018/08/04.
 */
class CpuConfigStorage(private val context: Context) : ObjectStorage<CpuStatus>(context) {
    private val defaultFile = "cpuconfig.dat"
    fun default(): String {
        return defaultFile
    }

    fun load(configFile: String? = null): CpuStatus? {
        return super.load(if (configFile == null) defaultFile else configFile)
    }

    fun saveCpuConfig(status: CpuStatus?, configFile: String? = null): Boolean {
        val name = if (configFile == null) defaultFile else configFile
        removeCache(name)
        return super.save(status, name)
    }

    // 应用CPU配置参数
    fun applyCpuConfig(context: Context, configFile: String? = null) {
        val name = if (configFile == null) defaultFile else configFile
        val cache = prepareScript(name) ?: return
        KeepShellPublic.doCmdSync("sh \"$cache\"")
    }

    internal fun applyModeConfig(name: String): Boolean {
        val status = load(name) ?: return false
        val cache = prepareScript(name, status) ?: return false
        val completed = ShellExecutor.runBoundedRootCommand("sh \"$cache\"")
        return completed && CpuFrequencyUtils().matchesConfiguredCpuLimits(status)
    }

    private fun prepareScript(name: String, savedStatus: CpuStatus? = null): String? {
        val cacheName = getCacheName(name)
        if (!File(cacheName).exists()) {
            val status = savedStatus ?: load(name) ?: return null
            val commands = CpuFrequencyUtils().buildShell(status).joinToString("\n")
            if (commands.isBlank()) return null
            saveCache(commands, name)
        }
        return cacheName
    }

    private fun removeCache(name: String) {
        remove("$name.sh")
        remove("$name.cpufreq-v2.sh")
    }

    private fun getCacheName(name: String): String {
        return getSaveDir("$name.cpufreq-v2.sh")
    }

    private fun saveCache(shellContent: String, name: String) {
        val cacheConfig = getCacheName(name)
        val file = File(cacheConfig)
        file.writeText(shellContent, Charsets.UTF_8)
        file.setWritable(true)
        file.setExecutable(true, false)
        file.setReadable(true)
    }
}
