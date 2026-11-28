package com.omarea.vtools.activities

import android.annotation.SuppressLint
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.omarea.common.ui.DialogHelper
import com.omarea.library.basic.AppInfoLoader
import com.omarea.library.shell.PlatformUtils
import com.omarea.model.FpsWatchSession
import com.omarea.store.FpsWatchStore
import com.omarea.ui.fps.AdapterSessions
import com.omarea.ui.fps.FpsDataView
import com.omarea.ui.fps.FpsIdleClassifier
import com.omarea.vtools.R
import com.omarea.vtools.popup.FloatFpsWatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date

class ActivityFpsChart : ActivityBase(), AdapterSessions.OnItemClickListener {
    private val chart_add: com.google.android.material.floatingactionbutton.FloatingActionButton get() = findViewById(R.id.chart_add)
    private val chart_platform: android.widget.TextView get() = findViewById(R.id.chart_platform)
    private val chart_phone: android.widget.TextView get() = findViewById(R.id.chart_phone)
    private val chart_os: android.widget.TextView get() = findViewById(R.id.chart_os)
    private val chart_sessions: androidx.recyclerview.widget.RecyclerView get() = findViewById(R.id.chart_sessions)
    private val chart_sessions_empty: android.widget.TextView get() = findViewById(R.id.chart_sessions_empty)
    private val chart_session_detail: android.widget.RelativeLayout get() = findViewById(R.id.chart_session_detail)
    private val chart_session_name: android.widget.TextView get() = findViewById(R.id.chart_session_name)
    private val chart_session_time: android.widget.TextView get() = findViewById(R.id.chart_session_time)
    private val chart_fps_max: android.widget.TextView get() = findViewById(R.id.chart_fps_max)
    private val chart_fps_min: android.widget.TextView get() = findViewById(R.id.chart_fps_min)
    private val chart_fps_avg: android.widget.TextView get() = findViewById(R.id.chart_fps_avg)
    private val chart_fps_low1: android.widget.TextView get() = findViewById(R.id.chart_fps_low1)
    private val chart_smooth_label: android.widget.TextView get() = findViewById(R.id.chart_smooth_label)
    private val chart_smooth_ratio: android.widget.TextView get() = findViewById(R.id.chart_smooth_ratio)
    private val chart_duration: android.widget.TextView get() = findViewById(R.id.chart_duration)
    private val chart_power_avg: android.widget.TextView get() = findViewById(R.id.chart_power_avg)
    private val chart_efficiency: android.widget.TextView get() = findViewById(R.id.chart_efficiency)
    private val chart_temp_max: android.widget.TextView get() = findViewById(R.id.chart_temp_max)
    private val chart_diag_summary: android.widget.TextView get() = findViewById(R.id.chart_diag_summary)
    private val chart_diag_uperf: android.widget.TextView get() = findViewById(R.id.chart_diag_uperf)
    private val chart_diag_asopt: android.widget.TextView get() = findViewById(R.id.chart_diag_asopt)
    private val chart_right: android.widget.TextView get() = findViewById(R.id.chart_right)
    private val chart_right_icon: android.widget.ImageView get() = findViewById(R.id.chart_right_icon)
    private val chart_session: com.omarea.ui.fps.FpsDataView get() = findViewById(R.id.chart_session)
    private val chart_filter_app: android.widget.TextView get() = findViewById(R.id.chart_filter_app)
    private val chart_btn_compare: android.widget.TextView get() = findViewById(R.id.chart_btn_compare)
    private val chart_btn_export: android.widget.TextView get() = findViewById(R.id.chart_btn_export)
    private lateinit var fpsWatchStore: FpsWatchStore

    private var allSessions: ArrayList<FpsWatchSession> = ArrayList()
    private var selectedFilterPkg: String? = null
    private var currentSession: FpsWatchSession? = null
    override fun onPostResume() {
        super.onPostResume()
        delegate.onPostResume()
        setTitle(R.string.menu_fps_chart)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_fps_chart)
        setBackArrow()

        val isTablet = resources.configuration.smallestScreenWidthDp >= 600
        findViewById<android.widget.ImageView>(R.id.chart_device_icon)?.setImageResource(
            if (isTablet) R.drawable.icon_chart_tablet else R.drawable.icon_chart_phone
        )

