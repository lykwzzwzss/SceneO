package com.omarea.scene_mode

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.omarea.Scene
import com.omarea.data.EventType
import com.omarea.data.GlobalStatus
import com.omarea.data.IEventReceiver
import com.omarea.store.SpfConfig
import com.omarea.vtools.R

/**
 * 常驻通知
 */
internal class AlwaysNotification(
        private var context: Context,
        notify: Boolean = false,
        override val isAsync: Boolean = false) : ModeSwitcher(), IEventReceiver {
    override fun eventFilter(eventType: EventType): Boolean {
        return eventType == EventType.SCENE_MODE_ACTION
    }

    // 渲染路径会同步查一次 daemon（socket 往返，缓存过期时还可能走 shell）。
    // 事件可能由主线程发布，直接在这里做会把主线程卡在 socket 上；
    // 合并到单线程后台执行，连发多次也只渲染一次。
    private val renderExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scene-notify-render").apply { isDaemon = true }
    }

    @Volatile
    private var renderPending: Boolean = false

    override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
        if (renderPending) return
        renderPending = true
        try {
            renderExecutor.execute {
                renderPending = false
                notify()
            }
        } catch (_: Exception) {
            renderPending = false
        }
    }

    override fun onSubscribe() {

    }

    override fun onUnsubscribe() {

    }

    /** 宿主服务退出时调用：本实例之后不再使用，把渲染线程收掉 */
    internal fun release() {
        try {
            renderExecutor.shutdown()
        } catch (_: Exception) {
        }
    }

    // 这三个字段会被不同线程读写：
    //   showNofity   —— setNotify() 任意线程写，notifyPowerModeChange() 读
    //   notification / notificationManager —— notifyPowerModeChange() 写，hideNotify() 读并置空
    // 原来是普通字段，存在可见性问题，且 notifyPowerModeChange() 里用 notificationManager!! 断言，
    // 一旦 hideNotify() 并发把它置空就会 NPE（被外层空 catch 吞掉，表现为通知莫名消失）。
    @Volatile
    private var showNofity: Boolean = false
    @Volatile
    private var suppressed: Boolean = false
    @Volatile
    private var channelCreated: Boolean = false
    @Volatile
    private var notification: Notification? = null
    @Volatile
    private var notificationManager: NotificationManager? = null
    @Volatile
    private var foregroundStarted: Boolean = false
    // 由宿主（KeepAliveService）在后台线程注入的 daemon 单源电池快照，
    // 避免在渲染路径里做 Root 查询；为 null 时回退到 App 自己的 BatteryManager。
    @Volatile
    private var daemonBattery: com.omarea.utils.KeepAliveManager.DaemonBattery? = null
    private val notifyLock = Any()
    private val appNameCache = java.util.concurrent.ConcurrentHashMap<String, CharSequence>()
    private var lastSignature: String? = null
    private var cachedClickPackage: String? = null
    private var cachedClickIntent: PendingIntent? = null
    private var globalSPF = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
    private val batteryManager: BatteryManager? = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager

    private fun getAppName(packageName: String): CharSequence? {
        appNameCache[packageName]?.let { return it }
        return try {
            val label = context.packageManager.getPackageInfo(packageName, 0).applicationInfo?.loadLabel(context.packageManager) ?: packageName
            appNameCache[packageName] = label
            label
        } catch (ex: Exception) {
            packageName
        }
    }

    private fun getBatteryIcon(capacity: Int): Int {
        if (capacity < 20)
            return R.drawable.b_0
        if (capacity < 30)
            return R.drawable.b_1
        if (capacity < 70)
            return R.drawable.b_2

        return R.drawable.b_3
    }

    internal fun setDaemonBattery(snapshot: com.omarea.utils.KeepAliveManager.DaemonBattery?) {
        daemonBattery = snapshot
    }

    //显示通知
    internal fun notify() {
        try {
            val currentMode = getCurrentPowerMode()
            val currentApp = getCurrentPowermodeApp().ifEmpty { "android" }
            notifyPowerModeChange(currentApp, currentMode)
        } catch (ex: Exception) {
            android.util.Log.w("SceneNotify", "update notification failed: " + ex.message)
        }
    }

    private fun notifyPowerModeChange(packageName: String, mode: String) {
        if (!showNofity || suppressed) {
            return
        }

        var batteryIcon = R.drawable.b_4
        var powerText = "--"
        var batteryTemp = ""
        val modeIcon = getModImage(mode)
        var capacity = GlobalStatus.batteryCapacity
        var currentMa = GlobalStatus.batteryCurrentNow
        var tempC = GlobalStatus.temperatureCurrent
        var charging = GlobalStatus.batteryStatus != BatteryManager.BATTERY_STATUS_DISCHARGING
        var voltageV = if (GlobalStatus.batteryVoltage > 0.5) GlobalStatus.batteryVoltage else 3.85

        try {
            val snapshot = daemonBattery
            if (snapshot != null) {
                // daemon 是单源采样者，这里只做渲染
                capacity = snapshot.capacity
                currentMa = snapshot.currentMilliamps
                tempC = snapshot.temperatureC
                charging = snapshot.charging
                if (snapshot.millivolts > 500) {
                    voltageV = snapshot.millivolts / 1000.0
                }
                GlobalStatus.batteryCurrentNow = currentMa
                if (capacity in 0..100) {
                    GlobalStatus.batteryCapacity = capacity
                }
                if (tempC > 0) {
                    GlobalStatus.setBatteryTemperature(tempC)
                }
            } else {
                val bm = batteryManager
                var measuredCurrent = GlobalStatus.batteryCurrentNow
                if (bm != null) {
                    val rawCur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                    if (rawCur != Long.MIN_VALUE && rawCur != Long.MAX_VALUE) {
                        val unit = globalSPF.getInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
                        val safeUnit = if (unit == 0) SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT else unit
                        measuredCurrent = rawCur / safeUnit
                        GlobalStatus.batteryCurrentNow = measuredCurrent
                    }
                    val cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                    if (cap in 0..100) {
                        GlobalStatus.batteryCapacity = cap
                    }
                }
                currentMa = measuredCurrent
                capacity = GlobalStatus.batteryCapacity
                tempC = GlobalStatus.temperatureCurrent
                voltageV = if (GlobalStatus.batteryVoltage > 0.5) GlobalStatus.batteryVoltage else 3.85
            }
            if (currentMa != Long.MIN_VALUE && currentMa != Long.MAX_VALUE) {
                val powerW = (currentMa * voltageV) / 1000.0
                powerText = if (kotlin.math.abs(powerW) < 0.05) {
                    "0.0W"
                } else {
                    java.lang.String.format(java.util.Locale.US, "%+.1fW", powerW)
                }
            }
            batteryTemp = "${tempC}°C"

            batteryIcon = if (charging) {
                R.drawable.b_4
            } else {
                getBatteryIcon(capacity)
            }
        } catch (ex: Exception) {
        }

        val isDark = Scene.isSystemDarkMode(context)
        val signature = "$packageName|$mode|$powerText|$capacity|$batteryTemp|$batteryIcon|$isDark"

        val modeColor = when (mode) {
            POWERSAVE -> 0xFF10B981.toInt()
            BALANCE -> 0xFF4F90F7.toInt()
            PERFORMANCE -> 0xFFF59E0B.toInt()
            FAST -> 0xFFEF4444.toInt()
            else -> 0xFF8E95A2.toInt()
        }

        synchronized(notifyLock) {
            if (!showNofity || suppressed) {
                return
            }
            if (signature == lastSignature && notification != null && (context !is Service || foregroundStarted)) {
                return
            }

            val remoteViews = this.getRemoteViews(isDark).apply {
                setTextViewText(R.id.notify_title, getAppName(packageName))
                setTextViewText(R.id.notify_text, getModName(mode))
                setTextColor(R.id.notify_text, modeColor)
                setTextViewText(R.id.notify_battery_title, powerText)
                setTextViewText(R.id.notify_battery_text, "$capacity% · $batteryTemp")
                setImageViewResource(R.id.notify_mode, modeIcon)
                setImageViewResource(R.id.notify_battery_icon, batteryIcon)
            }

            val clickIntent = if (cachedClickIntent != null && cachedClickPackage == packageName) {
                cachedClickIntent!!
            } else {
                PendingIntent.getBroadcast(
                        context,
                        0,
                        Intent(context, ReceiverSceneMode::class.java).putExtra("packageName", packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE).also {
                    cachedClickPackage = packageName
                    cachedClickIntent = it
                }
            }

            val icon = getModIcon(mode)
            val manager = context.getSystemService(Service.NOTIFICATION_SERVICE) as NotificationManager
            if (!channelCreated) {
                if (manager.getNotificationChannel("vtool-long-time") == null) {
                    manager.createNotificationChannel(NotificationChannel("vtool-long-time", "常驻通知", NotificationManager.IMPORTANCE_LOW))
                }
                channelCreated = true
            }
            val builder = NotificationCompat.Builder(context, "vtool-long-time")
            val built =
                    builder.setSmallIcon(icon)
                            .setContent(remoteViews)
                            .setWhen(System.currentTimeMillis())
                            .setAutoCancel(false)
                            .setOngoing(true)
                            //.setDefaults(Notification.DEFAULT_SOUND)
                            .setContentIntent(clickIntent)
                            .build()

            built.flags = Notification.FLAG_NO_CLEAR or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
            notificationManager = manager
            notification = built
            lastSignature = signature
            val hostService = context as? Service
            if (hostService != null && !foregroundStarted) {
                try {
                    hostService.startForeground(0x100, built)
                    foregroundStarted = true
                } catch (ex: Exception) {
                    android.util.Log.w("SceneNotify", "startForeground failed, fallback to notify: " + ex.message)
                    manager.notify(0x100, built)
                }
            } else {
                manager.notify(0x100, built)
            }
        }
    }

    private fun getRemoteViews(isDark: Boolean): RemoteViews {
        val layout = if (isDark) {
            R.layout.layout_notification_dark
        } else {
            R.layout.layout_notification
        }
        return RemoteViews(context.packageName, layout)
    }

    //隐藏通知
    internal fun hideNotify() {
        synchronized(notifyLock) {
            suppressed = true
            val hostService = context as? Service
            if (hostService != null && foregroundStarted) {
                try {
                    hostService.stopForeground(true)
                } catch (_: Exception) {
                }
                foregroundStarted = false
            }
            val manager = notificationManager
            if (notification != null || manager != null) {
                manager?.cancel(0x100)
                notification = null
                notificationManager = null
            }
            lastSignature = null
        }
    }

    internal fun resumeNotify() {
        synchronized(notifyLock) {
            suppressed = false
        }
        notify()
    }

    internal fun setNotify(show: Boolean) {
        synchronized(notifyLock) {
            this.showNofity = show
            if (show) {
                suppressed = false
            }
        }
        if (!show) {
            hideNotify()
        } else {
            notify()
        }
    }

    init {
        showNofity = notify
    }
}
