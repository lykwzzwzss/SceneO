package com.omarea.vtools.services

import android.app.ActivityManager
import android.app.IntentService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.omarea.common.shared.RawText
import com.omarea.common.shell.KeepShell
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.library.shell.BatteryUtils
import com.omarea.library.shell.PropsUtils
import com.omarea.library.shell.SwapUtils
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.scene_mode.SceneMode
import com.omarea.store.CpuConfigStorage
import com.omarea.store.SceneConfigStore
import com.omarea.store.SpfConfig
import com.omarea.utils.CommonCmds
import com.omarea.vtools.R

/**
 * Created by Hello on 2017/12/27.
 */

class BootService : IntentService("vtools-boot") {
    private lateinit var swapConfig: SharedPreferences
    private lateinit var globalConfig: SharedPreferences
    @Volatile private var bootSucceeded = false
    private lateinit var nm: NotificationManager

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("vtool-boot", getString(R.string.notice_channel_boot), NotificationManager.IMPORTANCE_LOW))
        startForeground(900, notification(getString(R.string.boot_script_running)))
    }

    override fun onHandleIntent(intent: Intent?) {
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "scene:BootService")
        wakeLock.acquire(10 * 60 * 1000L)
        try {
            swapConfig = getSharedPreferences(SpfConfig.SWAP_SPF, Context.MODE_PRIVATE)
            globalConfig = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
            val delay = if (globalConfig.getBoolean(SpfConfig.GLOBAL_SPF_START_DELAY, false)) 25_000L else 2_000L
            Thread.sleep(delay)
            // 守卫原意：本次开机已成功执行过就不要重复执行。
            // 原写法 getprop("vtools.boot").isNotEmpty() 有两个问题：
            //   1) 全仓没有任何 setprop 写入点，正常机型上该属性恒为空 → 守卫永远不生效；
            //   2) doCmdSync 失败时返回 "error"（非空）→ shell 异常时守卫反而误命中，
            //      整段开机配置被跳过，且 bootSucceeded 保持 false，表现为开机静默失败。
            // 改为只认真正的标记值 "1"。
            if (PropsUtils.getProp("vtools.boot") == "1") return

            EventBus.publish(EventType.BOOT_COMPLETED)
            autoBoot()
            bootSucceeded = true
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun autoBoot() {
        val keepShell = KeepShell()

        if (globalConfig.getBoolean(SpfConfig.GLOBAL_SPF_DISABLE_ENFORCE, false)) {
            keepShell.doCmdSync(CommonCmds.DisableSELinux)
        }

        val context = this.applicationContext
        val cpuConfigStorage = CpuConfigStorage(context!!)
        val cpuState = cpuConfigStorage.load()
        if (cpuState != null) {
            updateNotification(context.getString(R.string.boot_cpuset))
            cpuConfigStorage.applyCpuConfig(context, cpuConfigStorage.default())
        }

        val macChangeMode = globalConfig.getInt(SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE, 0)
        val mac = globalConfig.getString(SpfConfig.GLOBAL_SPF_MAC, "")
        if (!mac.isNullOrEmpty()) {
            when (macChangeMode) {
                SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE_1 -> {
                    updateNotification(getString(R.string.boot_modify_mac))
                    keepShell.doCmdSync("mac=\"$mac\"\n" + RawText.getRawText(context, R.raw.change_mac_1))
                }
                SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE_2 -> {
                    updateNotification(getString(R.string.boot_modify_mac))
                    keepShell.doCmdSync("mac=\"$mac\"\n" + RawText.getRawText(context, R.raw.change_mac_2))
                }
            }
        }

        //判断是否开启了充电加速和充电保护，如果开启了，自动启动后台服务
        val chargeConfig = getSharedPreferences(SpfConfig.CHARGE_SPF, Context.MODE_PRIVATE)
        if (chargeConfig.getBoolean(SpfConfig.CHARGE_SPF_QC_BOOSTER, false) || chargeConfig!!.getBoolean(SpfConfig.CHARGE_SPF_BP, false)) {
            updateNotification(getString(R.string.boot_charge_booster))
            BatteryUtils().setChargeInputLimit(chargeConfig.getInt(SpfConfig.CHARGE_SPF_QC_LIMIT, SpfConfig.CHARGE_SPF_QC_LIMIT_DEFAULT), this.applicationContext)
        }

        val globalPowercfg = globalConfig.getString(SpfConfig.GLOBAL_SPF_POWERCFG, "")
        if (!globalPowercfg.isNullOrEmpty()) {
            updateNotification(getString(R.string.boot_use_powercfg))

            val modeSwitcher = ModeSwitcher()
            if (modeSwitcher.modeConfigCompleted()) {
                modeSwitcher.executePowercfgMode(globalPowercfg, context.packageName)
            }
        }

        // 由 Scene 自启动控制虚拟内存与 VM 参数
        if (swapConfig.getBoolean(SpfConfig.SWAP_SPF_SWAP, false)) {
            enableSwap(keepShell, context)
        }

        if (swapConfig.getBoolean(SpfConfig.SWAP_SPF_ZRAM, false)) {
            val sizeVal = swapConfig.getInt(SpfConfig.SWAP_SPF_ZRAM_SIZE, 0)
            val algorithm = swapConfig.getString(SpfConfig.SWAP_SPF_ALGORITHM, "")

            updateNotification(getString(R.string.boot_resize_zram))
            SwapUtils(context).resizeZram(sizeVal, algorithm.orEmpty(), keepShell)?.let {
                android.util.Log.w("SceneBoot", it)
            }
        }

        val vmPreferences = mapOf(
            SwapUtils.VmParameter.SWAPPINESS to SpfConfig.SWAP_SPF_SWAPPINESS,
            SwapUtils.VmParameter.EXTRA_FREE to SpfConfig.SWAP_SPF_EXTRA_FREE_KBYTES,
            SwapUtils.VmParameter.WATERMARK_SCALE to SpfConfig.SWAP_SPF_WATERMARK_SCALE
        )
        for ((parameter, key) in vmPreferences) {
            if (swapConfig.contains(key) &&
                !SwapUtils.setVmParameter(parameter, swapConfig.getInt(key, 0), keepShell)) {
                android.util.Log.w("SceneBoot", "Unable to apply ${parameter.node}")
            }
        }

        updateNotification(getString(R.string.boot_freeze))
        val launchedFreezeApp = SceneMode.getCurrentInstance()?.getLaunchedFreezeApp()
        val suspendMode = globalConfig.getBoolean(SpfConfig.GLOBAL_SPF_FREEZE_SUSPEND, true)
        for (item in SceneConfigStore(context).freezeAppList) {
            if (launchedFreezeApp == null || !launchedFreezeApp.contains(item)) {
                if (suspendMode) {
                    SceneMode.suspendApp(item)
                } else {
                    SceneMode.freezeApp(item)
                }
            }
        }

        keepShell.tryExit()
    }

    private fun enableSwap(keepShell: KeepShell, context: Context) {
        updateNotification(getString(R.string.boot_swapon))
        val swapPriority = swapConfig.getInt(SpfConfig.SWAP_SPF_SWAP_PRIORITY, -2)
        val useLoop = swapConfig.getBoolean(SpfConfig.SWAP_SPF_SWAP_USE_LOOP, false)
        SwapUtils(context).swapOn(swapPriority, useLoop, keepShell)?.let {
            android.util.Log.w("SceneBoot", it)
        }
    }

    private fun notification(text: String): Notification = NotificationCompat.Builder(this, "vtool-boot")
        .setSmallIcon(R.drawable.ic_menu_digital)
        .setContentTitle(getString(R.string.notice_channel_boot))
        .setContentText(text)
        .build()

    private fun updateNotification(text: String) = nm.notify(900, notification(text))

    override fun onDestroy() {
        stopForeground(if (bootSucceeded) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        if (bootSucceeded) updateNotification(getString(R.string.boot_success))
        super.onDestroy()
    }
}
