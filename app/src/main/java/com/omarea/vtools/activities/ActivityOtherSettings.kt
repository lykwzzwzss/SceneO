package com.omarea.vtools.activities

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.omarea.Scene
import com.omarea.common.ui.DialogHelper
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.permissions.CheckRootStatus
import com.omarea.shell_utils.AppErrorLogcatUtils
import com.omarea.store.SpfConfig
import com.omarea.utils.KeepAliveManager
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class ActivityOtherSettings : ActivityBase() {
    private val settings_debug_layer: android.widget.Switch get() = findViewById(R.id.settings_debug_layer)
    private val settings_help_icon: android.widget.Switch get() = findViewById(R.id.settings_help_icon)
    private val settings_auto_exit: android.widget.Switch get() = findViewById(R.id.settings_auto_exit)
    private val settings_keep_alive: android.widget.Switch get() = findViewById(R.id.settings_keep_alive)
    private val settings_daemon_autostart: android.widget.Switch get() = findViewById(R.id.settings_daemon_autostart)
    private val settings_daemon_autostart_desc: TextView get() = findViewById(R.id.settings_daemon_autostart_desc)
    private val settings_a11y_keep: android.widget.Switch get() = findViewById(R.id.settings_a11y_keep)
    private val settings_a11y_keep_desc: TextView get() = findViewById(R.id.settings_a11y_keep_desc)
    private val settings_daemon_clean: Button get() = findViewById(R.id.settings_daemon_clean)
    private val settings_logcat: android.widget.Button get() = findViewById(R.id.settings_logcat)
    private val settings_log_content: android.widget.EditText get() = findViewById(R.id.settings_log_content)
    private lateinit var spf: SharedPreferences
    private var keepAliveEpoch: Int = 0
    private var enhancedOpBusy: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        spf = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_other_settings)

        setBackArrow()

        val optSystem = findViewById<TextView>(R.id.theme_opt_system)
        val optLight = findViewById<TextView>(R.id.theme_opt_light)
        val optDark = findViewById<TextView>(R.id.theme_opt_dark)
        val themeOptions = listOf(optSystem, optLight, optDark)

        val secondaryColor = if (themeMode.isDarkMode) 0xFFB8C0CC.toInt() else 0xFF4A505C.toInt()

        fun renderThemeSelection(currentTheme: Int) {
            val activeTag = when (currentTheme) {
                -2, -3 -> currentTheme
                else -> -1
            }
            for (opt in themeOptions) {
                val tag = opt.tag.toString().toInt()
                if (tag == activeTag) {
                    opt.setBackgroundResource(R.drawable.bg_icon_badge_accent)
                    opt.setTextColor(Color.WHITE)
                    opt.setTypeface(null, Typeface.BOLD)
                } else {
                    opt.background = null
                    opt.setTextColor(secondaryColor)
                    opt.setTypeface(null, Typeface.NORMAL)
                }
            }
        }

        val initialTheme = spf.getInt(SpfConfig.GLOBAL_SPF_THEME, -1).let {
            if (it == -2 || it == -3) it else -1
        }
        renderThemeSelection(initialTheme)

        for (opt in themeOptions) {
            opt.setOnClickListener {
                val tag = it.tag.toString().toInt()
                val current = spf.getInt(SpfConfig.GLOBAL_SPF_THEME, -1).let { v ->
                    if (v == -2 || v == -3) v else -1
                }
                if (tag != current) {
                    spf.edit().putInt(SpfConfig.GLOBAL_SPF_THEME, tag).apply()
                    renderThemeSelection(tag)
                    recreate()
                }
            }
        }

        settings_logcat.setOnClickListener {
            settings_logcat.isEnabled = false
            lifecycleScope.launch {
                val log = withContext(Dispatchers.IO) { AppErrorLogcatUtils().catLogInfo() }
                settings_log_content.visibility = View.VISIBLE
                settings_log_content.setText(log.takeUnless { it.isBlank() || it == "error" } ?: "暂无可读取的错误日志")
                settings_log_content.setSelection(0)
                settings_logcat.isEnabled = true
            }
        }

        settings_debug_layer.isChecked = spf.getBoolean(SpfConfig.GLOBAL_SPF_SCENE_LOG, false)
        settings_debug_layer.jumpDrawablesToCurrentState()
        settings_debug_layer.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_SCENE_LOG, (it as Switch).isChecked).apply()
            EventBus.publish(EventType.SERVICE_DEBUG)
        }

        settings_help_icon.isChecked = spf.getBoolean(SpfConfig.GLOBAL_SPF_HELP_ICON, true)
        settings_help_icon.jumpDrawablesToCurrentState()
        settings_help_icon.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_HELP_ICON, (it as Switch).isChecked).apply()
        }

        settings_auto_exit.isChecked = spf.getBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, true)
        settings_auto_exit.jumpDrawablesToCurrentState()
        settings_auto_exit.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, (it as Switch).isChecked).apply()
        }

        setupKeepAliveControls()
    }

    private fun setupKeepAliveControls() {
        val keepAliveEnabled = spf.getBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE, false)
        settings_keep_alive.isChecked = keepAliveEnabled
        settings_keep_alive.jumpDrawablesToCurrentState()
        settings_daemon_autostart.isChecked = KeepAliveManager.isDaemonAutostart(applicationContext)
        settings_daemon_autostart.jumpDrawablesToCurrentState()

        val refreshRequests = Channel<Unit>(Channel.CONFLATED)

        fun refreshDaemonStatus() {
            refreshRequests.trySend(Unit)
        }

        fun renderDaemonStatus(
            hasRoot: Boolean,
            status: KeepAliveManager.DaemonStatus,
            bootEntry: String?,
            bootVerified: Boolean
        ) {
            val autostart = KeepAliveManager.isDaemonAutostart(applicationContext)
            if (!enhancedOpBusy) {
                settings_daemon_autostart.isChecked = autostart
                settings_daemon_autostart.jumpDrawablesToCurrentState()
            }
            settings_daemon_autostart.isEnabled = hasRoot && !enhancedOpBusy
            settings_a11y_keep.isChecked = spf.getBoolean(SpfConfig.GLOBAL_SPF_A11Y_KEEP, true)
            // 布局里 Switch 初始是关，直接赋值会让它播放一次滑行动画；跳到终态避免
            settings_a11y_keep.jumpDrawablesToCurrentState()
            settings_a11y_keep.isEnabled = hasRoot && !enhancedOpBusy
            // 保活真正生效还依赖动态调度或跳过广告：不同源会让开关显示"开"却永远不写回
            val a11yDependsOnOps =
                spf.getBoolean(
                    SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL,
                    SpfConfig.GLOBAL_SPF_DYNAMIC_CONTROL_DEFAULT
                ) || spf.getBoolean(SpfConfig.GLOBAL_SPF_SKIP_AD, false)
            settings_a11y_keep_desc.text = if (a11yDependsOnOps) {
                "被系统关掉时由引擎自动写回，其他无障碍服务不受影响"
            } else {
                "需同时开启「动态调度」或「跳过广告」才会生效"
            }
            settings_daemon_clean.isEnabled = hasRoot && !enhancedOpBusy

            val autostartText = when {
                !hasRoot -> "授予 Root 后可设置开机自启"
                autostart && bootEntry == null -> "尚无有效开机脚本，请重新设置开机自启"
                autostart && bootVerified -> "已通过 $bootEntry 在本次开机启动"
                autostart -> "引擎已接入 $bootEntry，开机自动启动"
                else -> "开启后由 service.d 在开机时启动守护进程"
            }

            settings_daemon_autostart_desc.text = autostartText
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var bootEntry: String? = null
                var bootVerified = false
                var refreshBoot = true
                var hadRoot = false
                while (isActive) {
                    val hasRoot = CheckRootStatus.lastCheckResult
                    val probeBoot = refreshBoot || !hadRoot
                    val status = if (hasRoot) {
                        withContext(Dispatchers.IO) {
                            val status = KeepAliveManager.queryDaemonStatus(applicationContext)
                            if (probeBoot) {
                                bootEntry = KeepAliveManager.daemonBootEntry()
                                bootVerified = KeepAliveManager.isBootVerifiedThisSession(applicationContext)
                            }
                            status
                        }
                    } else {
                        bootEntry = null
                        bootVerified = false
                        KeepAliveManager.DaemonStatus(running = false)
                    }
                    renderDaemonStatus(hasRoot, status, bootEntry, bootVerified)
                    hadRoot = hasRoot
                    refreshBoot = withTimeoutOrNull(5000L) { refreshRequests.receive() } != null
                }
            }
        }

        settings_keep_alive.setOnClickListener {
            val checked = (it as Switch).isChecked
            val opEpoch = ++keepAliveEpoch
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_KEEP_ALIVE, checked).apply()
            lifecycleScope.launch {
                settings_keep_alive.isEnabled = false
                val msg = withContext(Dispatchers.IO + NonCancellable) {
                    val result = if (checked) {
                        KeepAliveManager.applyKeepAlive(applicationContext)
                    } else {
                        KeepAliveManager.disableKeepAlive(applicationContext)
                    }
                    KeepAliveManager.syncDaemonConfig(applicationContext)
                    if (!CheckRootStatus.lastCheckResult) {
                        result
                    } else {
                        val status = KeepAliveManager.queryDaemonStatus(applicationContext)
                        when {
                            status.running && status.keepsAppAlive != checked ->
                                "$result；守护进程尚未确认新的保活设置，请重试"
                            checked && !status.running ->
                                "$result；开启独立守护进程后，才可在亮屏时自动拉起"
                            else -> result
                        }
                    }
                }
                settings_keep_alive.isEnabled = true
                if (opEpoch != keepAliveEpoch) return@launch
                Scene.toast(msg)
                refreshDaemonStatus()
            }
        }

        settings_daemon_autostart.setOnClickListener {
            val target = (it as Switch).isChecked
            if (enhancedOpBusy) {
                settings_daemon_autostart.isChecked = !target
                return@setOnClickListener
            }
            enhancedOpBusy = true
            lifecycleScope.launch {
                val (_, msg) = withContext(Dispatchers.IO + NonCancellable) {
                    KeepAliveManager.setDaemonAutostart(applicationContext, target)
                }
                enhancedOpBusy = false
                Scene.toast(msg)
                refreshDaemonStatus()
            }
        }

        settings_a11y_keep.setOnClickListener {
            val checked = (it as android.widget.Switch).isChecked
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_A11Y_KEEP, checked).apply()
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { KeepAliveManager.syncDaemonConfig(applicationContext) }
                Scene.toast(if (checked) "已开启无障碍保活" else "已关闭自动恢复：系统关掉无障碍后不再自动打开")
            }
        }

        settings_daemon_clean.setOnClickListener {
            if (enhancedOpBusy) return@setOnClickListener
            DialogHelper.confirm(
                this@ActivityOtherSettings,
                "重置引擎",
                "将停止引擎、解除当前充电限制、移除开机自启脚本，清空配置与采样记录（保留运行日志），随后立即重新部署。是否继续？",
                {
                    enhancedOpBusy = true
                    lifecycleScope.launch {
                        val (_, msg) = withContext(Dispatchers.IO + NonCancellable) {
                            KeepAliveManager.uninstallAndCleanDaemon(applicationContext)
                        }
                        enhancedOpBusy = false
                        Scene.toast(msg)
                        refreshDaemonStatus()
                    }
                }
            )
        }

    }
}
