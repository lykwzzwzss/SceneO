package com.omarea.vtools.services

import android.app.IntentService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.PowerManager.PARTIAL_WAKE_LOCK
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.omarea.Scene
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.KeepShell
import com.omarea.vtools.R
import java.nio.charset.Charset
import java.util.*

/**
 * 后台编译应用
 */
class CompileService : IntentService("vtools-compile") {
    companion object {
        var compiling = false
    }

    private var compileCanceled = false
    private var keepShell = KeepShell(true)
    private lateinit var nm: NotificationManager
    private var compile_method = "speed"
    private var channelCreated = false

    private fun getAllPackageNames(): ArrayList<String> {
        val packageManager: PackageManager = packageManager
        val packageInfos = packageManager.getInstalledApplications(0)
        val list = ArrayList<String>()/*在数组中存放数据*/
        for (i in packageInfos.indices) {
            list.add(packageInfos[i].packageName)
        }
        list.remove(packageName)
        // Google gms服务，每次编译都会重新编译，不知什么情况！
        list.remove("com.google.android.gms")
        return list
    }

    private fun updateNotification(title: String, text: String) {
        nm.createNotificationChannel(NotificationChannel("vtool-compile", "后台编译", NotificationManager.IMPORTANCE_LOW))
        nm.notify(990, NotificationCompat.Builder(this, "vtool-compile").setSmallIcon(R.drawable.process)
                .setContentTitle(title)
                .setContentText(text)
                .build())
    }

    private fun updateNotification(title: String, text: String, total: Int, current: Int, autoCancel: Boolean = true) {
        if (!channelCreated) {
            nm.createNotificationChannel(NotificationChannel("vtool-compile", "后台编译", NotificationManager.IMPORTANCE_LOW))
            channelCreated = true
        }
        val builder = NotificationCompat.Builder(this, "vtool-compile")

        nm.notify(990, builder
                .setSmallIcon(R.drawable.process)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(autoCancel)
                .setProgress(total, current, false)
                .build())
    }

    private lateinit var mPowerManager: PowerManager
    // 必须可空：重入检查在 acquire 之前，提前 return 时这把锁从未被创建，
    // 原来用 lateinit 会让 onDestroy() 里的 mWakeLock.isHeld 抛
    // UninitializedPropertyAccessException（异常路径直接把服务搞崩）。
    private var mWakeLock: PowerManager.WakeLock? = null
    override fun onHandleIntent(intent: Intent?) {
        mPowerManager = getSystemService(Context.POWER_SERVICE) as PowerManager;
        /*
            标记值                   CPU  屏幕  键盘
            PARTIAL_WAKE_LOCK       开启  关闭  关闭
            SCREEN_DIM_WAKE_LOCK    开启  变暗  关闭
            SCREEN_BRIGHT_WAKE_LOCK 开启  变亮  关闭
            FULL_WAKE_LOCK          开启  变亮  变亮
        */
        nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        // 重入检查必须在 acquire 之前：提前 return 时不会遗留一把 60 分钟的 wakelock
        if (compiling) {
            compileCanceled = true
            this.hideNotification()
            return
        }

        compiling = true
        val wakeLock = mPowerManager.newWakeLock(PARTIAL_WAKE_LOCK, "scene:CompileService");
        mWakeLock = wakeLock
        wakeLock.acquire(60 * 60 * 1000) // 默认限制60分钟

        // 整个编译流程必须保证收尾：任一条指令抛异常时，
        // 原先 compiling 会永久为 true（之后每次调用都在重入检查处短路），
        // 并且这把 60 分钟的 wakelock 只能等 onDestroy 才释放。
        try {
            runCompile(intent)
        } finally {
            compiling = false
            if (wakeLock.isHeld) {
                wakeLock.release()
            }
        }
    }

    private fun runCompile(intent: Intent?) {
        // compileCanceled 是实例字段，而 IntentService 实例在服务存活期内复用，
        // 原来只有"置 true"没有复位：一次取消之后，后续每次编译都会在第一轮直接 break，
        // 后台编译功能永久静默失效。这里在每次真正开始编译前复位。
        compileCanceled = false
        if (intent != null) {
            if (intent.action == getString(R.string.scene_speed_compile)) {
                compile_method = "speed"
            } else if (intent.action == getString(R.string.scene_speed_profile_compile)) {
                compile_method = "speed-profile"
            } else if (intent.action == getString(R.string.scene_everything_compile)) {
                compile_method = "everything"
            } else if (intent.action == getString(R.string.scene_reset_compile)) {
                compile_method = "reset"
            }
        }

        val packageNames = getAllPackageNames()
        val total = packageNames.size
        var current = 0
        if (compile_method == "reset") {
            val cmdBuilder = StringBuilder()
            for (packageName in packageNames) {
                if (!compileCanceled) {
                    updateNotification(getString(R.string.dex2oat_reset_running), packageName, total, current)
                    cmdBuilder.append("am broadcast -n com.omarea.vtools/com.omarea.vtools.ReceiverCompileState --ei current $current --ei total $total --es packageName $packageName\n")
                    cmdBuilder.append("cmd package compile --reset ${packageName}\n")
                    current++
                } else {
                    break
                }
            }
            cmdBuilder.append("am broadcast -n com.omarea.vtools/com.omarea.vtools.ReceiverCompileState --ei current $total --ei total $total --es packageName OK\n")
            val cache = "/dex2oat/reset.sh"
            if (FileWrite.writePrivateFile(cmdBuilder.toString().toByteArray(Charset.defaultCharset()), cache, this.applicationContext)) {
                val shellFile = FileWrite.getPrivateFilePath(this.applicationContext, cache)
                keepShell.doCmdSync("sh " + shellFile + " >/dev/null 2>&1 &")
            }
            keepShell.tryExit()
            // 这里原来用 compileCanceled = true 来让 hideNotification() 走"取消通知"分支，
            // 副作用是把这个取消标记泄漏给下一次编译。改为直接取消通知，语义更准确。
            nm.cancel(990)
            Scene.Companion.toast("重置过程中手机会有点卡，请耐心等待~", Toast.LENGTH_LONG)
        } else {
            for (packageName in packageNames) {
                if (!compileCanceled) {
                    updateNotification(getString(R.string.dex2oat_compiling) + "[" + compile_method + "]", "[$current/$total]$packageName", total, current)
                    keepShell.doCmdSync("cmd package compile -m ${compile_method} ${packageName}")
                    current++
                } else {
                    break
                }
            }
        }
        this.hideNotification()
        keepShell.tryExit()
    }

    private fun hideNotification() {
        if (compileCanceled) {
            nm.cancel(990)
        } else {
            updateNotification("complete!", getString(R.string.dex2oat_completed), 100, 100, true)
        }
        // System.exit(0)
    }

    override fun onDestroy() {
        this.hideNotification()
        mWakeLock?.let {
            if (it.isHeld) {
                it.release()
            }
        }
        super.onDestroy()
    }
}
