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
        const val SOURCE_SCENE_ACTIVE = "SOURCE_SCENE_ACTIVE"
        const val SOURCE_SCENE_CONSERVATIVE = "SOURCE_SCENE_CONSERVATIVE"
        const val SOURCE_SCENE_CUSTOM = "SOURCE_SCENE_CUSTOM"
        const val SOURCE_SCENE_IMPORT = "SOURCE_SCENE_IMPORT"
        const val SOURCE_SCENE_ONLINE = "SOURCE_SCENE_ONLINE"
        const val SOURCE_OUTSIDE = "SOURCE_OUTSIDE"
        const val SOURCE_NONE = "SOURCE_NONE"
        // 安装在 数据目录的配置文件
        const val PROVIDER_INSIDE = "PROVIDER_INSIDE"
        // 安装在 /data目录的配置文件
        const val PROVIDER_OUTSIDE = "PROVIDER_OUTSIDE"
        const val PROVIDER_NONE = "PROVIDER_NONE"

        private var inited = false
        // 最后使用的配置提供者
        var lastInitProvider = PROVIDER_NONE
        // 配置提供文件
        private var configProvider: String = ""

        fun uperfModuleExists(): Boolean {
            val active = RootFile.fileExists("/data/adb/modules/uperf/module.prop") &&
                    !RootFile.fileExists("/data/adb/modules/uperf/remove")
            val pending = RootFile.fileExists("/data/adb/modules_update/uperf/module.prop") &&
                    !RootFile.fileExists("/data/adb/modules_update/uperf/remove")
            return active || pending
        }

        fun getCurrentSource(): String {
            if (CpuConfigInstaller().outsideConfigInstalled() || uperfModuleExists()) {
                return SOURCE_OUTSIDE
            }
            val config = Scene.context
                    .getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
                    .getString(SpfConfig.GLOBAL_SPF_PROFILE_SOURCE, SOURCE_UNKNOWN)
            if (config == SOURCE_SCENE_CUSTOM || CpuConfigInstaller().insideConfigInstalled()) {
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
                if (hasAsopt) tags.add("含ASOPT")
                if (isDisabled) tags.add("已禁用") else if (!hasBridge) tags.add("待重启")
                val suffix = if (tags.isEmpty()) "" else " · " + tags.joinToString(" · ")
                return "Uperf Game Turbo (吟惋兮$suffix)"
            }
            if (combined.contains("yc9559", ignoreCase = true) ||
                combined.contains("Matt Yang", ignoreCase = true) ||
                moduleProp.contains("id=uperf")
            ) {
                val status = if (isDisabled) " · 已禁用" else if (!hasBridge) " · 待重启" else ""
                return "Uperf (yc9559$status)"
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
                "SOURCE_SCENE_CONSERVATIVE" -> {
                    "Uperf (yc9559)"
                }
                "SOURCE_SCENE_ACTIVE" -> {
                    "Uperf Game Turbo (吟惋兮)"
                }
                "SOURCE_SCENE_CUSTOM" -> {
                    "自定义"
                }
                "SOURCE_SCENE_IMPORT" -> {
                    "文件导入"
                }
                "SOURCE_SCENE_ONLINE" -> {
                    "在线下载"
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
        private var innerConfigUpdated = false

        const val OUTSIDE_POWER_CFG_PATH = "/data/powercfg.sh"
        const val OUTSIDE_POWER_CFG_BASE = "/data/powercfg-base.sh"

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
            if (!currentPowercfg.isEmpty()) {
                return currentPowercfg
            }
            return PropsUtils.getProp("vtools.powercfg")
        }

        public fun getCurrentPowermodeApp(): String {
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
            configProvider = OUTSIDE_POWER_CFG_PATH
            installer.configCodeVerify()
            lastInitProvider = PROVIDER_OUTSIDE
        } else {
            if (!innerConfigUpdated) {
                installer.applyConfigNewVersion(Scene.context)
                innerConfigUpdated = true
            }
            lastInitProvider = PROVIDER_INSIDE
            configProvider = FileWrite.getPrivateFilePath(Scene.context, "powercfg.sh")
        }
        inited = configProvider.isNotEmpty()
        if (inited && lastInitProvider != PROVIDER_OUTSIDE) {
            keepShellExec("sh \"$configProvider\" $INIT > /dev/null 2>&1")
        }
    }

    private fun executeMode(mode: String, packageName: String): Boolean {
        if (mode == IGONED) return true

        val source = getCurrentSource()
        val applied = if (source == SOURCE_SCENE_CUSTOM) {
            CpuConfigStorage(Scene.context).applyModeConfig(mode)
        } else {
            val provider = if (source == SOURCE_OUTSIDE) PROVIDER_OUTSIDE else PROVIDER_INSIDE
            if (!inited || lastInitProvider != provider) initProvider()
            if (!inited || configProvider.isEmpty()) return false

            val dynamic = Scene.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DEFAULT)
            val strictMode = Scene.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_STRICT, false)
            val topApp = if (dynamic && strictMode) packageName else ""
            val task = if (provider == PROVIDER_INSIDE && dynamic && strictMode) {
                " 'task${SystemClock.elapsedRealtime()}'"
            } else {
                ""
            }
            keepShellExec("export top_app='$topApp'\nsh \"$configProvider\" '$mode'$task > /dev/null 2>&1")
        }
        if (applied) setCurrentPowercfg(mode)
        return applied
    }

    internal fun executePowercfgMode(mode: String, app: String): ModeSwitcher {
        applyPowercfgMode(mode, app)
        return this
    }

    internal fun applyPowercfgMode(mode: String, app: String): Boolean = synchronized(modeLock) {
        if (mode != POWERSAVE && mode != BALANCE && mode != PERFORMANCE && mode != FAST && mode != IGONED) {
            return@synchronized false
        }
        if (app.isNotEmpty() && !packageNamePattern.matches(app)) return@synchronized false
        val target = if (app == Scene.thisPackageName) "" else app
        if (!executeMode(mode, target)) return@synchronized false
        setCurrentPowercfgApp(target)
        true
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
        } else {
            val source = getCurrentSource()
            when (source) {
                SOURCE_SCENE_CUSTOM -> {
                    return allModeReplaced()
                }
                SOURCE_SCENE_ACTIVE,
                SOURCE_SCENE_CONSERVATIVE,
                SOURCE_SCENE_IMPORT,
                SOURCE_SCENE_ONLINE -> {
                    return CpuConfigInstaller().insideConfigInstalled()
                }
            }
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