        fpsWatchStore = FpsWatchStore(this)

        /*
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else if (Build.VERSION.SDK_INT >= 23) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
        */

        chart_platform.text = PlatformUtils().getCPUName()
        chart_phone.text = Build.MODEL
        chart_os.text = if (!Build.VERSION.RELEASE.isNullOrEmpty()) {
            "Android ${Build.VERSION.RELEASE}"
        } else {
            "SDK(${Build.VERSION.SDK_INT})"
        }

        val linearLayoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
        chart_sessions.layoutManager = linearLayoutManager

        chart_add.setOnClickListener {
            if (FloatFpsWatch.show != true) {
                it.rotation = 45f
                FloatFpsWatch(context).showPopupWindow()
                DialogHelper.helpInfo(this@ActivityFpsChart, "请进入需要记录帧率的应用，轻点屏幕上的帧率胶囊即可开始或结束录制（胶囊可自由拖动到任意位置）。")
                /*
                val serviceState = AccessibleServiceHelper().serviceRunning(context)
                if (serviceState) {
                    FloatFpsWatch(context).showPopupWindow()
                } else {
                }
                */
            } else {
                it.rotation = 0f
                FloatFpsWatch(context).hidePopupWindow()
            }
        }

        val chart_right_click = object : View.OnClickListener {
            override fun onClick(v: View?) {
                val values = FpsDataView.DIMENSION.values()
                val count = values.size
                val nextIndex = (values.indexOf(chart_session.getRightDimension()) + 1) % count
                chart_session.setRightDimension(values.get(nextIndex))
                chart_right.text = when (chart_session.getRightDimension()) {
                    FpsDataView.DIMENSION.TEMPERATURE -> "温度 (°C)"
                    FpsDataView.DIMENSION.CAPACITY -> "电量 (%)"
                    FpsDataView.DIMENSION.LOAD -> {
                        val colorSpanGpu = ForegroundColorSpan(Color.parseColor("#8087d3ff"))
                        val colorSpanCpu = ForegroundColorSpan(Color.parseColor("#80fc6bc5"))
                        val bold = StyleSpan(Typeface.BOLD)

                        SpannableString("CPU / GPU 负载 (%)").apply {
                            setSpan(colorSpanCpu, 0, 3, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(bold, 0, 3, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(colorSpanGpu, 6, 9, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(bold, 6, 9, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                    FpsDataView.DIMENSION.POWER -> "整机功耗 (W)"
                    FpsDataView.DIMENSION.FREQ -> {
                        val colorSpanGpu = ForegroundColorSpan(Color.parseColor("#8087d3ff"))
                        val colorSpanCpu = ForegroundColorSpan(Color.parseColor("#80fc6bc5"))
                        val bold = StyleSpan(Typeface.BOLD)

                        SpannableString("CPU / GPU 频率 (MHz)").apply {
                            setSpan(colorSpanCpu, 0, 3, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(bold, 0, 3, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(colorSpanGpu, 6, 9, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(bold, 6, 9, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                    }
                }
            }
        }
        // 切换右侧坐标轴数据
        chart_right.setOnClickListener(chart_right_click)
        chart_right_icon.setOnClickListener(chart_right_click)
        chart_filter_app.setOnClickListener { showAppFilterDialog() }
        chart_btn_compare.setOnClickListener { showComparePickerDialog() }
        chart_btn_export.setOnClickListener { exportShareImage() }
    }

    // 删除会话
    private fun onSessionDeleteClick(position: Int) {
        val adapter = (chart_sessions.adapter as? AdapterSessions) ?: return
        if (position < 0 || position >= adapter.itemCount) return
        val item = adapter.getItem(position)
        DialogHelper.confirm(
            this,
            "删除记录",
            "确定要删除「${item.appName ?: item.packageName}」的这条帧率记录吗？",
            {
                fpsWatchStore.deleteSession(item.sessionId)
                allSessions.removeAll { it.sessionId == item.sessionId }
                adapter.removeItem(position)
                if (adapter.itemCount == 0) {
                    chart_session_detail?.visibility = View.GONE
                    chart_sessions_empty?.visibility = View.VISIBLE
                } else {
                    onItemClick((position).coerceAtMost(adapter.itemCount - 1))
                }
            }
        )
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    public override fun onPause() {
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        chart_add.rotation = if (FloatFpsWatch.show == true) 45f else 0f
        loadSessions()
    }

    private fun loadSessions() {
        val appInfoLoader = AppInfoLoader(context)
        lifecycleScope.launch(Dispatchers.Main) {
            val sessions = withContext(Dispatchers.IO) { fpsWatchStore.sessions() }
            sessions.forEach {
                val appInfo = appInfoLoader.loadAppBasicInfo(it.packageName).await()
                it.appName = appInfo.appName
                it.appIcon = appInfo.icon
            }
            if (isDestroyed || isFinishing) return@launch
            allSessions = sessions
            applySessionFilter()
        }
    }

    private fun applySessionFilter() {
        val filtered = ArrayList(
            if (selectedFilterPkg.isNullOrEmpty()) allSessions
            else allSessions.filter { it.packageName == selectedFilterPkg }
        )
        if (filtered.isEmpty() && !selectedFilterPkg.isNullOrEmpty()) {
            selectedFilterPkg = null
            chart_filter_app.text = "全部应用 ▾"
            filtered.addAll(allSessions)
        }

        if (filtered.isNotEmpty()) {
            chart_session_detail.visibility = View.VISIBLE
            chart_sessions_empty.visibility = View.GONE
            chart_sessions.adapter = AdapterSessions(context, filtered).apply {
                setOnItemClickListener(this@ActivityFpsChart)
                setOnItemDeleteClickListener(object : AdapterSessions.OnItemClickListener {
                    override fun onItemClick(position: Int) {
                        onSessionDeleteClick(position)
                    }
                })
            }
            val targetIdx = filtered.indexOfFirst { it.sessionId == currentSession?.sessionId }
                .takeIf { it >= 0 } ?: (filtered.size - 1)
            onItemClick(targetIdx)
        } else {
            currentSession = null
            chart_session_detail.visibility = View.GONE
            chart_sessions_empty.visibility = View.VISIBLE
        }
    }

    private fun showAppFilterDialog() {
        if (allSessions.isEmpty()) return
        val distinctApps = allSessions.distinctBy { it.packageName }
        val labels = ArrayList<String>().apply {
            add("全部应用 (${allSessions.size})")
            distinctApps.forEach { app ->
                val count = allSessions.count { it.packageName == app.packageName }
                add("${app.appName ?: app.packageName} ($count)")
            }
        }
        val items = ArrayList<com.omarea.common.model.SelectItem>().apply {
            labels.forEachIndexed { idx, label ->
                add(com.omarea.common.model.SelectItem().apply {
                    title = label
                    value = if (idx == 0) "" else (distinctApps[idx - 1].packageName ?: "")
                    selected = (value == (selectedFilterPkg ?: ""))
                })
            }
        }
        com.omarea.common.ui.DialogItemChooser(themeMode.isDarkMode, items, false, object : com.omarea.common.ui.DialogItemChooser.Callback {
            override fun onConfirm(selected: List<com.omarea.common.model.SelectItem>, status: BooleanArray) {
                val pick = selected.firstOrNull() ?: return
                selectedFilterPkg = pick.value.takeIf { !it.isNullOrEmpty() }
                chart_filter_app.text = if (selectedFilterPkg == null) {
                    "全部应用 ▾"
                } else {
                    val appName = distinctApps.firstOrNull { it.packageName == selectedFilterPkg }?.appName ?: selectedFilterPkg
                    "$appName ▾"
                }
                applySessionFilter()
            }
        }).setTitle("按应用筛选").show(supportFragmentManager, "fps-app-filter")
    }

    private data class SessionMetrics(
        val session: FpsWatchSession,
        val avgFps: Float,
        val low1Fps: Float,
        val smoothRatio: Double,
        val totalJanks: Int,
        val avgPowerW: Double?,
        val efficiency: Double?,
        val maxTemp: Float
    )

    private fun computeSessionMetrics(session: FpsWatchSession): SessionMetrics {
        val sid = session.sessionId
        val fpsData = fpsWatchStore.sessionFpsData(sid)
        val cpuLoad = fpsWatchStore.sessionCpuLoadData(sid)
        val gpuLoad = fpsWatchStore.sessionGpuLoadData(sid)
        val storedIdle = fpsWatchStore.sessionIdleFlags(sid)
        val janks = fpsWatchStore.sessionJankData(sid)
        val idleMask = FpsIdleClassifier.classify(fpsData, cpuLoad, gpuLoad, storedIdle)
        val activeFps = fpsData.filterIndexed { idx, _ -> !idleMask[idx] }
        val evalFps = if (activeFps.isNotEmpty()) activeFps else fpsData

        val maxFps = evalFps.maxOrNull() ?: 0f
        val avgFps = if (evalFps.isNotEmpty()) evalFps.average().toFloat() else 0f
        val smoothThreshold = when {
            maxFps >= 95f -> 85f
            maxFps >= 68f -> 55f
            else -> 45f
        }
        val smoothRatio = if (evalFps.isNotEmpty()) evalFps.count { it >= smoothThreshold } * 100.0 / evalFps.size else 0.0
        val low1Fps = if (evalFps.isNotEmpty()) {
            val sorted = evalFps.sorted()
            sorted.take((sorted.size * 0.01).toInt().coerceAtLeast(1)).average().toFloat()
        } else 0f
        val powerData = fpsWatchStore.sessionPowerData(sid).filter { it > 0f }
        val avgPowerW = if (powerData.isNotEmpty()) powerData.average() / 1000.0 else null
        val efficiency = if (avgPowerW != null && avgPowerW > 0.1) avgFps / avgPowerW else null
        val maxTemp = fpsWatchStore.sessionTemperatureData(sid).maxOrNull() ?: 0f
        return SessionMetrics(session, avgFps, low1Fps, smoothRatio, janks.sum(), avgPowerW, efficiency, maxTemp)
    }

    private fun showComparePickerDialog() {
        val base = currentSession ?: return
        val others = allSessions.filter { it.sessionId != base.sessionId }
        if (others.isEmpty()) {
            com.omarea.common.ui.AppToast.show(context, "至少需要两条记录才能进行对比", Toast.LENGTH_SHORT)
            return
        }
        val fmt = SimpleDateFormat("MM-dd HH:mm")
        val items = ArrayList<com.omarea.common.model.SelectItem>().apply {
            others.asReversed().forEach { s ->
                add(com.omarea.common.model.SelectItem().apply {
                    title = "${s.appName ?: s.packageName} · ${fmt.format(Date(s.beginTime))} (${String.format("%.1f FPS", s.avgFps)})"
                    value = s.sessionId.toString()
                })
            }
        }
        com.omarea.common.ui.DialogItemChooser(themeMode.isDarkMode, items, false, object : com.omarea.common.ui.DialogItemChooser.Callback {
            override fun onConfirm(selected: List<com.omarea.common.model.SelectItem>, status: BooleanArray) {
                val targetId = selected.firstOrNull()?.value?.toLongOrNull() ?: return
                val target = allSessions.firstOrNull { it.sessionId == targetId } ?: return
                showCompareResultDialog(base, target)
            }
        }).setTitle("选择要对比的记录").show(supportFragmentManager, "fps-compare-picker")
    }

    private fun showCompareResultDialog(sessionA: FpsWatchSession, sessionB: FpsWatchSession) {
        val a = computeSessionMetrics(sessionA)
        val b = computeSessionMetrics(sessionB)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_fps_compare, null)
        val fmt = SimpleDateFormat("MM-dd HH:mm")
        view.findViewById<TextView>(R.id.compare_header_a).text =
            "A · ${sessionA.appName ?: sessionA.packageName}\n${fmt.format(Date(sessionA.beginTime))}"
        view.findViewById<TextView>(R.id.compare_header_b).text =
            "B · ${sessionB.appName ?: sessionB.packageName}\n${fmt.format(Date(sessionB.beginTime))}"

        val fpsDiff = b.avgFps - a.avgFps
        val conclusionParts = ArrayList<String>()
        when {
            fpsDiff >= 1.5f -> conclusionParts.add("记录 B 平均帧率更高 (+${String.format("%.1f", fpsDiff)} FPS)")
            fpsDiff <= -1.5f -> conclusionParts.add("记录 A 平均帧率更高 (+${String.format("%.1f", -fpsDiff)} FPS)")
            else -> conclusionParts.add("两条记录平均帧率接近")
        }
        if (a.efficiency != null && b.efficiency != null) {
            when {
                b.efficiency - a.efficiency >= 1.0 -> conclusionParts.add("B 能效比更优")
                a.efficiency - b.efficiency >= 1.0 -> conclusionParts.add("A 能效比更优")
            }
        }
        view.findViewById<TextView>(R.id.compare_conclusion).text = conclusionParts.joinToString(" · ")

        val container = view.findViewById<LinearLayout>(R.id.compare_rows_container)
        fun addRow(label: String, valA: String, valB: String, winner: Int) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 14, 0, 14)
            }
            val tvLabel = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
                text = label
                textSize = 12f
                setTextColor(Color.parseColor("#888888"))
            }
            val winColor = Color.parseColor("#2E7D32")
            val tvA = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f)
                text = valA
                textSize = 12.5f
                gravity = Gravity.CENTER
                if (winner == 1) {
                    setTextColor(winColor)
                    setTypeface(null, Typeface.BOLD)
                }
            }
            val tvB = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f)
                text = valB
                textSize = 12.5f
                gravity = Gravity.CENTER
                if (winner == 2) {
                    setTextColor(winColor)
                    setTypeface(null, Typeface.BOLD)
                }
            }
            row.addView(tvLabel)
            row.addView(tvA)
            row.addView(tvB)
            container.addView(row)
        }

        fun higherBetter(x: Double?, y: Double?): Int = when {
            x == null || y == null -> 0
            x > y + 0.05 -> 1
            y > x + 0.05 -> 2
            else -> 0
        }
        fun lowerBetter(x: Double?, y: Double?): Int = when {
            x == null || y == null -> 0
            x + 0.05 < y -> 1
            y + 0.05 < x -> 2
            else -> 0
        }

        addRow("平均帧率", String.format("%.1f", a.avgFps), String.format("%.1f", b.avgFps), higherBetter(a.avgFps.toDouble(), b.avgFps.toDouble()))
        addRow("1% 低帧", String.format("%.1f", a.low1Fps), String.format("%.1f", b.low1Fps), higherBetter(a.low1Fps.toDouble(), b.low1Fps.toDouble()))
        addRow("流畅率", String.format("%.1f%%", a.smoothRatio), String.format("%.1f%%", b.smoothRatio), higherBetter(a.smoothRatio, b.smoothRatio))
        addRow("卡顿次数", "${a.totalJanks}", "${b.totalJanks}", lowerBetter(a.totalJanks.toDouble(), b.totalJanks.toDouble()))
        addRow("平均功耗", a.avgPowerW?.let { String.format("%.2fW", it) } ?: "--", b.avgPowerW?.let { String.format("%.2fW", it) } ?: "--", lowerBetter(a.avgPowerW, b.avgPowerW))
        addRow("能效比", a.efficiency?.let { String.format("%.1f", it) } ?: "--", b.efficiency?.let { String.format("%.1f", it) } ?: "--", higherBetter(a.efficiency, b.efficiency))
        addRow("最高温度", String.format("%.1f°C", a.maxTemp), String.format("%.1f°C", b.maxTemp), lowerBetter(a.maxTemp.toDouble(), b.maxTemp.toDouble()))
        addRow("Uperf", sessionA.uperfStatus.takeUnless { it.isNullOrEmpty() } ?: "--", sessionB.uperfStatus.takeUnless { it.isNullOrEmpty() } ?: "--", 0)
        addRow("ASOPT", sessionA.asoptStatus.takeUnless { it.isNullOrEmpty() } ?: "--", sessionB.asoptStatus.takeUnless { it.isNullOrEmpty() } ?: "--", 0)

        DialogHelper.customDialog(this, view)
    }

    private fun exportShareImage() {
        val targetView = chart_session_detail
        if (targetView.width <= 0 || targetView.height <= 0) return
        val actionsRow = findViewById<View>(R.id.chart_actions_row)
        actionsRow.visibility = View.INVISIBLE
        val footerHeight = (resources.displayMetrics.density * 36).toInt()
        val bitmap = Bitmap.createBitmap(targetView.width, targetView.height + footerHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(if (themeMode.isDarkMode) Color.parseColor("#18191D") else Color.WHITE)
        targetView.draw(canvas)
        actionsRow.visibility = View.VISIBLE

        // 底部设备水印
        val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#888888")
            textSize = resources.displayMetrics.density * 11f
            textAlign = Paint.Align.CENTER
        }
        val watermark = "SceneO · ${chart_platform.text} · ${chart_phone.text} · ${chart_os.text}"
        canvas.drawText(watermark, bitmap.width / 2f, targetView.height + footerHeight * 0.62f, wmPaint)

        lifecycleScope.launch(Dispatchers.IO) {
            val saved = try {
                val fileName = "SceneO_FPS_${SimpleDateFormat("yyyyMMdd_HHmmss").format(Date())}.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/SceneO")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    val ok = try {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                        } == true
                    } catch (_: Exception) {
                        false
                    }
                    if (!ok) {
                        try {
                            contentResolver.delete(uri, null, null)
                        } catch (_: Exception) {
                        }
                    }
                    ok
                } else false
            } catch (_: Exception) {
                false
            } finally {
                bitmap.recycle()
            }
            withContext(Dispatchers.Main) {
                val tip = if (saved) "已保存成绩图到相册 Pictures/SceneO" else "导出成绩图失败"
                com.omarea.common.ui.AppToast.show(context, tip, Toast.LENGTH_SHORT)
            }
        }
    }

    private fun formatDurationText(seconds: Int): String {
        if (seconds <= 0) return "0s"
        val min = seconds / 60
        val sec = seconds % 60
        return if (min > 0) "${min}m ${sec}s" else "${sec}s"
    }

    private fun buildHumanSummary(
        totalCount: Int,
        activeCount: Int,
        avgFps: Float,
        low1Fps: Float,
        smoothRatio: Double,
        maxTemp: Float,
        avgPowerW: Double?,
        cpuFreqs: List<Float>,
        totalJanks: Int
    ): String {
        if (totalCount > 0 && (activeCount == 0 || activeCount * 100.0 / totalCount < 20.0)) {
            return "画面多数时间处于静止状态，未触发新帧合成（非掉帧）"
        }
        val parts = ArrayList<String>()
        parts.add(
            when {
                smoothRatio >= 92.0 && (avgFps - low1Fps) <= 10f -> "帧率极稳"
                smoothRatio >= 75.0 -> "整体较流畅"
                else -> "掉帧较明显"
            }
        )
        if (totalJanks > 0) {
            parts.add("卡顿 $totalJanks 次")
        }
        val validCpu = cpuFreqs.filter { it > 0f }
        val thermalThrottle = if (validCpu.size >= 8) {
            val headAvg = validCpu.take(validCpu.size / 3).average()
            val tailAvg = validCpu.takeLast(validCpu.size / 3).average()
            maxTemp >= 43f && tailAvg < headAvg * 0.82
        } else {
            false
        }
        when {
            thermalThrottle -> parts.add("后半段温控降频")
            maxTemp >= 46f -> parts.add("机身偏热 (${String.format("%.1f°C", maxTemp)})")
            avgPowerW != null && avgPowerW >= 6.0 -> parts.add("功耗偏高 (${String.format("%.1fW", avgPowerW)})")
            avgPowerW != null && avgPowerW > 0.5 -> parts.add("功耗控制良好 (${String.format("%.1fW", avgPowerW)})")
        }
        val idleRatio = if (totalCount > 0) (totalCount - activeCount) * 100 / totalCount else 0
        if (idleRatio >= 10) {
            parts.add("已排除 ${idleRatio}% 静止时段")
        }
        return parts.joinToString(" · ")
    }

    override fun onItemClick(position: Int) {
        val adapter = chart_sessions.adapter as? AdapterSessions ?: return
        if (position < 0 || position >= adapter.itemCount) return
        val item = adapter.getItem(position)
        currentSession = item
        adapter.setSelectedSessionId(item.sessionId)
        val sessionId = item.sessionId
        val fpsData = fpsWatchStore.sessionFpsData(sessionId)
        val cpuLoadData = fpsWatchStore.sessionCpuLoadData(sessionId)
        val gpuLoadData = fpsWatchStore.sessionGpuLoadData(sessionId)
        val storedIdleFlags = fpsWatchStore.sessionIdleFlags(sessionId)
        val jankData = fpsWatchStore.sessionJankData(sessionId)

        val idleMask = FpsIdleClassifier.classify(fpsData, cpuLoadData, gpuLoadData, storedIdleFlags)
        val activeFpsData = fpsData.filterIndexed { idx, _ -> !idleMask[idx] }
        val evalFpsData = if (activeFpsData.isNotEmpty()) activeFpsData else fpsData
        val totalJanks = jankData.sum()

        val tData = fpsWatchStore.sessionTemperatureData(sessionId)
        val powerData = fpsWatchStore.sessionPowerData(sessionId).filter { it > 0f }
        val cpuFreqData = fpsWatchStore.sessionCpuFreqData(sessionId)

        val maxFps = if (evalFpsData.isNotEmpty()) evalFpsData.maxOrNull() ?: 0f else 0f
        val minFps = if (evalFpsData.isNotEmpty()) evalFpsData.minOrNull() ?: 0f else 0f
        val avgFps = if (evalFpsData.isNotEmpty()) evalFpsData.average().toFloat() else 0f

        val smoothThreshold = when {
            maxFps >= 95f -> 85f
            maxFps >= 68f -> 55f
            else -> 45f
        }
        val smoothRatio = if (evalFpsData.isNotEmpty()) {
            evalFpsData.count { it >= smoothThreshold } * 100.0 / evalFpsData.size
        } else 0.0

        val low1Fps = if (evalFpsData.isNotEmpty()) {
            val sorted = evalFpsData.sorted()
            val lowCount = (sorted.size * 0.01).toInt().coerceAtLeast(1)
            sorted.take(lowCount).average().toFloat()
        } else 0f

        val durationSec = if (item.endTime != null && item.endTime > item.beginTime) {
            ((item.endTime - item.beginTime) / 1000L).toInt()
        } else {
            fpsData.size
        }

        val maxTemp = tData.maxOrNull() ?: 0f
        val avgPowerW = if (powerData.isNotEmpty()) powerData.average() / 1000.0 else null
        val efficiency = if (avgPowerW != null && avgPowerW > 0.1) avgFps / avgPowerW else null

        chart_fps_max.text = String.format("%.1f", maxFps)
        chart_fps_min.text = String.format("%.1f", minFps)
        chart_fps_avg.text = String.format("%.1f", avgFps)
        chart_fps_low1.text = if (evalFpsData.isNotEmpty()) String.format("%.1f", low1Fps) else "--"
        chart_smooth_label.text = "≥${smoothThreshold.toInt()} FPS"
        chart_smooth_ratio.text = String.format("%.1f%%", smoothRatio)
        chart_duration.text = formatDurationText(durationSec)
        chart_power_avg.text = if (avgPowerW != null) String.format("%.2fW", avgPowerW) else "--"
        chart_efficiency.text = if (efficiency != null) String.format("%.1f", efficiency) else "--"
        chart_temp_max.text = String.format("%.1f°C", maxTemp)

        val uperfText = if (item.uperfStatus.isNullOrEmpty()) "历史记录（当时未采集）" else item.uperfStatus
        val asoptText = if (item.asoptStatus.isNullOrEmpty()) "历史记录（当时未采集）" else item.asoptStatus
        chart_diag_uperf.text = "Uperf 调度：$uperfText"
        chart_diag_asopt.text = "ASOPT 绑核：$asoptText"
        chart_diag_summary.text = buildHumanSummary(
            fpsData.size, activeFpsData.size, avgFps, low1Fps, smoothRatio, maxTemp, avgPowerW, cpuFreqData, totalJanks
        )

        chart_session_name.text = item.appName
        chart_session_time.text = SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(item.beginTime)
        chart_session.setSessionId(sessionId)
    }
}
