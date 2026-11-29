package com.omarea.vtools.popup

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.*
import android.view.WindowManager.LayoutParams
import android.widget.*
import com.omarea.Scene
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.library.permissions.NotificationListener
import com.omarea.library.shell.LocationHelper
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.store.SceneConfigStore
import com.omarea.store.SpfConfig
import com.omarea.utils.AccessibleServiceHelper
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch

/**
 * 弹窗辅助类
 *
 * @ClassName WindowUtils
 */
class FloatPowercfgSelector(context: Context) {
    private val mContext: Context = context.applicationContext
    private var mView: View? = null
    private var modeSwitcher = ModeSwitcher()

    /**
     * 显示弹出框
     *
     * @param context
     */
    fun open(packageName: String) {
        if (isShown!!) {
            return
        }

        if (!com.omarea.library.permissions.GeneralPermissions(this.mContext).ensureOverlayPermission()) {
            Scene.toast(mContext.getString(R.string.permission_float), Toast.LENGTH_LONG)
            return
        }

        // 获取WindowManager
        mWindowManager = mContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        this.mView = setUpView(mContext, packageName)

        val params = LayoutParams()
        params.type = LayoutParams.TYPE_APPLICATION_OVERLAY

        // 设置flag

        val flags = LayoutParams.FLAG_ALT_FOCUSABLE_IM
        flags.and(LayoutParams.FLAG_FULLSCREEN)
        // | LayoutParams.FLAG_NOT_FOCUSABLE;
        // 如果设置了LayoutParams.FLAG_NOT_FOCUSABLE，弹出的View收不到Back键的事件
        params.flags = flags
        // 不设置这个弹出框的透明遮罩显示为黑色
        params.format = PixelFormat.TRANSLUCENT
        // FLAG_NOT_TOUCH_MODAL不阻塞事件传递到后面的窗口
        // 设置 FLAG_NOT_FOCUSABLE 悬浮窗口较小时，后面的应用图标由不可长按变为可长按
        // 不设置这个flag的话，home页的划屏会有问题

        params.width = LayoutParams.MATCH_PARENT
        params.height = LayoutParams.MATCH_PARENT

        params.gravity = Gravity.CENTER
        params.windowAnimations = R.style.windowAnim

        try {
            mWindowManager!!.addView(mView, params)
            isShown = true
        } catch (ex: Exception) {
            isShown = false
            mView = null
            Scene.toast(mContext.getString(R.string.permission_float), Toast.LENGTH_LONG)
        }
    }

    /**
     * 隐藏弹出框
     */
    fun close() {
        if (isShown!! && null != this.mView) {
            try {
                mWindowManager?.removeView(mView)
            } catch (_: Exception) {
            }
            mView = null
            isShown = false
        }
    }

    /**
     * 重启辅助服务
     */
    private fun reStartService(app: String, mode: String, alreadyApplied: Boolean = false) {
        if (AccessibleServiceHelper().serviceRunning(mContext)) {
            EventBus.publish(EventType.SCENE_APP_CONFIG, HashMap<String, Any>().apply {
                put("app", app)
                put("mode", mode)
                put("alreadyApplied", alreadyApplied)
            })
        }
    }

    private fun saveAppConfig(context: Context, config: com.omarea.model.SceneConfigInfo) {
        val store = SceneConfigStore(context)
        try {
            store.setAppConfig(config)
        } finally {
            store.close()
        }
    }

    private fun setUpView(context: Context, packageName: String): View {
        val store = SceneConfigStore(context)
        val appConfig = store.getAppConfig(packageName)
        store.close()

        val globalSPF = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        val isNight = Scene.isSystemDarkMode(context) || globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_NIGHT_MODE, false)
        val themedContext = android.view.ContextThemeWrapper(
            context,
            if (isNight) R.style.AppThemeNight else R.style.AppThemeLight
        )

        val view = LayoutInflater.from(themedContext).inflate(R.layout.fw_powercfg_selector, null)
        val titleView = view.findViewById<TextView>(R.id.fw_title)
        val iconView = view.findViewById<ImageView>(R.id.fw_app_icon)

