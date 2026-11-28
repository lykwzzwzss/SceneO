package com.omarea.vtools.fragments

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.animation.ArgbEvaluator
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.omarea.Scene
import com.omarea.common.shared.FilePathResolver
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.ui.DialogHelper
import com.omarea.common.ui.ThemeMode
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.krscript.model.PageNode
import com.omarea.library.shell.ThermalDisguise
import com.omarea.permissions.CheckRootStatus
import com.omarea.scene_mode.CpuConfigInstaller
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.store.SpfConfig
import com.omarea.utils.AccessibleServiceHelper
import com.omarea.vtools.R
import com.omarea.vtools.activities.*
import com.projectkr.shell.OpenPageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.util.*

class FragmentCpuModes : Fragment() {
    private val config_author: android.widget.TextView get() = view!!.findViewById(R.id.config_author)
    private val config_author_icon: android.widget.ImageButton get() = view!!.findViewById(R.id.config_author_icon)
    private val cpu_config_p0: android.widget.LinearLayout get() = view!!.findViewById(R.id.cpu_config_p0)
    private val cpu_config_p1: android.widget.LinearLayout get() = view!!.findViewById(R.id.cpu_config_p1)
    private val cpu_config_p2: android.widget.LinearLayout get() = view!!.findViewById(R.id.cpu_config_p2)
    private val cpu_config_p3: android.widget.LinearLayout get() = view!!.findViewById(R.id.cpu_config_p3)
    private val nav_scene_service_not_active: android.widget.LinearLayout get() = view!!.findViewById(R.id.nav_scene_service_not_active)
    private val dynamic_control: android.widget.Switch get() = view!!.findViewById(R.id.dynamic_control)
    private val dynamic_control_opts: android.widget.RelativeLayout get() = view!!.findViewById(R.id.dynamic_control_opts)
    private val dynamic_control_opts2: com.omarea.ui.UMExpandLayout get() = view!!.findViewById(R.id.dynamic_control_opts2)
    private val first_mode: android.widget.Spinner get() = view!!.findViewById(R.id.first_mode)
    private val sleep_mode: android.widget.Spinner get() = view!!.findViewById(R.id.sleep_mode)
    private val strict_mode: android.widget.Switch get() = view!!.findViewById(R.id.strict_mode)
    private val delay_switch: android.widget.Switch get() = view!!.findViewById(R.id.delay_switch)
    private val dynamic_control_toggle: android.widget.ImageView get() = view!!.findViewById(R.id.dynamic_control_toggle)
    private val extreme_performance: android.widget.LinearLayout get() = view!!.findViewById(R.id.extreme_performance)
    private val extreme_performance_on: android.widget.Switch get() = view!!.findViewById(R.id.extreme_performance_on)
    private val nav_battery_stats: android.widget.LinearLayout get() = view!!.findViewById(R.id.nav_battery_stats)
    private val nav_app_scene: android.widget.LinearLayout get() = view!!.findViewById(R.id.nav_app_scene)
    private val nav_skip_ad: android.widget.LinearLayout get() = view!!.findViewById(R.id.nav_skip_ad)
    private val nav_more: android.widget.LinearLayout get() = view!!.findViewById(R.id.nav_more)
    private val nav_thermal: android.widget.TextView get() = view!!.findViewById(R.id.nav_thermal)
    private val nav_processes: android.widget.TextView get() = view!!.findViewById(R.id.nav_processes)
    private val nav_freeze: android.widget.TextView get() = view!!.findViewById(R.id.nav_freeze)
    private var author: String = ""
    private var configFileInstalled: Boolean = false
    private var confirmedMode = ""
    private var pendingMode: String? = null
    private var modeJob: Job? = null
    private var refreshJob: Job? = null
    private var lastAppliedState: TunerState? = null
    private var hasPendingFirstFade = false
    private var pagerReady = false
    private var initialConfigChecked = false
    private val modeDescriptions = mutableMapOf<Int, CharSequence>()
    private val activeCards = mutableMapOf<Int, Boolean>()
    private val cardAnimators = mutableMapOf<Int, ValueAnimator>()
    private lateinit var modeSwitcher: ModeSwitcher
    private lateinit var globalSPF: SharedPreferences
    private var themeMode: ThemeMode = ThemeMode()

