package com.omarea.vtools.popup

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt
import com.omarea.common.shell.KeepShellPublic
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.data.GlobalStatus
import com.omarea.data.IEventReceiver
import com.omarea.library.shell.CpuFrequencyUtils
import com.omarea.library.shell.CpuLoadUtils
import com.omarea.library.shell.FpsUtils
import com.omarea.library.shell.GpuUtils
import com.omarea.library.shell.LayerFpsCollector
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.store.FpsWatchStore
import com.omarea.vtools.R
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import java.util.*

public class FloatFpsWatch(rawContext: Context) {
    private val mContext: Context = if (rawContext is AccessibilityService) rawContext else rawContext.applicationContext
    private var startMonitorTime = 0L
    private val fpsWatchStore = FpsWatchStore(mContext)
    private var sessionId = 0L
    private var sessionStartTime = 0L
    private var sessionApp: String? = null
    private var sessionTickCount = 0
    @Volatile
    private var sessionUperfStatus: String = ""
    @Volatile
    private var sessionAsoptStatus: String = ""

    /**
     * dp转换成px
     */
    private fun dp2px(context: Context, dpValue: Float): Int {
        val scale = context.resources.displayMetrics.density
        return (dpValue * scale + 0.5f).toInt()
    }

    /**
     * 显示弹出框
     * @param context
     */
    fun showPopupWindow(): Boolean {
        if (show!!) {
            return true
        }
        startMonitorTime = System.currentTimeMillis()

        if (!(mContext is AccessibilityService)) {
            if (!com.omarea.library.permissions.GeneralPermissions(mContext).ensureOverlayPermission()) {
                com.omarea.Scene.toast(mContext.getString(R.string.permission_float), Toast.LENGTH_LONG)
                return false
            }
        }

        mWindowManager = mContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        mView = setUpView(mContext)

        val params = LayoutParams()

        // 优先使用辅助服务叠加层（如果是辅助服务Context）
        params.type = if (mContext is AccessibilityService) {
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        params.format = PixelFormat.TRANSLUCENT

        params.width = LayoutParams.WRAP_CONTENT
        params.height = LayoutParams.WRAP_CONTENT

        params.gravity = Gravity.TOP or Gravity.START
        val screenSize = getScreenSize()
        val prefs = mContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val defaultX = (screenSize.x - dp2px(mContext, 56f)).coerceAtLeast(0)
        val defaultY = dp2px(mContext, 55f)
        params.x = prefs.getInt(KEY_POS_X, defaultX).coerceIn(0, (screenSize.x - dp2px(mContext, 40f)).coerceAtLeast(0))
        params.y = prefs.getInt(KEY_POS_Y, defaultY).coerceIn(0, (screenSize.y - dp2px(mContext, 24f)).coerceAtLeast(0))

        params.flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_FULLSCREEN

        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        mLayoutParams = params
        try {
            mWindowManager!!.addView(mView, params)
            show = true
            activeInstance = this
        } catch (ex: Exception) {
            show = false
            mView = null
            mLayoutParams = null
            com.omarea.Scene.toast(mContext.getString(R.string.permission_float), Toast.LENGTH_LONG)
            return false
        }
        mView?.post {
            val view = mView ?: return@post
            val lp = mLayoutParams ?: return@post
            val size = getScreenSize()
            val clampedX = lp.x.coerceIn(0, (size.x - view.width).coerceAtLeast(0))
            val clampedY = lp.y.coerceIn(0, (size.y - view.height).coerceAtLeast(0))
            if (clampedX != lp.x || clampedY != lp.y) {
                lp.x = clampedX
                lp.y = clampedY
                mWindowManager?.updateViewLayout(view, lp)
            }
        }

        startTimer()
        EventBus.subscribe(appWatch)
        Thread {
            coreCount = CpuFrequencyUtils().coreCount
            clusters = CpuFrequencyUtils().clusterInfo
        }.start()

        return true
    }

    private val appWatch = object : IEventReceiver{
        override fun eventFilter(eventType: EventType): Boolean {
            return (eventType == EventType.APP_SWITCH || eventType == EventType.SCREEN_OFF || eventType == EventType.SCREEN_ON)
        }

        override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
            if (sessionId > 0) {
                if ((eventType == EventType.SCREEN_OFF || eventType == EventType.SCREEN_ON) || (GlobalStatus.lastPackageName != sessionApp)) {
                    val saved = finishRecordingSession()
                    myHandler.post {
                        val reason = if (eventType == EventType.SCREEN_OFF) {
                            "屏幕显示状态变化"
                        } else {
                            "前台应用发生变化"
                        }
                        val tip = if (saved) {
                            "$reason，帧率录制结束"
                        } else {
                            "$reason，录制不足5秒未保存"
                        }
                        com.omarea.common.ui.AppToast.show(mContext, tip, Toast.LENGTH_SHORT)
                        updateRecordingState(false)
                    }
                }
            }
        }

        override val isAsync: Boolean
            get() = false

        override fun onSubscribe() {

        }

        override fun onUnsubscribe() {

        }
    }

