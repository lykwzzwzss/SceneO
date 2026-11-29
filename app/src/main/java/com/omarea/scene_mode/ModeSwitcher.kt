package com.omarea.scene_mode

import android.content.Context
import android.os.SystemClock
import com.omarea.Scene
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile
import com.omarea.common.shell.ShellExecutor
import com.omarea.library.shell.PropsUtils
import com.omarea.store.CpuConfigStorage
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import org.json.JSONObject

/**
 * Created by Hello on 2018/06/03.
 */

open class ModeSwitcher {
    companion object {
        const val SOURCE_UNKNOWN = "UNKNOWN"
        const val SOURCE_SCENE_CUSTOM = "SOURCE_SCENE_CUSTOM"
        const val SOURCE_OUTSIDE = "SOURCE_OUTSIDE"
        const val SOURCE_NONE = "SOURCE_NONE"
        private var inited = false
        // 配置提供文件
        private var configProvider: String = ""

        fun uperfModuleExists(): Boolean {
            val active = RootFile.fileExists("/data/adb/modules/uperf/module.prop") &&
                    !RootFile.fileExists("/data/adb/modules/uperf/remove")
            val pending = RootFile.fileExists("/data/adb/modules_update/uperf/module.prop") &&
                    !RootFile.fileExists("/data/adb/modules_update/uperf/remove")
            return active || pending
        }

        /**
         * 外部模块声明的入口脚本路径。模块安装时会把 /data/powercfg.json 写到设备上，
         * 其中 entry 字段就是它生成的入口脚本；应用不再硬编码该路径。
         */
        @Volatile
        private var cachedOutsideEntry: String? = null
        @Volatile
        private var cachedOutsideEntryAt: Long = 0L

        fun outsideEntryPath(): String {
            val now = System.currentTimeMillis()
            cachedOutsideEntry?.let {
                if (now - cachedOutsideEntryAt < OUTSIDE_ENTRY_TTL_MS) return it
            }
            val raw = KeepShellPublic.doCmdSync("cat /data/powercfg.json 2>/dev/null").trim()
            val declared = Regex("\"entry\"\\s*:\\s*\"([^\"]+)\"").find(raw)?.groupValues?.get(1)
            val resolved = if (declared != null && declared.startsWith("/") &&
                !declared.contains("..") && RootFile.fileNotEmpty(declared)
            ) {
                declared
            } else {
                OUTSIDE_POWER_CFG_PATH
            }
            cachedOutsideEntry = resolved
            cachedOutsideEntryAt = now
            return resolved
        }

        fun getCurrentSource(): String {
            if (CpuConfigInstaller().outsideConfigInstalled() || uperfModuleExists()) {
                return SOURCE_OUTSIDE
            }
            val config = Scene.context
                    .getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
                    .getString(SpfConfig.GLOBAL_SPF_PROFILE_SOURCE, SOURCE_UNKNOWN)
            if (config == SOURCE_SCENE_CUSTOM) {
                return config!!
            }
            return SOURCE_NONE
        }

        fun detectOutsideSourceName(): String {
            val jsonText = KeepShellPublic.doCmdSync("cat /data/powercfg.json 2>/dev/null").trim()
            val moduleProp = KeepShellPublic.doCmdSync(
                    "cat /data/adb/modules/uperf/module.prop /data/adb/modules_update/uperf/module.prop 2>/dev/null"
            ).trim()
            val hasAsopt = RootFile.fileExists("/data/adb/modules/asoul_affinity_opt/module.prop") ||
                    RootFile.fileExists("/data/adb/modules_update/asoul_affinity_opt/module.prop")
            val hasBridge = CpuConfigInstaller().outsideConfigInstalled()
            val isDisabled = RootFile.fileExists("/data/adb/modules/uperf/disable") ||
                    RootFile.fileExists("/data/adb/modules_update/uperf/disable")
            val combined = "$jsonText\n$moduleProp"

            if (combined.contains("Game Turbo", ignoreCase = true) ||
                combined.contains("吟惋兮") ||
                combined.contains("yinwanxi", ignoreCase = true) ||
                combined.contains("ASOPT_VERSIONCODE")
            ) {
                val tags = mutableListOf<String>()
                if (hasAsopt) tags.add("ASOPT")
                if (isDisabled) tags.add("已禁用") else if (!hasBridge) tags.add("待重启")
                val suffix = if (tags.isEmpty()) "" else " · " + tags.joinToString(" · ")
                return "Uperf GT$suffix"
            }
            if (combined.contains("yc9559", ignoreCase = true) ||
                combined.contains("Matt Yang", ignoreCase = true) ||
                moduleProp.contains("id=uperf")
            ) {
                val status = if (isDisabled) " · 已禁用" else if (!hasBridge) " · 待重启" else ""
                return "Uperf$status"
            }
            if (jsonText.startsWith("{")) {
                try {
                    val name = JSONObject(jsonText).optString("name", "").trim()
                    if (name.isNotEmpty()) {
                        return name
                    }
                } catch (_: Exception) {
                }
            }
            return "外部模块 / 脚本"
        }

        fun getCurrentSourceName(source: String = getCurrentSource()): String {
            return (when (source) {
                "SOURCE_OUTSIDE" -> {
                    detectOutsideSourceName()
                }
                "SOURCE_SCENE_CUSTOM" -> {
                    "自定义"
                }
                "SOURCE_NONE" -> {
                    "未配置"
                }
                else -> {
                    "未知"
                }
            })
        }

        // 是否已经完成内置配置文件的自动更新（如果使用的是Scene自带的配置，每次切换调度前，先安装配置）
    
        const val OUTSIDE_POWER_CFG_PATH = "/data/powercfg.sh"
        const val OUTSIDE_POWER_CFG_BASE = "/data/powercfg-base.sh"
        // 模块可能在运行中被装/卸/换版本，入口路径缓存不能永久有效
        private const val OUTSIDE_ENTRY_TTL_MS = 10_000L

        internal var POWERSAVE = "powersave"
        internal var PERFORMANCE = "performance"
        internal var FAST = "fast"
        internal var BALANCE = "balance"
        internal var IGONED = "igoned"
        internal var DEFAULT = BALANCE
        private var INIT = "init"

        internal fun getModName(mode: String): String {
            when (mode) {
                POWERSAVE -> return "省电模式"
                PERFORMANCE -> return "性能模式"
                FAST -> return "极速模式"
                BALANCE -> return "均衡模式"
                IGONED -> return "保持状态"
                "" -> return "全局默认"
                else -> return "未知模式"
            }
        }

        @Volatile private var currentPowercfg: String = ""
        private val modeLock = Any()
        private val packageNamePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        private var currentPowercfgApp: String = ""

        public fun getCurrentPowerMode(): String {
            val status = com.omarea.utils.KeepAliveManager.getCachedDaemonStatus(Scene.context)
            if (status.running && !status.staged && status.currentMode.isNotEmpty()) {
                return status.currentMode
            }
            if (!currentPowercfg.isEmpty()) {
                return currentPowercfg
            }
            return PropsUtils.getProp("vtools.powercfg")
        }

        public fun getCurrentPowermodeApp(): String {
            val status = com.omarea.utils.KeepAliveManager.getCachedDaemonStatus(Scene.context)
            if (status.running && !status.staged && status.topApp.isNotEmpty()) {
                return status.topApp
            }
            if (!currentPowercfgApp.isEmpty()) {
                return currentPowercfgApp
            }
            return PropsUtils.getProp("vtools.powercfg_app")
        }
    }

