package com.omarea.vtools.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.omarea.data.EventBus
import com.omarea.scene_mode.AlwaysNotification
import com.omarea.store.SpfConfig
import com.omarea.utils.KeepAliveManager
import com.omarea.vtools.R
import com.omarea.vtools.activities.ActivityMain
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * 保活前台服务，同时也是常驻通知的唯一宿主：
 * - 只在「保活模式开启 + 屏幕点亮」时启动；被系统杀掉后由 daemon 的亮屏拉活路径重新拉起；
 * - 常驻通知由 [AlwaysNotification] 渲染（通知 id 0x100），电量优先取 daemon 单源读数，
 *   引擎不可用（无 Root / 未运行 / 待提交）时自动回退到 App 自己的 BatteryManager；
 * - 刷新节拍：亮屏 2s（每次向 daemon 要一次即时 BATT 采样，一次 sysfs 读、socket 往返，
 *   不 fork、不 Root）；灭屏时**完全停止刷新**，靠屏幕广播在亮屏瞬间立即刷新 ——
 *   前台服务状态在 startForeground 时就已确定，灭屏刷新既不保活也不可见，纯属白唤醒；
 * - 启动瞬间先用朴素通知占住前台（0x101），避免 startForeground 超时；
 *   富通知成功接管后旧通知会被系统替换，不会出现两条。
 */
class KeepAliveService : Service() {
    companion object {
        private const val CHANNEL_ID = "vtool-long-time"
        private const val PLACEHOLDER_ID = 0x101
        private const val SCREEN_ON_REFRESH_MS = 2_000L

        @Volatile
        private var running = false

        fun start(context: Context): Boolean {
            val enabled = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, MODE_PRIVATE)
                .getBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE, false)
            val interactive = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
            if (!enabled || !interactive) return false
            return try {
                val intent = Intent(context, KeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun isForegroundRunning(): Boolean = running

        fun stopIfRunning(context: Context) {
            if (!running) return
            try {
                context.stopService(Intent(context, KeepAliveService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private var notifier: AlwaysNotification? = null
    private var executor: ScheduledExecutorService? = null
    private var screenReceiver: BroadcastReceiver? = null
    @Volatile
    private var refreshFuture: ScheduledFuture<*>? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val enabled = getSharedPreferences(SpfConfig.GLOBAL_SPF, MODE_PRIVATE)
            .getBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE, false)
        if (!enabled || !isInteractive()) {
            // 若由 startForegroundService 拉起，必须先履行 startForeground() 再停服，避免 RemoteServiceException
            if (notifier == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (ensurePlaceholder()) {
                    try {
                        stopForeground(true)
                    } catch (_: Throwable) {
                    }
                }
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (notifier == null) {
            running = ensurePlaceholder()
            if (!running) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            val renderer = AlwaysNotification(this, true)
            notifier = renderer
            EventBus.subscribe(renderer)
            executor = Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "scene-keepalive-notify").apply { isDaemon = true }
            }
            registerScreenReceiver()
            scheduleRefresh(0L)
        }
        return START_STICKY
    }

    private fun isInteractive(): Boolean =
        (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true

    /**
     * 灭屏停刷、亮屏立即刷。比每 5s 轮询「是否已亮屏」更准也更省：
     * 灭屏期间一个任务都不排队，屏幕广播一到就恢复 2s 节拍。
     */
    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> {
                        if (running) scheduleRefresh(0L)
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        // 已在排队的任务执行时会看到 !isInteractive 并自行停止排下一次
                    }
                }
            }
        }
        try {
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenReceiver = receiver
        } catch (error: Exception) {
            android.util.Log.w("SceneKeepAlive", "无法注册屏幕状态广播", error)
            // 兜底：收不到广播就退回 30s 自检，保证通知数值不会一直停在灭屏前
            scheduleRefresh(30_000L)
        }
    }

    private fun ensurePlaceholder(): Boolean {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "常驻通知", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openAppIntent = PendingIntent.getActivity(
            this,
            0x101,
            Intent(this, ActivityMain::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.p2)
            .setContentTitle(getString(R.string.app_name_short))
            .setContentText("后台保活服务运行中")
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(openAppIntent)
            .build()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    PLACEHOLDER_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(PLACEHOLDER_ID, notification)
            }
            true
        } catch (error: Throwable) {
            android.util.Log.w("SceneKeepAlive", "无法启动前台保活服务", error)
            false
        }
    }

    private fun scheduleRefresh(delayMs: Long) {
        val exec = executor ?: return
        if (exec.isShutdown) return
        try {
            // 只保留一条刷新链。灭屏瞬间可能还有一个已排队的任务没执行，
            // 快速亮屏再排一次就会变成两条循环并行，唤醒频率直接翻倍。
            refreshFuture?.cancel(false)
            refreshFuture = exec.schedule({ refreshAndReschedule() }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
        }
    }

    private fun refreshAndReschedule() {
        if (!running) return
        if (!isInteractive()) {
            // 灭屏：不再刷新；正常靠屏幕广播叫醒，广播注册失败时才退回 30s 自检
            if (screenReceiver == null) scheduleRefresh(30_000L)
            return
        }
        try {
            refreshNotification()
        } catch (_: Throwable) {
        }
        if (running && isInteractive()) {
            scheduleRefresh(SCREEN_ON_REFRESH_MS)
        }
    }

    /**
     * 亮屏时每次都要 daemon 的即时读数（BATT），保证 2s 真有新数据；
     * daemon 不可用时快照为 null，由 AlwaysNotification 回退到 BatteryManager。
     */
    private fun refreshNotification() {
        val renderer = notifier ?: return
        renderer.setDaemonBattery(KeepAliveManager.queryDaemonBattery())
        renderer.notify()
    }

    override fun onDestroy() {
        running = false
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Throwable) {
            }
        }
        screenReceiver = null
        refreshFuture?.cancel(false)
        refreshFuture = null
        try {
            executor?.shutdownNow()
        } catch (_: Throwable) {
        }
        executor = null
        notifier?.let {
            try {
                EventBus.unsubscribe(it)
                it.hideNotify()
                it.release()
            } catch (_: Throwable) {
            }
        }
        notifier = null
        try {
            stopForeground(true)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