    private fun stopTimer() {
        if (timer != null) {
            timer!!.cancel()
            timer = null
        }
    }

    private var view: View? = null
    private var fpsText: TextView? = null
    private var mLayoutParams: LayoutParams? = null

    private var myHandler = Handler(Looper.getMainLooper())

    private val fpsKeepShell = KeepShellPublic.getInstance("fps-recorder", true)
    private val fpsUtils = FpsUtils(fpsKeepShell)
    private val layerFpsCollector = LayerFpsCollector(fpsKeepShell)
    private val cpu = CpuLoadUtils()
    private val cpuFrequencyUtils = CpuFrequencyUtils()
    private val batteryManager by lazy { mContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager }
    private var coreCount = -1
    private var clusters = ArrayList<Array<String>>()

    private fun readBatteryPowerMw(): Double {
        return try {
            val bm = batteryManager ?: return -1.0
            val currentRaw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            if (currentRaw == Int.MIN_VALUE || currentRaw == 0) return -1.0
            val currentMa = if (abs(currentRaw) > 15000) abs(currentRaw) / 1000.0 else abs(currentRaw).toDouble()
            val batteryIntent = mContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val voltageRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3850) ?: 3850
            val voltageMv = if (voltageRaw in 1..99) voltageRaw * 1000 else if (voltageRaw <= 0) 3850 else voltageRaw
            currentMa * voltageMv / 1000.0
        } catch (_: Exception) {
            -1.0
        }
    }

    private fun readBigCoreFreqMhz(): Int {
        return try {
            if (clusters.isEmpty()) return -1
            val bigCoreIdx = clusters.lastOrNull()?.firstOrNull()
            if (!bigCoreIdx.isNullOrEmpty()) {
                val directFile = java.io.File("/sys/devices/system/cpu/cpu$bigCoreIdx/cpufreq/scaling_cur_freq")
                if (directFile.canRead()) {
                    val directVal = directFile.readText().trim().toIntOrNull()
                    if (directVal != null && directVal > 0) {
                        return if (directVal > 10000) directVal / 1000 else directVal
                    }
                }
            }
            val raw = cpuFrequencyUtils.getCurrentFrequency(clusters.size - 1)?.trim()?.toIntOrNull() ?: return -1
            if (raw > 10000) raw / 1000 else raw
        } catch (_: Exception) {
            -1
        }
    }

    private fun readGpuFreqMhz(): Int {
        return try {
            val raw = GpuUtils.getGpuFreq()?.trim()?.toIntOrNull() ?: return -1
            if (raw > 5000) raw / 1000 else raw
        } catch (_: Exception) {
            -1
        }
    }

    private fun detectSchedulerStatusAsync(targetSessionId: Long, targetPkg: String?) {
        Thread {
            val shell = KeepShellPublic.secondaryKeepShell
            val uperfMsg = try {
                val uperfState = shell.doCmdSync(
                    "if [ -d /data/adb/modules/uperf ]; then " +
                        "if [ -f /data/adb/modules/uperf/disable ] || [ -f /data/adb/modules/uperf/remove ]; then echo DISABLED; " +
                        "elif [ -n \"\$(pidof uperf 2>/dev/null)\" ]; then " +
                            "mode=\$(cat /sdcard/Android/yc/uperf/cur_powermode.txt 2>/dev/null || cat /data/adb/modules/uperf/cur_powermode.txt 2>/dev/null); " +
                            "echo \"RUNNING|\$mode\"; " +
                        "else echo STOPPED; fi; " +
                    "else echo NONE; fi"
                ).trim()
                when {
                    uperfState.startsWith("RUNNING|") -> {
                        val mode = uperfState.substringAfter("|").trim()
                        if (mode.isNotEmpty()) "已接管（当前模式：$mode）" else "已接管（运行中）"
                    }
                    uperfState == "DISABLED" -> "未运行（模块已被禁用）"
                    uperfState == "STOPPED" -> "未运行（后台进程未启动）"
                    uperfState == "NONE" -> "未安装（系统原生调度）"
                    else -> "未检测到（系统原生调度）"
                }
            } catch (_: Exception) {
                "检测失败"
            }

            val asoptMsg = try {
                val pkgArg = (targetPkg ?: "").replace(Regex("[^a-zA-Z0-9._]"), "")
                val asoptState = shell.doCmdSync(
                    "if [ -d /data/adb/modules/asoul_affinity_opt ]; then " +
                        "if [ -f /data/adb/modules/asoul_affinity_opt/disable ] || [ -f /data/adb/modules/asoul_affinity_opt/remove ]; then echo DISABLED; " +
                        "else " +
                            "alive=\$(ps -ef 2>/dev/null | grep -E 'asoul|asopt' | grep -v grep | head -n 1); " +
                            "pid=''; " +
                            "if [ -n \"$pkgArg\" ]; then pid=\$(pidof $pkgArg 2>/dev/null | awk '{print \$1}'); fi; " +
                            "aff=''; " +
                            "if [ -n \"\$pid\" ]; then aff=\$(grep -h 'Cpus_allowed_list:' /proc/\$pid/task/*/status 2>/dev/null | sed 's/Cpus_allowed_list:[[:space:]]*//' | sort -u | tr '\\n' ','); fi; " +
                            "echo \"OK|\${alive:+1}|\$aff\"; " +
                        "fi; " +
                    "else echo NONE; fi"
                ).trim()
                when {
                    asoptState.startsWith("OK|") -> {
                        val parts = asoptState.split("|")
                        val alive = parts.getOrNull(1) == "1"
                        val affList = parts.getOrNull(2)?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                        val fullMask = "0-${(coreCount - 1).coerceAtLeast(1)}"
                        val hasBoundThreads = affList.any { it != fullMask && it.isNotEmpty() }
                        when {
                            hasBoundThreads -> "已生效（线程已绑定指定核心）"
                            alive -> "运行中（当前应用未命中绑核）"
                            else -> "已安装（未检测到后台守护）"
                        }
                    }
                    asoptState == "DISABLED" -> "未运行（模块已被禁用）"
                    asoptState == "NONE" -> "未安装"
                    else -> "未检测到"
                }
            } catch (_: Exception) {
                "检测失败"
            }

            if (sessionId == targetSessionId) {
                sessionUperfStatus = uperfMsg
                sessionAsoptStatus = asoptMsg
            }
            fpsWatchStore.updateSessionSummary(targetSessionId, System.currentTimeMillis(), uperfMsg, asoptMsg)
        }.start()
    }

    private fun updateInfo() {
        val currentSessionId = sessionId
        var safeFps: Float
        var isIdleFlag = -1
        var jankCount = 0

        if (currentSessionId > 0) {
            val layerSample = layerFpsCollector.sample(sessionApp ?: GlobalStatus.lastPackageName)
            if (layerSample.valid) {
                safeFps = layerSample.fps.coerceAtLeast(0f)
                isIdleFlag = if (layerSample.isIdle) 1 else 0
                jankCount = layerSample.jankCount
            } else {
                safeFps = fpsUtils.fps.coerceAtLeast(0f)
            }
        } else {
            safeFps = fpsUtils.fps.coerceAtLeast(0f)
        }
        if (currentSessionId > 0) {
            val gpuLoad = GpuUtils.getGpuLoad()
            if (coreCount < 1) {
                coreCount = CpuFrequencyUtils().coreCount
                clusters = CpuFrequencyUtils().clusterInfo
            }
            // 尝试获得大核心的最高负载
            // 不能写 getValue(-1)：Map.getValue 键缺失是抛 NoSuchElementException 而非返回 null，
            // 后面的 ?: 是死代码。updateInfo() 外层没有 try，一次 /proc/stat 读失败
            // 就会让异常从 TimerTask.run() 冒到 CrashHandler（默认 killall 自杀）。
            val loads = cpu.cpuLoad
            var cpuLoad = loads[-1] ?: -1.0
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

            sessionTickCount++
            // 录制第 10 秒补采一次 ASOPT 绑核状态，避免游戏启动初期渲染线程尚未创建导致误报未命中
            if (sessionTickCount == 10 && !sessionAsoptStatus.contains("已生效")) {
                detectSchedulerStatusAsync(currentSessionId, sessionApp ?: GlobalStatus.lastPackageName)
            }
            val powerMw = readBatteryPowerMw()
            val cpuFreqMhz = readBigCoreFreqMhz()
            val gpuFreqMhz = readGpuFreqMhz()
            fpsWatchStore.addHistory(
                currentSessionId,
                safeFps,
                cpuLoad,
                gpuLoad.toDouble(),
                GlobalStatus.batteryCapacity,
                GlobalStatus.temperatureCurrent,
                ModeSwitcher.DEFAULT,
                powerMw,
                cpuFreqMhz,
                gpuFreqMhz,
                isIdleFlag,
                jankCount
            )
        }

        val displayFps = safeFps.roundToInt().coerceAtLeast(0)
        myHandler.post {
            fpsText?.text = displayFps.toString()
        }
    }

    private fun startTimer() {
        stopTimer()

        timer = Timer()
        timer!!.scheduleAtFixedRate(object : TimerTask() {
            override fun run() {
                updateInfo()
            }
        }, 0, 1000)
    }

    /**
     * 隐藏弹出框
     */
    fun hidePopupWindow() {
        stopTimer()
        if (show!! && null != mView) {
            try {
                mWindowManager?.removeView(mView)
            } catch (_: Exception) {
            }
            mView = null
            mLayoutParams = null
            show = false
        }
        val target = activeInstance ?: this
        activeInstance = null
        target.finishRecordingSession()
        EventBus.unsubscribe(target.appWatch)
        try {
            target.fpsWatchStore.close()
        } catch (_: Exception) {
        }
        if (target !== this) {
            EventBus.unsubscribe(appWatch)
            try {
                fpsWatchStore.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun finishRecordingSession(): Boolean {
        val currentId = sessionId
        val startTime = sessionStartTime
        val uperfStat = sessionUperfStatus
        val asoptStat = sessionAsoptStatus
        sessionId = -1L
        sessionStartTime = 0L
        sessionTickCount = 0
        sessionUperfStatus = ""
        sessionAsoptStatus = ""
        layerFpsCollector.reset()
        if (currentId <= 0) {
            return false
        }
        val endTime = System.currentTimeMillis()
        val durationMs = endTime - startTime
        if (durationMs < MIN_RECORD_DURATION_MS) {
            Thread {
                fpsWatchStore.deleteSession(currentId)
            }.start()
            return false
        }
        Thread {
            fpsWatchStore.updateSessionSummary(currentId, endTime, uperfStat, asoptStat)
        }.start()
        return true
    }

    private fun getScreenSize(): Point {
        val size = Point()
        mWindowManager?.defaultDisplay?.getRealSize(size)
        return size
    }

    private fun updateRecordingState(recording: Boolean) {
        fpsText?.setBackgroundResource(
            if (recording) R.drawable.fw_fps_watch_bg_recording else R.drawable.fw_fps_watch_bg
        )
    }

    private fun toggleRecording() {
        if (sessionId > 0) {
            val saved = finishRecordingSession()
            updateRecordingState(false)
            val tip = if (saved) "帧率录制结束！" else "录制不足5秒，未保存记录！"
            com.omarea.common.ui.AppToast.show(mContext, tip, Toast.LENGTH_SHORT)
        } else {
            val app = if (GlobalStatus.lastPackageName.isNullOrEmpty()) "android" else GlobalStatus.lastPackageName
            sessionId = fpsWatchStore.createSession(app)
            sessionStartTime = System.currentTimeMillis()
            sessionTickCount = 0
            sessionApp = GlobalStatus.lastPackageName
            sessionUperfStatus = ""
            sessionAsoptStatus = ""
            layerFpsCollector.reset()
            detectSchedulerStatusAsync(sessionId, GlobalStatus.lastPackageName)
            updateRecordingState(true)
            com.omarea.common.ui.AppToast.show(mContext, "帧率录制开始，请勿使用游戏工具箱或离开当前应用！", Toast.LENGTH_LONG)
        }
    }

    @SuppressLint("ApplySharedPref", "ClickableViewAccessibility")
    private fun setUpView(context: Context): View {
        view = LayoutInflater.from(context).inflate(R.layout.fw_fps_watch, null)
        fpsText = view!!.findViewById(R.id.fw_fps)
        updateRecordingState(sessionId > 0)

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        var startRawX = 0f
        var startRawY = 0f
        var startParamX = 0
        var startParamY = 0
        var isDragging = false

        view?.setOnTouchListener { v, event ->
            val lp = mLayoutParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startParamX = lp.x
                    startParamY = lp.y
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - startRawX).toInt()
                    val dy = (event.rawY - startRawY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val size = getScreenSize()
                        val maxX = (size.x - v.width).coerceAtLeast(0)
                        val maxY = (size.y - v.height).coerceAtLeast(0)
                        lp.x = (startParamX + dx).coerceIn(0, maxX)
                        lp.y = (startParamY + dy).coerceIn(0, maxY)
                        mWindowManager?.updateViewLayout(v, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        prefs.edit().putInt(KEY_POS_X, lp.x).putInt(KEY_POS_Y, lp.y).apply()
                    } else {
                        toggleRecording()
                    }
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    true
                }
                else -> false
            }
        }

        return view!!
    }

    companion object {
        private const val PREFS_NAME = "fps_watch_float"
        private const val KEY_POS_X = "pos_x"
        private const val KEY_POS_Y = "pos_y"
        private const val MIN_RECORD_DURATION_MS = 5000L

        private var mWindowManager: WindowManager? = null
        public var show: Boolean? = false

        @SuppressLint("StaticFieldLeak")
        private var mView: View? = null
        private var timer: Timer? = null
        @SuppressLint("StaticFieldLeak")
        private var activeInstance: FloatFpsWatch? = null
    }
}