    internal fun getModIcon(mode: String): Int {
        when (mode) {
            POWERSAVE -> return R.drawable.p1
            BALANCE -> return R.drawable.p2
            PERFORMANCE -> return R.drawable.p3
            FAST -> return R.drawable.p4
            else -> return R.drawable.p3
        }
    }

    internal fun getModImage(mode: String): Int {
        return when (mode) {
            POWERSAVE -> R.drawable.ic_notify_mode_powersave
            BALANCE -> R.drawable.ic_notify_mode_balance
            PERFORMANCE -> R.drawable.ic_notify_mode_performance
            FAST -> R.drawable.ic_notify_mode_fast
            else -> R.drawable.ic_notify_mode_balance
        }
    }

    internal fun setCurrent(powerCfg: String, app: String): ModeSwitcher {
        setCurrentPowercfg(powerCfg)
        setCurrentPowercfgApp(app)
        return this
    }

    internal fun setCurrentPowercfg(powerCfg: String): ModeSwitcher {
        currentPowercfg = powerCfg
        PropsUtils.setPorp("vtools.powercfg", powerCfg)
        return this
    }

    internal fun setCurrentPowercfgApp(app: String): ModeSwitcher {
        currentPowercfgApp = app
        PropsUtils.setPorp("vtools.powercfg_app", app)
        return this
    }