        val powerCfgSPF = context.getSharedPreferences(SpfConfig.POWER_CONFIG_SPF, Context.MODE_PRIVATE)
        val serviceRunning = AccessibleServiceHelper().serviceRunning(context)
        var dynamic = serviceRunning && globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DEFAULT)
        val defaultMode = globalSPF.getString(SpfConfig.GLOBAL_SPF_POWERCFG_FIRST_MODE, ModeSwitcher.BALANCE)
        var selectedMode = (if (dynamic) powerCfgSPF.getString(packageName, defaultMode) else ModeSwitcher.getCurrentPowerMode())!!
        val modeConfigCompleted = modeSwitcher.modeConfigCompleted()

        try {
            val pm = context.packageManager
            val packageInfo = pm.getPackageInfo(packageName, 0)
            titleView.text = packageInfo.applicationInfo?.loadLabel(pm)?.toString() ?: packageName
            val appIcon = packageInfo.applicationInfo?.loadIcon(pm)
            if (appIcon != null) {
                iconView.setImageDrawable(appIcon)
            }
        } catch (ex: Exception) {
            titleView.text = packageName
        }

        val btn_powersave = view.findViewById<TextView>(R.id.btn_powersave)
        val btn_defaultmode = view.findViewById<TextView>(R.id.btn_defaultmode)
        val btn_gamemode = view.findViewById<TextView>(R.id.btn_gamemode)
        val btn_fastmode = view.findViewById<TextView>(R.id.btn_fastmode)
        val btn_ignore = view.findViewById<TextView>(R.id.btn_ignore)

        val inactiveTextColor = if (isNight) 0xFFB0B7C3.toInt() else 0xFF555555.toInt()
        val accentTextColor = 0xFF4F90F7.toInt()

        val updateUI = Runnable {
            val inactiveBg = themedContext.getDrawable(R.drawable.bg_mode_chip_inactive)
            listOf(btn_powersave, btn_defaultmode, btn_gamemode, btn_fastmode, btn_ignore).forEach { btn ->
                btn.background = inactiveBg?.constantState?.newDrawable()?.mutate()
                btn.backgroundTintList = null
                btn.setTextColor(inactiveTextColor)
            }
            when (selectedMode) {
                ModeSwitcher.BALANCE -> {
                    btn_defaultmode.setBackgroundResource(R.drawable.powercfg_balance)
                    btn_defaultmode.setTextColor(Color.WHITE)
                }
                ModeSwitcher.PERFORMANCE -> {
                    btn_gamemode.setBackgroundResource(R.drawable.powercfg_performance)
                    btn_gamemode.setTextColor(Color.WHITE)
                }
                ModeSwitcher.POWERSAVE -> {
                    btn_powersave.setBackgroundResource(R.drawable.powercfg_powersave)
                    btn_powersave.setTextColor(Color.WHITE)
                }
                ModeSwitcher.FAST -> {
                    btn_fastmode.setBackgroundResource(R.drawable.powercfg_fast)
                    btn_fastmode.setTextColor(Color.WHITE)
                }
                ModeSwitcher.IGONED -> {
                    btn_ignore.setBackgroundResource(R.drawable.bg_icon_badge_accent)
                    btn_ignore.setTextColor(Color.WHITE)
                }
            }
        }

        var lastConfirmedMode = selectedMode
        val applyMode: () -> Unit = {
            updateUI.run()
            val targetMode = selectedMode
            val isDynamic = dynamic
            val gen = modeSwitchGen.incrementAndGet()
            val hadPrevMode = powerCfgSPF.contains(packageName)
            val prevSpfMode = powerCfgSPF.getString(packageName, null)
            if (isDynamic && !packageName.equals(context.packageName)) {
                if (targetMode == defaultMode) {
                    powerCfgSPF.edit().remove(packageName).apply()
                } else {
                    powerCfgSPF.edit().putString(packageName, targetMode).apply()
                }
            }
            modeSwitchExecutor.execute {
                if (modeSwitchGen.get() != gen) {
                    return@execute
                }
                val outcome = modeSwitcher.applyPowercfgMode(targetMode, packageName).outcome
                if (outcome == ModeSwitcher.ApplyOutcome.FAILED) {
                    if (modeSwitchGen.get() == gen) {
                        val rollbackMode = lastConfirmedMode
                        if (isDynamic && !packageName.equals(context.packageName)) {
                            powerCfgSPF.edit().apply {
                                if (rollbackMode == defaultMode) {
                                    remove(packageName)
                                } else if (hadPrevMode && prevSpfMode != null && rollbackMode == prevSpfMode) {
                                    putString(packageName, prevSpfMode)
                                } else {
                                    putString(packageName, rollbackMode)
                                }
                            }.apply()
                        }
                        view.post {
                            if (modeSwitchGen.get() == gen) {
                                selectedMode = rollbackMode
                                updateUI.run()
                            }
                            com.omarea.common.ui.AppToast.show(context, "调度切换失败", Toast.LENGTH_SHORT)
                        }
                    }
                    return@execute
                }
                lastConfirmedMode = targetMode
                if (outcome == ModeSwitcher.ApplyOutcome.RETRYING) {
                    view.post {
                        com.omarea.common.ui.AppToast.show(context, "调度模式正在应用", Toast.LENGTH_SHORT)
                    }
                }
                if (isDynamic && modeSwitchGen.get() == gen) {
                    if (!packageName.equals(context.packageName)) {
                        reStartService(packageName, targetMode, alreadyApplied = true)
                    }
                    EventBus.publish(EventType.SCENE_MODE_ACTION)
                }
            }
        }

        // 性能调节（动态响应）
        view.findViewById<CompoundButton>(R.id.fw_dynamic_state).run {
            isChecked = dynamic
            isEnabled = serviceRunning && modeConfigCompleted
            setOnClickListener {
                globalSPF.edit().putBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, (it as Switch).isChecked).apply()
                EventBus.publish(EventType.SCENE_CONFIG)
                dynamic = isChecked

                btn_ignore.visibility = if (dynamic) View.VISIBLE else View.GONE

                if (dynamic) {
                    val mode = powerCfgSPF.getString(packageName, defaultMode)
                    if (mode != null && selectedMode != mode) {
                        selectedMode = mode
                        applyMode()
                    }
                } else {
                    selectedMode = ModeSwitcher.getCurrentPowerMode()
                    lastConfirmedMode = selectedMode
                    updateUI.run()
                }
            }
        }
        btn_ignore.visibility = if (dynamic) View.VISIBLE else View.GONE

        // 震动与轻触缩放反馈（直接在UI线程触发，避免后台延迟）
        val hapticFeedback: (View) -> Unit = { target ->
            target.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                target.animate().cancel()
                target.scaleX = 0.96f
                target.scaleY = 0.96f
                target.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
            }
        }

        setupRefreshRateSlider(view, context)

        if (modeConfigCompleted) {
            btn_powersave.setOnClickListener {
                hapticFeedback(it)
                selectedMode = ModeSwitcher.POWERSAVE
                applyMode()
            }
            btn_defaultmode.setOnClickListener {
                hapticFeedback(it)
                selectedMode = ModeSwitcher.BALANCE
                applyMode()
            }
            btn_gamemode.setOnClickListener {
                hapticFeedback(it)
                selectedMode = ModeSwitcher.PERFORMANCE
                applyMode()
            }
            btn_fastmode.setOnClickListener {
                hapticFeedback(it)
                selectedMode = ModeSwitcher.FAST
                applyMode()
            }
            btn_ignore.setOnClickListener {
                hapticFeedback(it)
                if (dynamic) {
                    if (selectedMode != ModeSwitcher.IGONED) {
                        selectedMode = ModeSwitcher.IGONED
                        applyMode()
                        com.omarea.common.ui.AppToast.show(context, "请返回桌面后重新打开当前活动应用，以便使配置生效~", Toast.LENGTH_LONG)
                    }
                } else {
                    com.omarea.common.ui.AppToast.show(context, "此选项只能在开启【动态响应】时，对单个应用设置~", Toast.LENGTH_LONG)
                }
            }
        }

        val mutedColor = if (isNight) 0xFF8E95A2.toInt() else 0xFF777E8C.toInt()
        val renderToggleItem: (View, ImageView, TextView, Boolean) -> Unit = { container, icon, label, checked ->
            if (checked) {
                container.setBackgroundResource(R.drawable.bg_toggle_chip_active)
                icon.imageTintList = android.content.res.ColorStateList.valueOf(accentTextColor)
                label.setTextColor(accentTextColor)
            } else {
                container.background = null
                icon.imageTintList = android.content.res.ColorStateList.valueOf(mutedColor)
                label.setTextColor(mutedColor)
            }
        }

        // 独立亮度
        val fw_app_light = view.findViewById<View>(R.id.fw_app_light)
        val fw_app_light_icon = view.findViewById<ImageView>(R.id.fw_app_light_icon)
        val fw_app_light_text = view.findViewById<TextView>(R.id.fw_app_light_text)
        renderToggleItem(fw_app_light, fw_app_light_icon, fw_app_light_text, appConfig.aloneLight)
        fw_app_light.setOnClickListener {
            hapticFeedback(it)
            appConfig.aloneLight = !appConfig.aloneLight
            renderToggleItem(fw_app_light, fw_app_light_icon, fw_app_light_text, appConfig.aloneLight)
            GlobalScope.launch(Dispatchers.IO) {
                saveAppConfig(context, appConfig)
                notifyAppConfigChanged(packageName)
            }
        }

        // 禁止通知
        val fw_app_dis_notice = view.findViewById<View>(R.id.fw_app_dis_notice)
        val fw_app_dis_notice_icon = view.findViewById<ImageView>(R.id.fw_app_dis_notice_icon)
        val fw_app_dis_notice_text = view.findViewById<TextView>(R.id.fw_app_dis_notice_text)
        renderToggleItem(fw_app_dis_notice, fw_app_dis_notice_icon, fw_app_dis_notice_text, appConfig.disNotice)
        fw_app_dis_notice.setOnClickListener {
            hapticFeedback(it)
            val nextChecked = !appConfig.disNotice
            if (nextChecked && !NotificationListener().getPermission(context)) {
                NotificationListener().setPermission(context)
                com.omarea.common.ui.AppToast.show(context, context.getString(R.string.scene_need_notic_listing), Toast.LENGTH_SHORT)
                return@setOnClickListener
            }
            appConfig.disNotice = nextChecked
            renderToggleItem(fw_app_dis_notice, fw_app_dis_notice_icon, fw_app_dis_notice_text, nextChecked)
            GlobalScope.launch(Dispatchers.IO) {
                saveAppConfig(context, appConfig)
                notifyAppConfigChanged(packageName)
            }
        }

        // GPS开关
        val fw_app_gps = view.findViewById<View>(R.id.fw_app_gps)
        val fw_app_gps_icon = view.findViewById<ImageView>(R.id.fw_app_gps_icon)
        val fw_app_gps_text = view.findViewById<TextView>(R.id.fw_app_gps_text)
        renderToggleItem(fw_app_gps, fw_app_gps_icon, fw_app_gps_text, appConfig.gpsOn)
        fw_app_gps.setOnClickListener {
            hapticFeedback(it)
            val nextChecked = !appConfig.gpsOn
            appConfig.gpsOn = nextChecked
            renderToggleItem(fw_app_gps, fw_app_gps_icon, fw_app_gps_text, nextChecked)
            GlobalScope.launch(Dispatchers.IO) {
                saveAppConfig(context, appConfig)
                if (nextChecked) {
                    LocationHelper().enableGPS()
                } else {
                    LocationHelper().disableGPS()
                }
                notifyAppConfigChanged(packageName)
            }
        }

        // 设置悬浮窗状态
        setDialogState(view)

        // 设置监视器开关按钮
        setMonitor(view, isNight)

        if (!serviceRunning || packageName.equals(context.packageName)) {
            fw_app_light.isEnabled = false
            fw_app_dis_notice.isEnabled = false
            fw_app_gps.isEnabled = false
            fw_app_light.alpha = 0.45f
            fw_app_dis_notice.alpha = 0.45f
            fw_app_gps.alpha = 0.45f
        }


        updateUI.run()
        return view
    }

    // 设置悬浮窗状态
    private fun setDialogState (view: View) {
        // 点击窗口外部区域可消除
        // 这点的实现主要将悬浮窗设置为全屏大小，外层有个透明背景，中间一部分视为内容区域
        // 所以点击内容区域外部视为点击悬浮窗外部
        val popupWindowView = view.findViewById<View>(R.id.popup_window)// 非透明的内容区域

        view.setOnTouchListener { v, event ->
            val x = event.x.toInt()
            val y = event.y.toInt()
            val rect = Rect()
            popupWindowView.getGlobalVisibleRect(rect)
            if (!rect.contains(x, y)) {
                close()
            }
            false
        }

        // 点击back键可消除
        view.setOnKeyListener { v, keyCode, event ->
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    close()
                    true
                }
                else -> false
            }
        }

        view.findViewById<ImageButton>(R.id.fw_float_close).setOnClickListener {
            close()
        }
    }

    // 设置监视器开关按钮
    private fun setMonitor(view: View, isNight: Boolean) {
        val inactiveTint = if (isNight) 0xFFB0B7C3.toInt() else 0xFF555555.toInt()
        val applyBtnState: (ImageButton, Boolean) -> Unit = { btn, active ->
            btn.setBackgroundResource(if (active) R.drawable.bg_icon_badge_accent else R.drawable.bg_mode_chip_inactive)
            btn.imageTintList = android.content.res.ColorStateList.valueOf(if (active) Color.WHITE else inactiveTint)
        }

        // 性能监视悬浮窗开关
        view.findViewById<ImageButton>(R.id.fw_float_monitor).run {
            applyBtnState(this, FloatMonitor.show == true)
            setOnClickListener {
                val nextActive = FloatMonitor.show != true
                if (nextActive) {
                    FloatMonitor(mContext).showPopupWindow()
                } else {
                    FloatMonitor(mContext).hidePopupWindow()
                }
                applyBtnState(this, FloatMonitor.show == true)
            }
        }

        // mini监视悬浮窗开关
        view.findViewById<ImageButton>(R.id.fw_float_monitor_mini).run {
            applyBtnState(this, FloatMonitorMini.show == true)
            setOnClickListener {
                val nextActive = FloatMonitorMini.show != true
                if (nextActive) {
                    FloatMonitorMini(mContext).showPopupWindow()
                } else {
                    FloatMonitorMini(mContext).hidePopupWindow()
                }
                applyBtnState(this, FloatMonitorMini.show == true)
            }
        }

        // 进程管理器
        view.findViewById<ImageButton>(R.id.fw_float_task).run {
            applyBtnState(this, FloatTaskManager.show)
            setOnClickListener {
                if (FloatTaskManager.show) {
                    FloatTaskManager(mContext).hidePopupWindow()
                } else {
                    val floatTaskManager = FloatTaskManager(mContext)
                    if (floatTaskManager.supported) {
                        floatTaskManager.showPopupWindow()
                    } else {
                        Scene.toast(mContext.getString(R.string.monitor_process_unsupported), Toast.LENGTH_SHORT)
                    }
                }
                applyBtnState(this, FloatTaskManager.show)
            }
        }

        // FPS 监视悬浮窗开关
        view.findViewById<ImageButton>(R.id.fw_float_fps).run {
            applyBtnState(this, FloatFpsWatch.show == true)
            setOnClickListener {
                if (FloatFpsWatch.show == true) {
                    FloatFpsWatch(mContext).hidePopupWindow()
                } else {
                    FloatFpsWatch(mContext).showPopupWindow()
                }
                applyBtnState(this, FloatFpsWatch.show == true)
            }
        }
    }

    private fun setupRefreshRateSlider(view: View, context: Context) {
        val slider = view.findViewById<com.omarea.ui.TickSlider?>(R.id.fw_rr_slider) ?: return
        val rrValueText = view.findViewById<TextView?>(R.id.fw_rr_value)
        val rates = ArrayList<Int>()
        var currentHz = 60
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val display = wm?.defaultDisplay
            if (display != null) {
                val activeMode = display.mode
                val activeW = activeMode.physicalWidth
                val activeH = activeMode.physicalHeight
                currentHz = Math.round(display.refreshRate)
                val uniq = LinkedHashSet<Int>()
                for (m in display.supportedModes) {
                    if (m.physicalWidth == activeW && m.physicalHeight == activeH) {
                        val hz = Math.round(m.refreshRate)
                        if (hz >= 30) uniq.add(hz)
                    }
                }
                rates.addAll(uniq.sorted())
            }
        } catch (_: Throwable) {
        }
        if (rates.size < 2) {
            view.findViewById<View?>(R.id.fw_rr_wrap)?.visibility = View.GONE
            return
        }
        val labels = rates.map { it.toString() }
        var bestIdx = 0
        var bestDiff = Int.MAX_VALUE
        for (i in rates.indices) {
            val diff = Math.abs(rates[i] - currentHz)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        rrValueText?.text = "${rates[bestIdx]} Hz"
        slider.showLabels = false
        slider.setOptions(labels)
        slider.setSelectedIndex(bestIdx, animate = false)
        slider.onPreviewListener = { index ->
            if (index in rates.indices) {
                rrValueText?.text = "${rates[index]} Hz"
            }
        }
        slider.setOnSelectListener(object : com.omarea.ui.TickSlider.OnSelectListener {
            override fun onSelect(index: Int) {
                if (index !in rates.indices) return
                val targetHz = rates[index]
                rrValueText?.text = "$targetHz Hz"
                GlobalScope.launch(Dispatchers.IO) {
                    com.omarea.common.shell.KeepShellPublic.doCmdSync(
                        "settings put system min_refresh_rate $targetHz\nsettings put system peak_refresh_rate $targetHz"
                    )
                }
            }
        })
    }

    private fun notifyAppConfigChanged(app: String) {
        EventBus.publish(EventType.SCENE_APP_CONFIG, HashMap<String, Any>().apply {
            put("app", app)
        })
    }

    companion object {
        private var mWindowManager: WindowManager? = null
        var isShown: Boolean? = false
        private val modeSwitchGen = java.util.concurrent.atomic.AtomicInteger(0)
        private val modeSwitchExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    }
}