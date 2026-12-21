package com.omarea.vtools.fragments

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Context.ACTIVITY_SERVICE
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.*
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import com.omarea.Scene
import com.omarea.common.model.SelectItem
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.ShellTranslation
import com.omarea.common.ui.DialogHelper
import com.omarea.common.ui.DialogItemChooserMini
import com.omarea.data.GlobalStatus
import com.omarea.library.device.GpuInfo
import com.omarea.library.shell.*
import com.omarea.model.CpuCoreInfo
import com.omarea.model.ProcessInfo
import com.omarea.store.SpfConfig
import com.omarea.ui.AdapterCpuCores
import com.omarea.ui.AdapterProcessMini
import com.omarea.ui.OverviewSpacing
import com.omarea.vtools.R
import com.omarea.vtools.activities.*
import com.omarea.vtools.dialogs.DialogElectricityUnit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.ArrayList
import kotlin.collections.HashMap

class FragmentHome : androidx.fragment.app.Fragment() {
    private val home_root: com.omarea.common.ui.OverScrollView get() = view!!.findViewById(R.id.home_root)
    private val home_memory: android.widget.LinearLayout get() = view!!.findViewById(R.id.home_memory)
    private val home_memory_total: com.omarea.ui.MemoryChartView get() = view!!.findViewById(R.id.home_memory_total)
    private val home_ramstat: com.omarea.ui.RamBarView get() = view!!.findViewById(R.id.home_ramstat)
    private val home_raminfo_text: android.widget.TextView get() = view!!.findViewById(R.id.home_raminfo_text)
    private val home_memory_clear: android.widget.ImageButton get() = view!!.findViewById(R.id.home_memory_clear)
    private val home_swapstat: com.omarea.ui.RamBarView get() = view!!.findViewById(R.id.home_swapstat)
    private val home_zramsize_text: android.widget.TextView get() = view!!.findViewById(R.id.home_zramsize_text)
    private val home_memory_compact: android.widget.ImageButton get() = view!!.findViewById(R.id.home_memory_compact)
    private val home_swap_cached: android.widget.TextView get() = view!!.findViewById(R.id.home_swap_cached)
    private val home_dirty: android.widget.TextView get() = view!!.findViewById(R.id.home_dirty)
    private val home_gpu_chat: com.omarea.ui.CpuChartView get() = view!!.findViewById(R.id.home_gpu_chat)
    private val home_gpu: android.widget.LinearLayout get() = view!!.findViewById(R.id.home_gpu)
    private val home_gpu_info: android.widget.FrameLayout get() = view!!.findViewById(R.id.home_gpu_info)
    private val home_gpu_freq: android.widget.TextView get() = view!!.findViewById(R.id.home_gpu_freq)
    private val home_gpu_load: android.widget.TextView get() = view!!.findViewById(R.id.home_gpu_load)
    private val home_gpu_info_text: android.widget.TextView get() = view!!.findViewById(R.id.home_gpu_info_text)
    private val home_process_list: android.widget.ListView get() = view!!.findViewById(R.id.home_process_list)
    private val home_cpu: android.widget.RelativeLayout get() = view!!.findViewById(R.id.home_cpu)
    private val home_cpu_chat: com.omarea.ui.CpuBigBarView get() = view!!.findViewById(R.id.home_cpu_chat)
    private val cpu_soc_platform: android.widget.TextView get() = view!!.findViewById(R.id.cpu_soc_platform)
    private val cpu_core_total_load: android.widget.TextView get() = view!!.findViewById(R.id.cpu_core_total_load)
    private val cpu_core_list: com.omarea.ui.HomeCoreGridView get() = view!!.findViewById(R.id.cpu_core_list)
    private val home_battery: android.widget.LinearLayout get() = view!!.findViewById(R.id.home_battery)
    private val home_battery_now: android.widget.TextView get() = view!!.findViewById(R.id.home_battery_now)
    private val home_battery_edit: android.widget.ImageView get() = view!!.findViewById(R.id.home_battery_edit)
    private val home_battery_capacity: android.widget.TextView get() = view!!.findViewById(R.id.home_battery_capacity)
    private val home_battery_temperature: android.widget.TextView get() = view!!.findViewById(R.id.home_battery_temperature)
    private val home_device_name: android.widget.TextView get() = view!!.findViewById(R.id.home_device_name)
    private val home_running_time: android.widget.TextView get() = view!!.findViewById(R.id.home_running_time)
    private val home_help: android.widget.LinearLayout get() = view!!.findViewById(R.id.home_help)
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
                              savedInstanceState: Bundle?): View? {
        return inflater.inflate(R.layout.fragment_home, container, false)
    }

    private var CpuFrequencyUtil = CpuFrequencyUtils()
    private lateinit var globalSPF: SharedPreferences
    private var timer: Timer? = null
    @Volatile private var samplingGeneration = 0

    private lateinit var spf: SharedPreferences
    private var myHandler = Handler(Looper.getMainLooper())
    private var cpuLoadUtils = CpuLoadUtils()
    private val memoryUtils = MemoryUtils()

    private suspend fun forceKSWAPD(appCtx: Context, mode: Int): String {
        return withContext(Dispatchers.Default) {
            ShellTranslation(appCtx).resolveRow(SwapUtils(appCtx).forceKswapd(mode))
        }
    }

    private suspend fun dropCaches() {
        return withContext(Dispatchers.Default) {
            KeepShellPublic.doCmdSync(
                    "sync\n" +
                            "echo 3 > /proc/sys/vm/drop_caches\n" +
                            "echo 1 > /proc/sys/vm/compact_memory")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val resourceCards = view.findViewById<LinearLayout>(R.id.home_resource_cards)
        val memoryCard = home_memory
        val gpuCard = view.findViewById<LinearLayout>(R.id.home_gpu_card)
        view.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left == oldRight - oldLeft && bottom - top == oldBottom - oldTop) {
                return@addOnLayoutChangeListener
            }
            val wide = isWideLandscape(view)
            val orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (resourceCards.orientation != orientation) {
                view.post {
                    if (this.view !== view) return@post
                    resourceCards.orientation = orientation
                    for (card in listOf(memoryCard, gpuCard)) {
                        card.layoutParams = (card.layoutParams as LinearLayout.LayoutParams).apply {
                            width = if (wide) 0 else ViewGroup.LayoutParams.MATCH_PARENT
                            height = if (wide) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
                            weight = if (wide) 1f else 0f
                        }
                    }
                }
            }
            updateCoreGridLayout()
        }
        val coreGrid = cpu_core_list
        OverviewSpacing(home_root)
        coreGrid.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) {
                updateCoreGridLayout()
            }
        }
        activityManager = context!!.getSystemService(ACTIVITY_SERVICE) as ActivityManager
        batteryManager = context!!.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

        globalSPF = context!!.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)

        spf = context!!.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)

        home_memory_clear.setOnClickListener {
            val hostCtx = context ?: return@setOnClickListener
            val appCtx = hostCtx.applicationContext
            val clearedMsg = getString(R.string.home_cache_cleared)
            home_raminfo_text.text = getString(R.string.please_wait)
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                dropCaches()
                Scene.toast(clearedMsg, Toast.LENGTH_SHORT)
            }
        }

        home_memory_compact.setOnClickListener {
            val hostCtx = context ?: return@setOnClickListener
            val appCtx = hostCtx.applicationContext
            home_zramsize_text.text = getText(R.string.please_wait)
            com.omarea.common.ui.AppToast.show(hostCtx, R.string.home_shell_begin, Toast.LENGTH_SHORT)
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                val result = forceKSWAPD(appCtx, 1)
                Scene.toast(result, Toast.LENGTH_SHORT)
            }
        }

        home_memory_compact.setOnLongClickListener {
            val hostCtx = context ?: return@setOnLongClickListener true
            val appCtx = hostCtx.applicationContext
            home_zramsize_text.text = getText(R.string.please_wait)
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
                val result = forceKSWAPD(appCtx, 2)
                Scene.toast(result, Toast.LENGTH_SHORT)
            }
            true
        }

        home_help.setOnClickListener {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("http://vtools.omarea.com/"))
                )
            } catch (ex: Exception) {
                com.omarea.common.ui.AppToast.show(context!!, R.string.home_browser_error, Toast.LENGTH_SHORT)
            }
        }

        home_battery_edit.setOnClickListener {
            DialogElectricityUnit().showDialog(context!!)
        }

        // 点击CPU核心 查看详细参数
        cpu_core_list.setOnItemClickListener { _, _, position, _ ->
            val hostActivity = activity ?: return@setOnItemClickListener
            val governor = CpuFrequencyUtil.getCoreGovernor(position)
            val params = CpuFrequencyUtil.getCoregGovernorParams(position)
            val formatFreq = { raw: String? ->
                val khz = raw?.trim()?.toLongOrNull()
                if (khz != null && khz > 0) "${khz / 1000} MHz" else "--"
            }
            val minFreq = formatFreq(minFreqList[position])
            val maxFreq = formatFreq(maxFreqList[position])
            val msg = StringBuilder()
            msg.append("当前调速器：").append(if (governor.isNotEmpty()) governor else "未知")
            msg.append("\n频率范围：").append(minFreq).append(" ~ ").append(maxFreq)
            if (params != null && params.isNotEmpty()) {
                msg.append("\n")
                for (param in params) {
                    msg.append("\n")
                    msg.append(param.key)
                    msg.append("：")
                    msg.append(param.value)
                }
            } else if (governor.isNotEmpty()) {
                msg.append("\n\n当前调速器（").append(governor).append("）无可调参数")
            } else {
                msg.append("\n\n无法读取当前核心调速器信息（核心可能已离线或无权限）")
            }
            DialogHelper.helpInfo(hostActivity, "CPU$position 调速器参数", msg.toString())
        }

        staticInfoBound = false
        val gpuInfoView = home_gpu_info
        GpuInfo.getGpuInfo(gpuInfoView) gpu@{ gpuInfo ->
            if (this.view !== view) return@gpu
            home_gpu.removeView(gpuInfoView)
            home_gpu_info_text.text = "${gpuInfo.glVendor} ${gpuInfo.glRender}\n${gpuInfo.glVersion}"
        }

        // 进程列表
        home_process_list.run {
            adapter = AdapterProcessMini(context!!).apply {
                updateFilterMode(AdapterProcessMini.FILTER_ANDROID)
            }
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> home_root.requestDisallowInterceptTouchEvent(
                        canScrollVertically(-1) || canScrollVertically(1)
                    )
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        home_root.requestDisallowInterceptTouchEvent(false)
                    }
                }
                false
            }
            setOnItemClickListener { parent, _, index, _ ->
                val item = parent.getItemAtPosition(index) as ProcessInfo?
                val intent = Intent(context, ActivityProcess::class.java).apply {
                    putExtra("name", item?.name)
                }
                startActivity(intent)
            }
        }

        home_device_name.text = if (!Build.VERSION.RELEASE.isNullOrEmpty()) {
            "Android ${Build.VERSION.RELEASE}"
        } else {
            "SDK(${Build.VERSION.SDK_INT})"
        }

        // 点击内存信息
        home_memory.setOnClickListener {
            startActivity(Intent(context, ActivitySwap::class.java))
        }
        // 点击电池信息
        home_battery.setOnClickListener {
            if (GlobalStatus.batteryStatus == BatteryManager.BATTERY_STATUS_DISCHARGING) {
                startActivity(Intent(context, ActivityPowerUtilization::class.java))
            } else {
                startActivity(Intent(context, ActivityCharge::class.java))
            }
        }
        // 点击CPU
        home_cpu.setOnClickListener {
            setCpuOnline()
        }
    }

    override fun onResume() {
        super.onResume()
        if (isDetached) {
            return
        }
        activity!!.title = getString(R.string.app_name)

    }

    internal fun setPagerReady(ready: Boolean) {
        if (!ready) {
            stopTimer()
            return
        }
        if (timer != null || view == null || !isResumed) return
        val generation = ++samplingGeneration
        updateTick = 0
        timer = Timer().apply {
            schedule(object : TimerTask() {
                override fun run() {
                    if (generation != samplingGeneration) return
                    try {
                        updateInfo(generation)
                    } catch (ex: Exception) {
                        // updateInfo 里还有 JNI / 内核节点 / 框架属性解析等未逐个包 try 的采样调用。
                        // 异常一旦逃出 TimerTask 会杀死 Timer 线程，而 timer 字段仍非空，
                        // setPagerReady 之后会一直早退、首页永久停更；同时未捕获异常还会触发 CrashHandler 杀进程。
                        android.util.Log.w("SceneHome", "updateInfo failed: ${ex.message}")
                    }
                }
            }, 0, 1500)
        }
    }

    private val coreCount = object : TripleCacheValue(Scene.context, "CoreCount") {
        override fun initValue(): String {
            return "" + CpuFrequencyUtil.coreCount
        }
    }.toInt()

    private lateinit var batteryManager: BatteryManager
    private lateinit var activityManager: ActivityManager
    private val platformUtils = PlatformUtils()
    private val processUtils = ProcessUtilsSimple(Scene.context)

    private var minFreqList = ConcurrentHashMap<Int, String>()
    private var maxFreqList = ConcurrentHashMap<Int, String>()
    private fun formatNumber(value: Double): String {
        var bd = BigDecimal(value)
        bd = bd.setScale(1, RoundingMode.HALF_UP)
        return bd.toString()
    }

    @SuppressLint("SetTextI18n")
    private fun updateRamInfo(generation: Int) {
        try {
            val info = ActivityManager.MemoryInfo().apply {
                activityManager.getMemoryInfo(this)
            }
            val totalMem = (info.totalMem / 1024 / 1024f).toInt()
            val availMem = (info.availMem / 1024 / 1024f).toInt()

            val swapInfo = KeepShellPublic.doCmdSync("free -m | grep Swap")
            var swapTotal = 0
            var swapUsed = 0
            if (swapInfo.contains("Swap")) {
                try {
                    val swapInfos = swapInfo.substring(swapInfo.indexOf(" "), swapInfo.lastIndexOf(" ")).trim()
                    if (Regex("[\\d]+[\\s]+[\\d]+").matches(swapInfos)) {
                        swapTotal = swapInfos.substring(0, swapInfos.indexOf(" ")).trim().toInt()
                        swapUsed = swapInfos.substring(swapInfos.indexOf(" ")).trim().toInt()
                    }
                } catch (ex: java.lang.Exception) {
                }
            }

            val zramStat = KeepShellPublic.doCmdSync("cat /sys/block/zram0/mm_stat 2>/dev/null").trim()
            var zramMemUsedMB = 0f
            if (zramStat.isNotEmpty()) {
                val cols = zramStat.split(Regex("\\s+"))
                if (cols.size >= 3) {
                    val memUsedBytes = cols[2].toLongOrNull() ?: 0L
                    zramMemUsedMB = memUsedBytes / 1024f / 1024f
                }
            }

            myHandler.post {
                if (!canRender(generation)) return@post
                if (totalMem > 0) {
                    home_raminfo_text?.text = "${((totalMem - availMem) * 100 / totalMem)}% (${totalMem / 1024 + 1}GB)"
                } else {
                    home_raminfo_text?.text = "--"
                }
                val zramColor = 0x8800BFA5.toInt()
                home_ramstat?.setData(totalMem.toFloat(), availMem.toFloat(), zramMemUsedMB, zramColor)
                home_swapstat?.setBarColor(zramColor)
                home_swapstat?.setData(swapTotal.toFloat(), (swapTotal - swapUsed).toFloat())
                home_memory_total?.setData(
                        (totalMem + swapTotal).toFloat(), availMem + (swapTotal - swapUsed).toFloat(), totalMem.toFloat()
                )
                val swapPct = if (swapTotal > 0) (swapUsed * 100.0 / swapTotal).toInt() else 0
                home_zramsize_text?.text = (
                        if (swapTotal > 99) {
                            "${swapPct}% (${formatNumber(swapTotal / 1024.0)}GB)"
                        } else {
                            "${swapPct}% (${swapTotal}MB)"
                        }
                        )
            }
        } catch (ex: Exception) {
        }
    }

    /**
     * dp转换成px
     */
    private fun dp2px(dpValue: Float): Int {
        val scale = context!!.resources.displayMetrics.density
        return (dpValue * scale + 0.5f).toInt()
    }

    private fun updateCoreGridLayout() {
        val grid = cpu_core_list
        val count = grid.adapter?.count ?: return
        if (count == 0 || grid.width == 0) return
        val columnLimit = if (isWideLandscape(requireView())) 8 else if (count < 6) 2 else 4
        val columns = (grid.width / dp2px(68f)).coerceIn(1, minOf(columnLimit, count))
        if (grid.numColumns != columns) grid.numColumns = columns
    }

    private fun isWideLandscape(view: View): Boolean =
        view.width >= dp2px(640f) && view.width > view.height

    private fun elapsedRealtimeStr(): String {
        val timer = SystemClock.elapsedRealtime() / 1000
        return String.format("%02d:%02d:%02d", timer / 3600, timer % 3600 / 60, timer % 60)
    }

    private var updateTick = 0
    private var staticInfoBound = false

    private var batteryCurrentNow = 0L

    @SuppressLint("SetTextI18n")
    private fun updateInfo(generation: Int = samplingGeneration) {
        val cores = ArrayList<CpuCoreInfo>()
        for (coreIndex in 0 until coreCount) {
            val core = CpuCoreInfo(coreIndex)

            core.currentFreq = CpuFrequencyUtil.getCurrentFrequency("cpu$coreIndex")
            if (!maxFreqList.containsKey(coreIndex) || (core.currentFreq != "" && maxFreqList[coreIndex].isNullOrEmpty())) {
                maxFreqList[coreIndex] = CpuFrequencyUtil.getCurrentMaxFrequency("cpu$coreIndex")
            }
            core.maxFreq = maxFreqList[coreIndex]

            if (!minFreqList.containsKey(coreIndex) || (core.currentFreq != "" && minFreqList[coreIndex].isNullOrEmpty())) {
                minFreqList.put(coreIndex, CpuFrequencyUtil.getCurrentMinFrequency("cpu$coreIndex"))
            }
            core.minFreq = minFreqList[coreIndex]
            cores.add(core)
        }
        val loads = cpuLoadUtils.cpuLoad
        for (core in cores) {
            if (loads.containsKey(core.coreIndex)) {
                core.loadRatio = loads[core.coreIndex]!!
            }
        }

        val gpuFreq = GpuUtils.getGpuFreq() + "Mhz"
        val gpuLoad = GpuUtils.getGpuLoad()

        // 电池电流
        batteryCurrentNow = batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        // 电量
        val batteryCapacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        // 电压
        val batteryVoltage = (GlobalStatus.batteryVoltage * 10).toInt() / 10.0
        // 电池温度
        val temperature = GlobalStatus.updateBatteryTemperature()

        updateRamInfo(generation)
        val memInfo = memoryUtils.memoryInfo
        val platform = platformUtils.getCPUName()
        if (updateTick == 0 || updateTick == 3) {
            GlobalScope.launch(Dispatchers.IO) {
                val processList = processUtils.allProcess
                myHandler.post {
                    if (canRender(generation)) {
                        (home_process_list.adapter as AdapterProcessMini?)?.setList(processList)
                    }
                }
            }
        }

        myHandler.post {
            if (!canRender(generation)) return@post
            try {
                home_swap_cached.text = "" + (memInfo.swapCached / 1024) + "MB"
                home_dirty.text = "" + (memInfo.dirty / 1024) + "MB"

                home_running_time.text = elapsedRealtimeStr()
                // 电流以 daemon 的单源采样为准（已是毫安）。framework 的 CURRENT_NOW
                // 在 realme / OPLUS 这类机型上恒返回 0，直接用会让功率一直是 0.00W。
                val daemonMa = GlobalStatus.batteryCurrentNow
                val currentMa: Double? = when {
                    daemonMa != -1L -> daemonMa.toDouble()
                    // framework 明确返回 0 大多意味着这台机器不支持这个 property，
                    // 而不是电流真的为 0 —— 当成没数据，别伪装成 0.00W
                    batteryCurrentNow != Long.MIN_VALUE && batteryCurrentNow != Long.MAX_VALUE &&
                        batteryCurrentNow != 0L -> {
                        val unit = globalSPF.getInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
                        val safeUnit = if (unit == 0) SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT else unit
                        batteryCurrentNow.toDouble() / safeUnit
                    }
                    else -> null
                }
                if (currentMa != null) {
                    val voltageV = if (GlobalStatus.batteryVoltage > 0.5) GlobalStatus.batteryVoltage else 3.85
                    val powerW = (currentMa * voltageV) / 1000.0
                    home_battery_now.text = if (kotlin.math.abs(powerW) < 0.005) {
                        "0.00W"
                    } else {
                        String.format(Locale.US, "%.2fW", powerW)
                    }
                } else {
                    home_battery_now.text = "--"
                }
                home_battery_capacity.text = "$batteryCapacity%  ${batteryVoltage}v"
                home_battery_temperature.text = "${temperature}°C"

                home_gpu_freq.text = gpuFreq
                home_gpu_load.text = getString(R.string.home_utilization) + "$gpuLoad%"
                if (gpuLoad > -1) {
                    home_gpu_chat.setData(100.toFloat(), (100 - gpuLoad).toFloat())
                }
                if (loads.containsKey(-1)) {
                    cpu_core_total_load.text = getString(R.string.home_utilization) + loads[-1]!!.toInt().toString() + "%"
                    home_cpu_chat.setData(100.toFloat(), (100 - loads[-1]!!.toInt()).toFloat())
                }
                val previousCoreCount = cpu_core_list.adapter?.count
                if (previousCoreCount == null) {
                    cpu_core_list.adapter = AdapterCpuCores(context!!, cores)
                } else {
                    (cpu_core_list.adapter as AdapterCpuCores).setData(cores)
                }
                if (previousCoreCount != cores.size) updateCoreGridLayout()
                if (!staticInfoBound) {
                    cpu_soc_platform?.text = platform.toUpperCase(Locale.getDefault()) + " (" + coreCount + " Cores)"
                    staticInfoBound = true
                }
            } catch (ex: Exception) {

            }
        }
        updateTick++
        if (updateTick > 5) {
            updateTick = 0
            minFreqList.clear()
            maxFreqList.clear()
        }
    }

    private fun stopTimer() {
        if (this.timer != null) {
            samplingGeneration++
            updateTick = 0
            timer!!.cancel()
            timer = null
        }
    }

    private fun canRender(generation: Int): Boolean =
        generation == samplingGeneration && timer != null && isAdded && view != null

    // 选择开关核心
    private fun setCpuOnline() {
        val activity = (activity as ActivityBase?)
        if (activity != null) {
            val options = ArrayList<SelectItem>()
            val selectedOptions = ArrayList<SelectItem>()
            for (i in 0 until coreCount) {
                val online = CpuFrequencyUtil.getCoreOnlineState(i)
                val item = SelectItem().apply {
                    title = "CPU $i"
                    value = "" + i
                    selected = online
                }
                options.add(item)
                if (online) {
                    selectedOptions.add(item)
                }
            }
            DialogItemChooserMini(activity, options, selectedOptions, true)
                .setTitle(getString(R.string.home_core_switch))
                .setCallback(object : DialogItemChooserMini.Callback {
                    override fun onConfirm(selected: List<SelectItem>, status: BooleanArray) {
                        if (status.isNotEmpty() && status.find { it } != null) {
                            GlobalScope.launch(Dispatchers.IO) {
                                status.forEachIndexed { index, b ->
                                    CpuFrequencyUtil.setCoreOnlineState(index, b)
                                }
                                try {
                                    updateInfo()
                                } catch (ex: Exception) {
                                    android.util.Log.w("SceneHome", "updateInfo after core switch failed: ${ex.message}")
                                }
                            }
                        } else {
                            com.omarea.common.ui.AppToast.show(activity, getString(R.string.home_core_required), Toast.LENGTH_SHORT)
                        }
                    }
                })
                .show()
        }
    }

    override fun onPause() {
        stopTimer()
        super.onPause()
    }
}