    private fun keepShellExec(cmd: String): Boolean {
        return ShellExecutor.runBoundedRootCommand(cmd)
    }

    internal fun initPowerCfg(): ModeSwitcher = synchronized(modeLock) {
        initProvider()
        if (inited) setCurrentPowercfg("")
        this
    }

    private fun initProvider() {
        val installer = CpuConfigInstaller()
        if (installer.outsideConfigInstalled()) {
            configProvider = outsideEntryPath()
            installer.configCodeVerify()
        } else {
            // 不再有内置脚本兜底：没有外部模块就没有可执行的调度源
            configProvider = ""
        }
        inited = configProvider.isNotEmpty()
    }

    /** 模式切换的三态结果：不能把「还在重试」说成失败，也不能说成已生效 */
    enum class ApplyOutcome { APPLIED, RETRYING, FAILED }

    /** seq 是 daemon 分配的请求号，RETRYING 时调用方用它继续跟踪最终结果 */
    data class ApplyResult(val outcome: ApplyOutcome, val seq: Long = 0L)

    internal fun executePowercfgMode(mode: String, app: String): ModeSwitcher {
        applyPowercfgMode(mode, app)
        return this
    }

    internal fun applyPowercfgMode(mode: String, app: String): ApplyResult = synchronized(modeLock) {
        if (mode != POWERSAVE && mode != BALANCE && mode != PERFORMANCE && mode != FAST && mode != IGONED) {
            return@synchronized ApplyResult(ApplyOutcome.FAILED)
        }
        if (app.isNotEmpty() && !packageNamePattern.matches(app)) {
            return@synchronized ApplyResult(ApplyOutcome.FAILED)
        }
        val target = if (app == Scene.thisPackageName) "" else app
        val result = com.omarea.utils.KeepAliveManager.setManualMode(Scene.context, mode, target)
        val outcome = when (result.outcome) {
            com.omarea.utils.KeepAliveManager.CommandOutcome.EXECUTED -> ApplyOutcome.APPLIED
            com.omarea.utils.KeepAliveManager.CommandOutcome.RETRYING -> ApplyOutcome.RETRYING
            else -> ApplyOutcome.FAILED
        }
        if (outcome == ApplyOutcome.FAILED) return@synchronized ApplyResult(outcome, result.seq)
        // 重试中的 detail 是当前模式而不是目标模式，不能拿它覆盖当前值
        currentPowercfg = if (outcome == ApplyOutcome.APPLIED) result.detail.ifEmpty { mode } else mode
        currentPowercfgApp = target
        ApplyResult(outcome, result.seq)
    }

    // 是否已经完成指定模式的自定义
    public fun modeReplaced(mode: String): Boolean {
        return CpuConfigStorage(Scene.context).exists(mode)
    }

    internal fun hasCustomModes(): Boolean {
        val storage = CpuConfigStorage(Scene.context)
        return listOf(POWERSAVE, BALANCE, PERFORMANCE, FAST).any { storage.exists(it) }
    }

    // 是否已完成四个模式的配置
    public fun modeConfigCompleted(): Boolean {
        if (CpuConfigInstaller().outsideConfigInstalled()) {
            return true
        }
        if (getCurrentSource() == SOURCE_SCENE_CUSTOM) {
            return allModeReplaced()
        }
        return false
    }

    // 是否已经完成所有模式的自定义
    public fun allModeReplaced(): Boolean {
        val storage = CpuConfigStorage(Scene.context)

        return storage.exists(POWERSAVE) &&
                storage.exists(BALANCE) &&
                storage.exists(PERFORMANCE) &&
                storage.exists(FAST)
    }

    public fun clearInitedState() {
        inited = false
    }
}
