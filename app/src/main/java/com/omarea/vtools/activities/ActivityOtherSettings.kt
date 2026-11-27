package com.omarea.vtools.activities

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.Switch
import androidx.core.content.PermissionChecker
import androidx.lifecycle.lifecycleScope
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.ui.DialogHelper
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.shell_utils.AppErrorLogcatUtils
import com.omarea.store.SpfConfig
import com.omarea.utils.CommonCmds
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ActivityOtherSettings : ActivityBase() {
    private val settings_disable_selinux: android.widget.Switch get() = findViewById(R.id.settings_disable_selinux)
    private val settings_black_notification: android.widget.Switch get() = findViewById(R.id.settings_black_notification)
    private val settings_debug_layer: android.widget.Switch get() = findViewById(R.id.settings_debug_layer)
    private val settings_help_icon: android.widget.Switch get() = findViewById(R.id.settings_help_icon)
    private val settings_auto_exit: android.widget.Switch get() = findViewById(R.id.settings_auto_exit)
    private val settings_logcat: android.widget.Button get() = findViewById(R.id.settings_logcat)
    private val settings_log_content: android.widget.EditText get() = findViewById(R.id.settings_log_content)
    private lateinit var spf: SharedPreferences
    private var selinuxPending = false

    override fun onPostResume() {
        super.onPostResume()
        refreshSelinux()
    }

    private fun refreshSelinux(requestPermissive: Boolean? = null) {
        if (selinuxPending) return
        selinuxPending = true
        settings_disable_selinux.isEnabled = false
        lifecycleScope.launch {
            val actual = withContext(Dispatchers.IO) {
                if (requestPermissive != null) {
                    val cmd = if (requestPermissive) CommonCmds.DisableSELinux else CommonCmds.ResumeSELinux
                    KeepShellPublic.doCmdSync(cmd)
                }
                val status = KeepShellPublic.doCmdSync("getenforce").trim()
                if (requestPermissive != null &&
                    status.equals(if (requestPermissive) "Permissive" else "Enforcing", ignoreCase = true)) {
                    spf.edit().putBoolean(SpfConfig.GLOBAL_SPF_DISABLE_ENFORCE, requestPermissive).apply()
                }
                status
            }
            val permissive = actual.equals("Permissive", ignoreCase = true)
            val known = permissive || actual.equals("Enforcing", ignoreCase = true)
            settings_disable_selinux.isChecked = permissive
            settings_disable_selinux.isEnabled = known && com.omarea.permissions.CheckRootStatus.lastCheckResult
            selinuxPending = false
            if (requestPermissive != null && (!known || requestPermissive != permissive)) {
                com.omarea.common.ui.AppToast.show(this@ActivityOtherSettings, "SELinux 状态未切换", android.widget.Toast.LENGTH_SHORT)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        spf = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_other_settings)

        setBackArrow()
        settings_disable_selinux.isEnabled = false

        settings_disable_selinux.setOnClickListener {
            refreshSelinux(settings_disable_selinux.isChecked)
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

        settings_black_notification.isChecked = spf.getBoolean(SpfConfig.GLOBAL_NIGHT_BLACK_NOTIFICATION, false)
        settings_black_notification.setOnClickListener {
            spf.edit().putBoolean(SpfConfig.GLOBAL_NIGHT_BLACK_NOTIFICATION, (it as Switch).isChecked).apply()
        }
    }

    private fun checkPermission(context: Context, permission: String): Boolean = PermissionChecker.checkSelfPermission(context, permission) == PermissionChecker.PERMISSION_GRANTED

    private fun hasRWPermission(): Boolean {
        return checkPermission(this.applicationContext, Manifest.permission.READ_EXTERNAL_STORAGE)
                &&
                checkPermission(this.applicationContext, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    fun onThemeClick(view: View) {
        val tag = view.tag.toString().toInt()
        if (tag == 10 && spf.getInt(SpfConfig.GLOBAL_SPF_THEME, 1) == 10) {
            spf.edit().remove(SpfConfig.GLOBAL_SPF_THEME).apply()
            this.recreate()
        } else {
            if (tag == 10 && !hasRWPermission()) {
                DialogHelper.helpInfo(view.context, "", getString(R.string.wallpaper_rw_permission))
                (view as Switch).isChecked = false
            } else {
                spf.edit().putInt(SpfConfig.GLOBAL_SPF_THEME, tag).apply()
                this.recreate()
            }
        }

    }

}
