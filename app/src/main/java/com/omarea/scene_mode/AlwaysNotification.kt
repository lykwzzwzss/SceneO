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

    override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
        notify()
    }

    override fun onSubscribe() {

    }

    override fun onUnsubscribe() {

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

    //显示通知
    internal fun notify() {
        try {
            var currentMode = getCurrentPowerMode()
            if (currentMode.length == 0) {
                currentMode = ""
            }

            var currentApp = getCurrentPowermodeApp()
            if (currentApp.isEmpty()) {
                currentApp = "android"

                notifyPowerModeChange(currentApp, currentMode)
            } else {
                notifyPowerModeChange(currentApp, currentMode)
            }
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

        try {
            val bm = batteryManager
            var currentMa = GlobalStatus.batteryCurrentNow
            if (bm != null) {
                val rawCur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                if (rawCur != Long.MIN_VALUE && rawCur != Long.MAX_VALUE) {
                    val unit = globalSPF.getInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
                    val safeUnit = if (unit == 0) SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT else unit
                    currentMa = rawCur / safeUnit
                    GlobalStatus.batteryCurrentNow = currentMa
                }
                val cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                if (cap in 0..100) {
                    GlobalStatus.batteryCapacity = cap
                }
            }
            val voltageV = if (GlobalStatus.batteryVoltage > 0.5) GlobalStatus.batteryVoltage else 3.85
            if (currentMa != Long.MIN_VALUE && currentMa != Long.MAX_VALUE) {
                val powerW = (currentMa * voltageV) / 1000.0
                powerText = if (kotlin.math.abs(powerW) < 0.05) {
                    "0.0W"
                } else {
                    java.lang.String.format(java.util.Locale.US, "%+.1fW", powerW)
                }
            }
            batteryTemp = "${GlobalStatus.temperatureCurrent}°C"

            batteryIcon = if (GlobalStatus.batteryStatus == BatteryManager.BATTERY_STATUS_DISCHARGING) {
                getBatteryIcon(GlobalStatus.batteryCapacity)
            } else {
                R.drawable.b_4
            }
        } catch (ex: Exception) {
        }

        val isDark = Scene.isSystemDarkMode(context)
        val signature = "$packageName|$mode|$powerText|${GlobalStatus.batteryCapacity}|$batteryTemp|$batteryIcon|$isDark"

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
            if (signature == lastSignature && notification != null) {
                return
            }

            val remoteViews = this.getRemoteViews(isDark).apply {
                setTextViewText(R.id.notify_title, getAppName(packageName))
                setTextViewText(R.id.notify_text, getModName(mode))
                setTextColor(R.id.notify_text, modeColor)
                setTextViewText(R.id.notify_battery_title, powerText)
                setTextViewText(R.id.notify_battery_text, "${GlobalStatus.batteryCapacity}% · $batteryTemp")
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
                            .setAutoCancel(true)
                            .setOngoing(false)
                            //.setDefaults(Notification.DEFAULT_SOUND)
                            .setContentIntent(clickIntent)
                            .build()

            built.flags = Notification.FLAG_NO_CLEAR or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
            notificationManager = manager
            notification = built
            lastSignature = signature
            manager.notify(0x100, built)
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
