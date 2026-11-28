package com.omarea.vtools.activities

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.Switch
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.shell_utils.AppErrorLogcatUtils
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ActivityOtherSettings : ActivityBase() {
    private val settings_debug_layer: android.widget.Switch get() = findViewById(R.id.settings_debug_layer)
    private val settings_help_icon: android.widget.Switch get() = findViewById(R.id.settings_help_icon)
    private val settings_auto_exit: android.widget.Switch get() = findViewById(R.id.settings_auto_exit)
    private val settings_logcat: android.widget.Button get() = findViewById(R.id.settings_logcat)
    private val settings_log_content: android.widget.EditText get() = findViewById(R.id.settings_log_content)
    private lateinit var spf: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        spf = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_other_settings)

        setBackArrow()

        val optSystem = findViewById<TextView>(R.id.theme_opt_system)
        val optLight = findViewById<TextView>(R.id.theme_opt_light)
        val optDark = findViewById<TextView>(R.id.theme_opt_dark)
        val themeOptions = listOf(optSystem, optLight, optDark)

        val secondaryTv = TypedValue()
        val secondaryColor = if (theme.resolveAttribute(android.R.attr.textColorSecondary, secondaryTv, true)) {
            secondaryTv.data
        } else {
            0xFF8E95A2.toInt()
        }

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
        settings_debug_layer.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_SCENE_LOG, (it as Switch).isChecked).apply()
            EventBus.publish(EventType.SERVICE_DEBUG)
        }

        settings_help_icon.isChecked = spf.getBoolean(SpfConfig.GLOBAL_SPF_HELP_ICON, true)
        settings_help_icon.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_HELP_ICON, (it as Switch).isChecked).apply()
        }

        settings_auto_exit.isChecked = spf.getBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, true)
        settings_auto_exit.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, (it as Switch).isChecked).apply()
        }
    }
}
