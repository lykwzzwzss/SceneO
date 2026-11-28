package com.omarea.vtools.popup

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.TextView
import android.widget.Toast
import com.omarea.Scene
import com.omarea.data.GlobalStatus
import com.omarea.library.shell.*
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import java.util.*

public class FloatMonitorMini(rawContext: Context) {
    private val mContext: Context = if (rawContext is AccessibilityService) rawContext else rawContext.applicationContext
    private var startMonitorTime = 0L
    private var cpuLoadUtils = CpuLoadUtils()
    private var cpuFrequencyUtils = CpuFrequencyUtils()

    private val globalSPF = mContext.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)

    /**
     * 显示弹出框
     * @param context
     */
    fun showPopupWindow(): Boolean {
        if (show!!) {
            return true
        }
        startMonitorTime = System.currentTimeMillis()
        if (batteryManager == null) {
            batteryManager = mContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        }

        if (!(mContext is AccessibilityService)) {
            if (!com.omarea.library.permissions.GeneralPermissions(mContext).ensureOverlayPermission()) {
                com.omarea.Scene.toast(mContext.getString(R.string.permission_float), Toast.LENGTH_LONG)
                return false
            }
        }

        mWindowManager = mContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val view = setUpView(mContext)

        val params = LayoutParams()
        val monitorStorage = mContext.getSharedPreferences("float_monitor2_storage", Context.MODE_PRIVATE)

        // 优先使用辅助服务叠加层（如果是辅助服务Context）
        params.type = if (mContext is AccessibilityService) {
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        params.format = PixelFormat.TRANSLUCENT

        params.width = LayoutParams.WRAP_CONTENT
        params.height = LayoutParams.WRAP_CONTENT

        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.x = monitorStorage.getInt("x", 0)
        params.y = monitorStorage.getInt("y", 0)

        params.flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_FULLSCREEN

        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        val navHeight = 0
        if (navHeight > 0) {
            val display = mWindowManager!!.getDefaultDisplay()
            val p = Point()
            display.getRealSize(p)
            params.y = -navHeight
            params.x = 0
        }
        try {
            mWindowManager!!.addView(view, params)
            mView = view
            show = true

            startTimer()
            return true
        } catch (ex: Exception) {
            Scene.toast("FloatMonitorMini Error\n" + ex.message)
            return false
        }
    }

    private fun stopTimer() {
        if (timer != null) {
            timer!!.cancel()
            timer = null
        }
    }

    private var view: View? = null
    private var cpuLoadTextView: TextView? = null
    private var gpuLoadTextView: TextView? = null
    private var gpuPanel: View? = null
    private var temperaturePanel: View? = null
    private var temperatureText: TextView? = null
    private var fpsText: TextView? = null

    private var activityManager: ActivityManager? = null
    private var myHandler = Handler(Looper.getMainLooper())
    private val info = ActivityManager.MemoryInfo()
    private var coreCount = -1
    private var clusters = ArrayList<Array<String>>()

    private val fpsUtils = FpsUtils()
    private var batteryManager: BatteryManager? = null

    private var pollingPhase = 0

    private fun updateInfo() {
        pollingPhase += 1
        pollingPhase %= 4

        if (coreCount < 1) {
            coreCount = cpuFrequencyUtils.coreCount
            clusters = cpuFrequencyUtils.clusterInfo
        }
        val gpuLoad = GpuUtils.getGpuLoad()

        activityManager!!.getMemoryInfo(info)

        var cpuLoad = cpuLoadUtils.cpuLoadSum
        // 尝试获得大核心的最高负载
        val loads = cpuLoadUtils.cpuLoad
        // 一般BigLittle架构的处理器，后面几个核心都是大核，游戏主要依赖大核性能。而小核负载一般来源于后台进程，因此不需要分析小核负载
        val centerIndex = coreCount / 2
        var bigCoreLoadMax = 0.0
        if (centerIndex >= 2) {
            try {
                for (i in centerIndex until coreCount) {
                    // 用 ?: 而不是 !!：核心离线/热插拔时该索引可能根本没有采样值
                    val coreLoad = loads[i] ?: -1.0
                    if (coreLoad > bigCoreLoadMax) {
                        bigCoreLoadMax = coreLoad
                    }
                }
                // 如果某个大核负载超过70%，则将CPU负载显示为此大核的负载
                // 因为迷你监视器更主要的作用是分析CPU负载对游戏性能的影响
                // 通常单核满载会直接导致游戏卡顿，因此单核高负载时，优先显示单核负载而非多核平均负载
                // 以便使用者知晓，此时CPU压力过高可能导致卡顿
                if (bigCoreLoadMax > 70 && bigCoreLoadMax > cpuLoad) {
                    cpuLoad = bigCoreLoadMax
                }
            } catch (ex: java.lang.Exception) {
                Log.e("", "" + ex.message)
            }
        }

        if (cpuLoad < 0) {
            cpuLoad = 0.toDouble()
        }

        val fps = fpsUtils.currentFps
        var batState: String? = null

        if (pollingPhase != 0) {
            // 电池电流
            val now = batteryManager?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            val unit = globalSPF.getInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
            val nowMA = if (now != null && unit != 0) {
                (now / unit)
            } else {
                null
            }
            nowMA?.run {
                if (this > -20000 && this < 20000) {
                    batState = "" + (if (this > 0) ("+" + this) else this) + "mA"
                }
            }
        }
        if (batState == null) {
            batState = GlobalStatus.updateBatteryTemperature().toString() + "°C"
        }

        myHandler.post {
            cpuLoadTextView?.text = cpuLoad.toInt().toString() + "%"
            if (gpuLoad > -1) {
                gpuLoadTextView?.text = gpuLoad.toString() + "%"
            } else {
                gpuLoadTextView?.text = "--"
            }

            temperatureText!!.setText(batState!!)
            if (fps != null) {
                fpsText?.text = fps.toString()
            }
        }
    }

    private fun startTimer() {
        stopTimer()
        timer = Timer()
        timer!!.schedule(object : TimerTask() {
            override fun run() {
                updateInfo()
            }
        }, 0, 1500)
    }

    /**
     * 隐藏弹出框
     */
    fun hidePopupWindow() {
        stopTimer()
        if (show!! && null != mView) {
            try {
                mWindowManager?.removeViewImmediate(mView)
            } catch (ex: Exception) {}
            mView = null
        }
        show = false
    }

    @SuppressLint("ApplySharedPref", "ClickableViewAccessibility")
    private fun setUpView(context: Context): View {
        view = LayoutInflater.from(context).inflate(R.layout.fw_monitor_mini, null)
        gpuPanel = view!!.findViewById(R.id.fw_gpu)
        temperaturePanel = view!!.findViewById(R.id.fw_battery)

        cpuLoadTextView = view!!.findViewById(R.id.fw_cpu_load)
        gpuLoadTextView = view!!.findViewById(R.id.fw_gpu_load)
        temperatureText = view!!.findViewById(R.id.fw_battery_temp)
        fpsText = view!!.findViewById(R.id.fw_fps)

        activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        return view!!
    }

    companion object {
        private var mWindowManager: WindowManager? = null
        public var show: Boolean? = false

        @SuppressLint("StaticFieldLeak")
        private var mView: View? = null
        private var timer: Timer? = null
    }
}