    companion object {
        fun createPage(themeMode: ThemeMode): Fragment {
            val fragment = FragmentCpuModes()
            fragment.themeMode = themeMode;
            return fragment
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?,
                              savedInstanceState: Bundle?): View? =
            inflater.inflate(R.layout.fragment_cpu_modes, container, false)

    private fun startService() {
        val act = activity ?: return
        val appCtx = act.applicationContext
        val helper = AccessibleServiceHelper()
        if (CheckRootStatus.lastCheckResult) {
            Thread {
                helper.startSceneModeService(appCtx)
                try {
                    Thread.sleep(250)
                } catch (_: InterruptedException) {
                }
                act.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    if (helper.serviceRunning(appCtx)) {
                        if (view != null) updateState()
                        Scene.toast("已通过Root自动开启辅助服务", Toast.LENGTH_SHORT)
                    } else {
                        openAccessibilitySettings()
                    }
                }
            }.start()
        } else {
            openAccessibilitySettings()
        }
    }

    private fun openAccessibilitySettings() {
        val ctx = context ?: return
        AccessibleServiceHelper().stopSceneModeService(ctx.applicationContext)
        Scene.toast(getString(R.string.accessibility_please_activate), Toast.LENGTH_SHORT)
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        globalSPF = context!!.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        modeSwitcher = ModeSwitcher()

        bindMode(cpu_config_p0, ModeSwitcher.POWERSAVE)
        bindMode(cpu_config_p1, ModeSwitcher.BALANCE)
        bindMode(cpu_config_p2, ModeSwitcher.PERFORMANCE)
        bindMode(cpu_config_p3, ModeSwitcher.FAST)

        val cached = loadTunerSnapshot()
        if (cached != null) {
            applyTunerStateToUi(cached, animate = false)
            hasPendingFirstFade = false
        } else {
            updateModeCards(animate = false)
            (dynamic_control_opts as? com.omarea.ui.UMExpandLayout)?.initExpand(false)
            view.alpha = 0f
            hasPendingFirstFade = true
        }

        dynamic_control.setOnClickListener {
            val value = (it as Switch).isChecked
            if (value && !(modeSwitcher.modeConfigCompleted())) {
                it.isChecked = false
                DialogHelper.alert(context!!, getString(R.string.sorry), getString(R.string.schedule_unfinished))
            } else if (value && !AccessibleServiceHelper().serviceRunning(context!!)) {
                it.isChecked = false
                startService()
            } else {
                globalSPF.edit().putBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, value).apply()
                reStartService()
            }
        }
        dynamic_control_opts2.initExpand(false)
        dynamic_control.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) (dynamic_control_opts as? com.omarea.ui.UMExpandLayout)?.expand() else (dynamic_control_opts as? com.omarea.ui.UMExpandLayout)?.collapse()
            updateModeCards(animate = true)
        }
        dynamic_control_toggle.setOnClickListener {
            dynamic_control_opts2.toggleExpand()
            it.animate().rotation(if (dynamic_control_opts2.isExpand) 180f else 0f)
                .setDuration(150).start()
        }

        strict_mode.isChecked = globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_STRICT, false)
        strict_mode.setOnClickListener {
            val checked = (it as CompoundButton).isChecked
            globalSPF.edit().putBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_STRICT, checked).apply()
        }

        delay_switch.isChecked = globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DELAY, false)
        delay_switch.setOnClickListener {
            val checked = (it as CompoundButton).isChecked
            globalSPF.edit().putBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DELAY, checked).apply()
        }

        first_mode.run {
            when (globalSPF.getString(SpfConfig.GLOBAL_SPF_POWERCFG_FIRST_MODE, ModeSwitcher.BALANCE)) {
                ModeSwitcher.POWERSAVE -> setSelection(0)
                ModeSwitcher.BALANCE -> setSelection(1)
                ModeSwitcher.PERFORMANCE -> setSelection(2)
                ModeSwitcher.FAST -> setSelection(3)
                ModeSwitcher.IGONED -> setSelection(4)
            }

            onItemSelectedListener = ModeOnItemSelectedListener(globalSPF) {
                reStartService()
            }
        }

        sleep_mode.run {
            when (globalSPF.getString(SpfConfig.GLOBAL_SPF_POWERCFG_SLEEP_MODE, ModeSwitcher.POWERSAVE)) {
                ModeSwitcher.POWERSAVE -> setSelection(0)
                ModeSwitcher.BALANCE -> setSelection(1)
                ModeSwitcher.PERFORMANCE -> setSelection(2)
                ModeSwitcher.IGONED -> setSelection(3)
            }
            onItemSelectedListener = ModeOnItemSelectedListener2(globalSPF) {
            }
        }

        val sourceClick = object : View.OnClickListener {
            override fun onClick(it: View) {
                chooseConfigSource()
            }
        }
        config_author_icon.setOnClickListener(sourceClick)
        config_author.setOnClickListener(sourceClick)

        nav_battery_stats.setOnClickListener {
            val intent = Intent(context, ActivityPowerUtilization::class.java)
            startActivity(intent)
        }
        nav_app_scene.setOnClickListener {
            if (!AccessibleServiceHelper().serviceRunning(context!!)) {
                startService()
            } else if (dynamic_control.isChecked) {
                val intent = Intent(context, ActivityAppConfig2::class.java)
                startActivity(intent)
            } else {
                DialogHelper.warning(
                        activity!!,
                        getString(R.string.please_notice),
                        getString(R.string.schedule_dynamic_off), {
                    val intent = Intent(context, ActivityAppConfig2::class.java)
                    startActivity(intent)
                })
            }
        }
        // 激活辅助服务按钮
        nav_scene_service_not_active.setOnClickListener {
            startService()
        }
        // 自动跳过广告
        nav_skip_ad.setOnClickListener {
            if (AccessibleServiceHelper().serviceRunning(context!!)) {
                val intent = Intent(context, ActivityAutoClick::class.java)
                startActivity(intent)
            } else {
                startService()
            }
        }
        if (CheckRootStatus.lastCheckResult) {
            nav_more.visibility = View.VISIBLE
            if (Build.MANUFACTURER.toLowerCase(Locale.getDefault()) == "xiaomi") {
                nav_thermal.setOnClickListener {
                    val pageNode = PageNode("").apply {
                        title = "MIUI专属"
                        pageConfigPath = "file:///android_asset/kr-script/miui/miui.xml"
                    }
                    OpenPageHelper(activity!!).openPage(pageNode)
                }
            } else {
                nav_thermal.visibility = View.GONE
            }
            nav_processes.setOnClickListener {
                val intent = Intent(context, ActivityProcess::class.java)
                startActivity(intent)
            }
            nav_freeze.setOnClickListener {
                if (AccessibleServiceHelper().serviceRunning(context!!)) {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.setClassName(
                        "com.omarea.vtools", "com.omarea.vtools.activities.ActivityFreezeApps2"
                    )
                    startActivity(intent)
                } else {
                    startService()
                }
            }
        }

        extreme_performance.visibility = View.GONE
        extreme_performance_on.setOnClickListener {
            val isChecked = (it as CompoundButton).isChecked
            if (isChecked) {
                ThermalDisguise().disableMessage()
            } else {
                ThermalDisguise().resumeMessage()
            }
        }
    }

    // 选择配置来源
    private fun chooseConfigSource() {
        val view = layoutInflater.inflate(R.layout.dialog_powercfg_source, null)
        val dialog = DialogHelper.customDialog(activity!!, view)

        val conservative = view.findViewById<View>(R.id.source_official_conservative)
        val active = view.findViewById<View>(R.id.source_official_active)

        conservative.setOnClickListener {
            dialog.dismiss()
            openUrl("https://github.com/yc9559/uperf/releases/latest")
        }
        active.setOnClickListener {
            dialog.dismiss()
            openUrl("https://github.com/yinwanxi/Uperf-Game-Turbo/releases/latest")
        }

        view.findViewById<View>(R.id.source_import).setOnClickListener {
            chooseLocalConfig()
            dialog.dismiss()
        }
        view.findViewById<View>(R.id.source_download).setOnClickListener {
            getOnlineConfig()
            dialog.dismiss()
        }
        view.findViewById<View>(R.id.source_custom).setOnClickListener {
            dialog.dismiss()
            if (outsideOverrode()) {
                DialogHelper.warning(
                        activity!!,
                        getString(R.string.make_choice),
                        getString(R.string.schedule_remove_outside),
                        {
                            configInstaller.removeOutsideConfig()
                            globalSPF.edit().putString(SpfConfig.GLOBAL_SPF_PROFILE_SOURCE, ModeSwitcher.SOURCE_SCENE_CUSTOM).apply()
                            reStartService()
                            updateState()
                        })
            } else {
                globalSPF.edit().putString(SpfConfig.GLOBAL_SPF_PROFILE_SOURCE, ModeSwitcher.SOURCE_SCENE_CUSTOM).apply()
                updateState()
            }
        }
    }

    private class ModeOnItemSelectedListener(private var globalSPF: SharedPreferences, private var runnable: Runnable) : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>?) {
        }

        @SuppressLint("ApplySharedPref")
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            var mode = ModeSwitcher.DEFAULT
            when (position) {
                0 -> mode = ModeSwitcher.POWERSAVE
                1 -> mode = ModeSwitcher.BALANCE
                2 -> mode = ModeSwitcher.PERFORMANCE
                3 -> mode = ModeSwitcher.FAST
                4 -> mode = ModeSwitcher.IGONED
            }
            if (globalSPF.getString(SpfConfig.GLOBAL_SPF_POWERCFG_FIRST_MODE, ModeSwitcher.DEFAULT) != mode) {
                globalSPF.edit().putString(SpfConfig.GLOBAL_SPF_POWERCFG_FIRST_MODE, mode).commit()
                runnable.run()
            }
        }
    }

    private class ModeOnItemSelectedListener2(private var globalSPF: SharedPreferences, private var runnable: Runnable) : AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: AdapterView<*>?) {
        }

        @SuppressLint("ApplySharedPref")
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            var mode = ModeSwitcher.POWERSAVE
            when (position) {
                0 -> mode = ModeSwitcher.POWERSAVE
                1 -> mode = ModeSwitcher.BALANCE
                2 -> mode = ModeSwitcher.PERFORMANCE
                3 -> mode = ModeSwitcher.IGONED
            }
            if (globalSPF.getString(SpfConfig.GLOBAL_SPF_POWERCFG_SLEEP_MODE, ModeSwitcher.POWERSAVE) != mode) {
                globalSPF.edit().putString(SpfConfig.GLOBAL_SPF_POWERCFG_SLEEP_MODE, mode).commit()
                runnable.run()
            }
        }
    }

    private fun isDynamicModeActive(): Boolean {
        return view != null && dynamic_control.isChecked
    }

    private fun bindMode(button: View, mode: String) {
        button.setOnClickListener {
            if (isDynamicModeActive()) return@setOnClickListener
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                it.animate().cancel()
                it.scaleX = 0.965f
                it.scaleY = 0.965f
                it.animate().scaleX(1f).scaleY(1f).setDuration(110L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }
            queueMode(mode)
        }
    }

    private fun queueMode(mode: String) {
        if (!pagerReady || !configFileInstalled || isDynamicModeActive() || (pendingMode == null && confirmedMode == mode)) return
        val owner = viewLifecycleOwner
        val packageName = requireContext().packageName
        val previousConfirmed = confirmedMode
        pendingMode = mode
        confirmedMode = mode
        updateModeCards(animate = true)
        if (modeJob?.isActive == true) return

        modeJob = owner.lifecycleScope.launch {
            while (true) {
                val requestedMode = pendingMode ?: break
                val applied = withContext(Dispatchers.IO) {
                    try {
                        modeSwitcher.applyPowercfgMode(requestedMode, packageName)
                    } catch (error: Exception) {
                        android.util.Log.w("FragmentCpuModes", "Mode apply failed", error)
                        false
                    }
                }
                if (!applied) {
                    confirmedMode = previousConfirmed
                } else {
                    confirmedMode = requestedMode
                }
                if (pendingMode != requestedMode) continue

                pendingMode = null
                if (pagerReady) {
                    updateModeCards(animate = true)
                    if (!applied) Scene.toast(R.string.schedule_apply_failed, Toast.LENGTH_SHORT)
                }
            }
            if (pagerReady) updateState()
        }
    }

    internal fun setPagerReady(ready: Boolean) {
        if (pagerReady == ready || (ready && (view == null || !isResumed))) return
        pagerReady = ready
        if (ready) {
            updateModeCards()
            updateState()
        } else {
            refreshJob?.cancel()
        }
    }

    private data class TunerState(
        val source: String,
        val sourceName: String,
        val installed: Boolean,
        val mode: String,
        val serviceRunning: Boolean,
        val dynamic: Boolean,
        val disableInvalidDynamic: Boolean,
        val thermalSupported: Boolean,
        val thermalDisabled: Boolean
    )

    private fun loadTunerSnapshot(): TunerState? {
        val ctx = context ?: return null
        val spf = ctx.getSharedPreferences("tuner_ui_cache", Context.MODE_PRIVATE)
        if (!spf.getBoolean("has_cache", false)) return null
        return TunerState(
            source = spf.getString("source", "") ?: "",
            sourceName = spf.getString("sourceName", "") ?: "",
            installed = spf.getBoolean("installed", false),
            mode = spf.getString("mode", "") ?: "",
            serviceRunning = spf.getBoolean("serviceRunning", false),
            dynamic = spf.getBoolean("dynamic", false),
            disableInvalidDynamic = false,
            thermalSupported = spf.getBoolean("thermalSupported", false),
            thermalDisabled = spf.getBoolean("thermalDisabled", false)
        )
    }

    private fun saveTunerSnapshot(state: TunerState) {
        val ctx = context ?: return
        ctx.getSharedPreferences("tuner_ui_cache", Context.MODE_PRIVATE).edit()
            .putBoolean("has_cache", true)
            .putString("source", state.source)
            .putString("sourceName", state.sourceName)
            .putBoolean("installed", state.installed)
            .putString("mode", state.mode)
            .putBoolean("serviceRunning", state.serviceRunning)
            .putBoolean("dynamic", state.dynamic)
            .putBoolean("thermalSupported", state.thermalSupported)
            .putBoolean("thermalDisabled", state.thermalDisabled)
            .apply()
    }

    private fun applyTunerStateToUi(state: TunerState, animate: Boolean) {
        lastAppliedState = state
        author = state.source
        configFileInstalled = state.installed
        confirmedMode = state.mode
        config_author.text = state.sourceName
        val dynamicChecked = state.dynamic && state.serviceRunning
        dynamic_control.isChecked = dynamicChecked
        (dynamic_control_opts as? com.omarea.ui.UMExpandLayout)?.initExpand(dynamicChecked)
        updateModeCards(animate = animate)
        nav_scene_service_not_active.visibility = if (state.serviceRunning) View.GONE else View.VISIBLE
        extreme_performance.visibility = if (state.thermalSupported) View.VISIBLE else View.GONE
        extreme_performance_on.isChecked = state.thermalDisabled
    }

    private fun updateState() {
        if (!pagerReady || view == null || pendingMode != null) return
        refreshJob?.cancel()
        val context = requireContext().applicationContext
        val checkConfig = !initialConfigChecked
        refreshJob = viewLifecycleOwner.lifecycleScope.launch {
            val state = try {
                withContext(Dispatchers.IO) { readTunerState(context, checkConfig) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("FragmentCpuModes", "Unable to refresh tuner", error)
                return@launch
            }
            if (!pagerReady || pendingMode != null) return@launch
            initialConfigChecked = true
            saveTunerSnapshot(state)
            val prevAuthor = author
            val authorChanged = prevAuthor.isNotEmpty() && prevAuthor != state.source
            if (lastAppliedState != state) {
                applyTunerStateToUi(state, animate = !hasPendingFirstFade)
            }
            if (hasPendingFirstFade) {
                hasPendingFirstFade = false
                view?.animate()?.alpha(1f)?.setDuration(150)?.start()
            }
            if (dynamic_control.isChecked && authorChanged && !state.disableInvalidDynamic) reStartService()
        }
    }

    private fun readTunerState(context: Context, checkConfig: Boolean): TunerState {
        val root = CheckRootStatus.lastCheckResult
        val existingSource = ModeSwitcher.getCurrentSource()
        if (checkConfig && root && existingSource == ModeSwitcher.SOURCE_NONE &&
            !modeSwitcher.hasCustomModes() && configInstaller.dynamicSupport(context) &&
            configInstaller.installOfficialConfig(context, preserveCustomModes = true)
        ) {
            Scene.post { reStartService() }
        }
        val source = ModeSwitcher.getCurrentSource()
        val installed = (source == ModeSwitcher.SOURCE_OUTSIDE && configInstaller.outsideConfigInstalled()) ||
                    configInstaller.insideConfigInstalled() ||
                    source == ModeSwitcher.SOURCE_SCENE_CUSTOM
        val dynamic = globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DEFAULT)
        val invalid = root && dynamic && !modeSwitcher.modeConfigCompleted()
        if (invalid) {
                    globalSPF.edit().putBoolean(SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL, false).apply()
                    Scene.post { reStartService() }
        }
        val thermal = ThermalDisguise()
        val supported = root && thermal.supported()
        return TunerState(
                    source, ModeSwitcher.getCurrentSourceName(source), installed,
                    if (root && installed) ModeSwitcher.getCurrentPowerMode() else "",
                    AccessibleServiceHelper().serviceRunning(context), dynamic && !invalid,
                    invalid, supported, supported && thermal.isDisabled()
        )
    }

    private fun updateModeCards(animate: Boolean = false) {
        updateState(cpu_config_p0, ModeSwitcher.POWERSAVE, animate)
        updateState(cpu_config_p1, ModeSwitcher.BALANCE, animate)
        updateState(cpu_config_p2, ModeSwitcher.PERFORMANCE, animate)
        updateState(cpu_config_p3, ModeSwitcher.FAST, animate)
    }
    private fun updateState(button: View, mode: String, animate: Boolean) {
        val manualEnabled = configFileInstalled && !isDynamicModeActive()
        val active = manualEnabled && confirmedMode == mode
        button.isEnabled = manualEnabled
        button.isClickable = manualEnabled
        button.alpha = if (manualEnabled) 1f else 0.45f

        val (activeFillRes, tintColor) = when (mode) {
            ModeSwitcher.POWERSAVE -> R.color.color_powersave to 0xFF0088CC.toInt()
            ModeSwitcher.BALANCE -> R.color.color_balance to 0xFF00A37A.toInt()
            ModeSwitcher.PERFORMANCE -> R.color.color_performance to 0xFF55A800.toInt()
            else -> R.color.color_fast to 0xFFE66F00.toInt()
        }
        val activeFill = ContextCompat.getColor(button.context, activeFillRes)
        val inactiveFill = (activeFill and 0x00FFFFFF) or 0x1F000000
        val activeStroke = activeFill and 0x00FFFFFF
        val inactiveStroke = (activeFill and 0x00FFFFFF) or 0x33000000

        val density = button.resources.displayMetrics.density
        val strokePx = (1f * density).toInt().coerceAtLeast(1)
        val radiusPx = 12f * density

        val bg = (button.background as? GradientDrawable) ?: GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            button.background = this
        }

        val group = button as? ViewGroup
        val icon = group?.getChildAt(0) as? ImageView
        val textWrap = group?.getChildAt(1) as? ViewGroup
        val titleView = textWrap?.getChildAt(0) as? TextView
        val descView = textWrap?.getChildAt(1) as? TextView
        if (titleView != null && titleView.typeface?.isBold != true) {
            titleView.setTypeface(null, android.graphics.Typeface.BOLD)
        }

        val targetFill = if (active) activeFill else inactiveFill
        val targetStroke = if (active) activeStroke else inactiveStroke
        val targetTitle = if (active) android.graphics.Color.WHITE else tintColor
        val targetDesc = if (active) 0xCCFFFFFF.toInt() else ((tintColor and 0x00FFFFFF) or 0xBF000000.toInt())

        val wasActive = activeCards.put(button.id, active)
        button.isSelected = active

        if (wasActive != active) {
            cardAnimators.remove(button.id)?.cancel()
            if (animate && wasActive != null && ValueAnimator.areAnimatorsEnabled()) {
                val fromFill = if (wasActive) activeFill else inactiveFill
                val fromStroke = if (wasActive) activeStroke else inactiveStroke
                val fromTitle = if (wasActive) android.graphics.Color.WHITE else tintColor
                val fromDesc = if (wasActive) 0xCCFFFFFF.toInt() else ((tintColor and 0x00FFFFFF) or 0xBF000000.toInt())
                val evaluator = ArgbEvaluator()
                val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 160L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { va ->
                        val f = va.animatedValue as Float
                        bg.setColor(evaluator.evaluate(f, fromFill, targetFill) as Int)
                        bg.setStroke(strokePx, evaluator.evaluate(f, fromStroke, targetStroke) as Int)
                        val titleColor = evaluator.evaluate(f, fromTitle, targetTitle) as Int
                        icon?.setColorFilter(titleColor)
                        titleView?.setTextColor(titleColor)
                        descView?.setTextColor(evaluator.evaluate(f, fromDesc, targetDesc) as Int)
                    }
                }
                cardAnimators[button.id] = anim
                anim.start()
            } else {
                bg.setColor(targetFill)
                bg.setStroke(strokePx, targetStroke)
                icon?.setColorFilter(targetTitle)
                titleView?.setTextColor(targetTitle)
                descView?.setTextColor(targetDesc)
            }
        }
    }
    override fun onDestroyView() {
        pagerReady = false
        pendingMode = null
        cardAnimators.values.forEach { it.cancel() }
        cardAnimators.clear()
        activeCards.clear()
        modeDescriptions.clear()
        super.onDestroyView()
    }

    private val configInstaller = CpuConfigInstaller()

    private val REQUEST_POWERCFG_FILE = 1
    private val REQUEST_POWERCFG_ONLINE = 2
    // 是否使用内置的文件选择器
    private var useInnerFileChooser = false
    private fun chooseLocalConfig() {
        val action = REQUEST_POWERCFG_FILE
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            useInnerFileChooser = false
            val intent = Intent(Intent.ACTION_GET_CONTENT)
            intent.type = "*/*"
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            startActivityForResult(intent, action)
        } else {
            useInnerFileChooser = true
            try {
                val intent = Intent(this.context, ActivityFileSelector::class.java)
                intent.putExtra("extension", "sh")
                startActivityForResult(intent, action)
            } catch (ex: Exception) {
                com.omarea.common.ui.AppToast.show(context, "启动内置文件选择器失败！", Toast.LENGTH_SHORT)
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_POWERCFG_FILE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                // 安卓原生文件选择器
                if (Build.VERSION.SDK_INT >= 30 && !useInnerFileChooser) {
                    val absPath = FilePathResolver().getPath(this.activity, data.data)
                    if (absPath != null) {
                        if (absPath.endsWith(".sh")) {
                            installLocalConfig(absPath)
                        } else {
                            com.omarea.common.ui.AppToast.show(context, "选择的文件无效（应当是.sh文件）！", Toast.LENGTH_SHORT)
                        }
                    } else {
                        com.omarea.common.ui.AppToast.show(context, "所选的文件没找到！", Toast.LENGTH_SHORT)
                    }
                } else { // Scene内置文件选择器
                    if (data.extras?.containsKey("file") != true) {
                        return
                    }
                    val path = data.extras!!.getString("file")!!
                    installLocalConfig(path)
                }
            }
            return
        } else if (requestCode == REQUEST_POWERCFG_ONLINE) {
            if (resultCode == Activity.RESULT_OK) {
                configInstalled()
            }
        }
    }

    private fun openUrl(link: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (ex: Exception) {
        }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    private fun readFileLines(file: File): String? {
        if (file.canRead()) {
            return file.readText(Charset.defaultCharset()).trimStart().replace("\r", "")
        } else {
            val ctx = context ?: return null
            val innerPath = FileWrite.getPrivateFilePath(ctx, "powercfg.tmp")
            val qSrc = shellQuote(file.absolutePath)
            val qDst = shellQuote(innerPath)
            val uid = android.os.Process.myUid()
            KeepShellPublic.doCmdSync("cp $qSrc $qDst\nchown $uid:$uid $qDst\nchmod 600 $qDst")
            val tmpFile = File(innerPath)
            if (tmpFile.exists() && tmpFile.canRead()) {
                val lines = tmpFile.readText(Charset.defaultCharset()).trimStart().replace("\r", "")
                KeepShellPublic.doCmdSync("rm -f $qDst")
                return lines
            }
        }
        return null
    }

    private fun getOnlineConfig() {
        val message = "目前 Scene 已不再提供旧版在线配置脚本直下功能。如需使用动态调度，请根据设备平台选择刷入以下 Uperf 模块（支持 Magisk / KernelSU / APatch），重启后即可在 Scene 内联动切换模式：\n\n" +
                "• 偏重性能（Uperf Game Turbo）：吟惋兮维护分支，持续适配较新 SoC 与游戏场景；\n" +
                "• 经典配置（yc9559 Uperf）：原版归档模块，仅老旧 SoC 可用，新平台请勿使用。"
        DialogHelper.confirm(
                this.activity!!,
                "在线下载与模块选择",
                message,
                DialogHelper.DialogButton("Game Turbo 版", onClick = {
                    openUrl("https://github.com/yinwanxi/Uperf-Game-Turbo/releases/latest")
                }),
                DialogHelper.DialogButton("yc9559 原版", onClick = {
                    openUrl("https://github.com/yc9559/uperf/releases/latest")
                })
        )

        /*
        var i = 0
        DialogHelper.animDialog(AlertDialog.Builder(context)
                .setTitle(getString(R.string.config_online_options))
                .setCancelable(true)
                .setSingleChoiceItems(
                        arrayOf(
                                getString(R.string.online_config_v1),
                                getString(R.string.online_config_v2)
                        ), 0) { _, which ->
                    i = which
                }
                .setNegativeButton(R.string.btn_confirm) { _, _ ->
                    if (i == 0) {
                        getOnlineConfigV1()
                    } else if (i == 1) {
                        getOnlineConfigV2()
                    }
                })
         */
    }

    private fun installLocalConfig(path: String) {
        if (!path.endsWith(".sh")) {
            com.omarea.common.ui.AppToast.show(context, "这似乎是个无效的脚本文件！", Toast.LENGTH_LONG)
            return
        }

        val file = File(path)
        if (file.exists()) {
            if (file.length() > 200 * 1024) {
                com.omarea.common.ui.AppToast.show(context, "这个文件也太大了，配置脚本大小不能超过200KB！", Toast.LENGTH_LONG)
                return
            }
            val lines = readFileLines(file)
            if (lines == null) {
                com.omarea.common.ui.AppToast.show(context, "Scene无法读取此文件！", Toast.LENGTH_LONG)
                return
            }
            val configStar = lines.split("\n").firstOrNull()
            if (configStar != null && (configStar.startsWith("#!/") || lines.contains("echo "))) {
                if (configInstaller.installCustomConfig(context!!, lines, ModeSwitcher.SOURCE_SCENE_IMPORT)) {
                    configInstalled()
                } else {
                    com.omarea.common.ui.AppToast.show(context, "由于某些原因，安装配置脚本失败，请重试！", Toast.LENGTH_LONG)
                }
            } else {
                com.omarea.common.ui.AppToast.show(context, "这似乎是个无效的脚本文件！", Toast.LENGTH_LONG)
            }
        } else {
            com.omarea.common.ui.AppToast.show(context, "所选的文件没找到！", Toast.LENGTH_LONG)
        }
    }

    //安装调频文件
    private fun installConfig(active: Boolean) {
        if (!configInstaller.dynamicSupport(context!!)) {
            Scene.toast(R.string.not_support_config, Toast.LENGTH_LONG)
            return
        }

        if (configInstaller.installOfficialConfig(requireContext(), "", active)) {
            configInstalled()
        } else {
            Scene.toast(R.string.schedule_apply_failed, Toast.LENGTH_SHORT)
        }
    }

    private fun configInstalled() {
        updateState()
        reStartService()
    }

    private fun outsideOverrode(): Boolean {
        if (configInstaller.outsideConfigInstalled()) {
            DialogHelper.helpInfo(activity!!, "你需要先删除外部配置，因为Scene会优先使用它！")
            return true
        }
        return false
    }

    /**
     * 重启辅助服务
     */
    private fun reStartService() {
        EventBus.publish(EventType.SERVICE_UPDATE)
    }
}
