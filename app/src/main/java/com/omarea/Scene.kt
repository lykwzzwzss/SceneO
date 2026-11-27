package com.omarea

import android.app.Activity
import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.ShellExecutor
import com.omarea.data.EventBus
import com.omarea.data.customer.ChargeCurve
import com.omarea.data.customer.PowerUtilizationCurve
import com.omarea.data.customer.ScreenOffCleanup
import com.omarea.data.publisher.BatteryState
import com.omarea.data.publisher.ScreenState
import com.omarea.permissions.Busybox
import com.omarea.permissions.CheckRootStatus
import com.omarea.scene_mode.TimingTaskManager
import com.omarea.scene_mode.TriggerIEventMonitor
import com.omarea.store.SpfConfig
import com.omarea.utils.CrashHandler
import com.omarea.vtools.R

class Scene : Application() {
    companion object {
        private val handler = Handler(Looper.getMainLooper())
        public lateinit var context: Application
        public lateinit var thisPackageName: String
        private var nightMode = false
        private var config: SharedPreferences? = null
        public val globalConfig:SharedPreferences
            get () {
                if (config == null) {
                    config = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
                }
                return config!!
            }

        public val isNightMode: Boolean
            get() {
                return nightMode
            }

        public fun getBoolean(key: String, defaultValue: Boolean): Boolean {
            return globalConfig.getBoolean(key, defaultValue)
        }

        public fun setBoolean(key: String, value: Boolean) {
            globalConfig.edit().putBoolean(key, value).apply()
        }

        public fun getString(key: String, defaultValue: String): String? {
            return globalConfig.getString(key, defaultValue)
        }

        private var lastToast: Toast? = null
        private var currentActivityRef: WeakReference<Activity>? = null
        private var overlayToastRef: WeakReference<View>? = null
        private var hideOverlayRunnable: Runnable? = null

        private fun showOverlayToast(message: String, time: Int): Boolean {
            val activity = currentActivityRef?.get() ?: return false
            if (activity.isFinishing || activity.isDestroyed) return false
            val decor = activity.window?.decorView as? ViewGroup ?: return false

            removeOverlayToastNow()

            val toastView = LayoutInflater.from(activity).inflate(R.layout.layout_scene_toast, decor, false)
            toastView.findViewById<TextView>(R.id.toast_message).text = message
            toastView.alpha = 0f
            toastView.translationY = 18f
            decor.addView(toastView)
            overlayToastRef = WeakReference(toastView)

            toastView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180)
                .start()

            val delay = if (time == Toast.LENGTH_LONG) 3200L else 1800L
            val runnable = Runnable {
                toastView.animate()
                    .alpha(0f)
                    .translationY(12f)
                    .setDuration(160)
                    .withEndAction {
                        (toastView.parent as? ViewGroup)?.removeView(toastView)
                        if (overlayToastRef?.get() === toastView) {
                            overlayToastRef = null
                        }
                    }
                    .start()
            }
            hideOverlayRunnable = runnable
            handler.postDelayed(runnable, delay)
            return true
        }

        private fun removeOverlayToastNow() {
            hideOverlayRunnable?.let { handler.removeCallbacks(it) }
            hideOverlayRunnable = null
            overlayToastRef?.get()?.let { old ->
                old.animate().cancel()
                (old.parent as? ViewGroup)?.removeView(old)
            }
            overlayToastRef = null
        }

        public fun toast(message: String, time: Int) {
            handler.post {
                if (!showOverlayToast(message, time)) {
                    lastToast?.cancel()
                    lastToast = Toast.makeText(context, message, time).apply { show() }
                }
            }
        }

        public fun toast(message: String) {
            toast(message, Toast.LENGTH_SHORT)
        }

        public fun toast(message: Int, time: Int) {
            handler.post {
                val msg = context.getString(message)
                if (!showOverlayToast(msg, time)) {
                    lastToast?.cancel()
                    lastToast = Toast.makeText(context, message, time).apply { show() }
                }
            }
        }

        public fun post(runnable: Runnable) {
            handler.post(runnable)
        }

        public fun postDelayed(runnable: Runnable, delayMillis: Long) {
            handler.postDelayed(runnable, delayMillis)
        }
    }

    // 锁屏状态监听
    private lateinit var screenState: ScreenState

    private var lastThemeId = R.style.AppTheme
    private fun setAppTheme(theme: Int) {
        if (lastThemeId != theme) {
            setTheme(theme)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        /*
        try {
            val theme = (if ((newConfig.uiMode and Configuration.UI_MODE_NIGHT_YES) != 0) {
                R.style.AppThemeNight
            } else {
                R.style.AppTheme
            })
            setAppTheme(theme)
        } catch (ex: Exception) {
        }
        */
        nightMode = ((newConfig.uiMode and Configuration.UI_MODE_NIGHT_YES) != 0)
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                currentActivityRef = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                if (currentActivityRef?.get() === activity) {
                    removeOverlayToastNow()
                    currentActivityRef = null
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    override fun attachBaseContext(base: Context?) {
        super.attachBaseContext(base)
        context = this
        CrashHandler().init(this)

        /*
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        if (uiModeManager.nightMode == UiModeManager.MODE_NIGHT_YES) {
            setAppTheme(R.style.AppThemeNight)
        }
        */
        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        if (uiModeManager.nightMode == UiModeManager.MODE_NIGHT_YES) {
            nightMode = true
        }
        thisPackageName = this.packageName

        // 安装busybox
        if (!Busybox.systemBusyboxInstalled()) {
            ShellExecutor.setExtraEnvPath(
                FileWrite.getPrivateFilePath(this, getString(R.string.toolkit_install_path))
            )
        }

        // 锁屏状态检测
        screenState = ScreenState(this)
        screenState.autoRegister()

        // 电池状态检测
        BatteryState(context).registerReceiver()

        // 定时任务
        TimingTaskManager(this).updateAlarmManager()

        // 事件任务
        EventBus.subscribe(TriggerIEventMonitor(this))

        // 充电曲线
        EventBus.subscribe(ChargeCurve(this))
        // 耗电曲线
        EventBus.subscribe(PowerUtilizationCurve(this))

        // 息屏自动关闭悬浮窗
        EventBus.subscribe(ScreenOffCleanup(context))

        // 如果上次打开应用成功获得root，触发一下root权限申请
        if (getBoolean("root", false)) {
            CheckRootStatus.checkRootAsync()
        }
    }
}
