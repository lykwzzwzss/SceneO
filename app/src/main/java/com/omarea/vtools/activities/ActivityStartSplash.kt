package com.omarea.vtools.activities

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.CompoundButton
import androidx.core.app.ActivityCompat
import androidx.core.content.PermissionChecker
import com.omarea.common.ui.DialogHelper
import com.omarea.common.ui.ThemeMode
import com.omarea.library.permissions.GeneralPermissions
import com.omarea.permissions.Busybox
import com.omarea.permissions.CheckRootStatus
import com.omarea.permissions.WriteSettings
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ActivityStartSplash : Activity() {
    private val splash_root: android.widget.FrameLayout get() = findViewById(R.id.splash_root)
    private val start_state_text: android.widget.TextView get() = findViewById(R.id.start_state_text)
    companion object {
        var finished = false
    }

    private lateinit var globalSPF: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        globalSPF = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)

        val themeMode = ThemeSwitch.switchTheme(this)
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_start_splash)
        updateThemeStyle(themeMode)

        checkPermissions()
    }

    /**
     * 协议 同意与否
     */
    private fun initContractAction() {
        val view = layoutInflater.inflate(R.layout.dialog_danger_agreement, null)
        val dialog = DialogHelper.customDialog(this, view, false)
        val btnConfirm = view.findViewById<Button>(R.id.btn_confirm)
        val agreement = view.findViewById<CompoundButton>(R.id.agreement)
        // 已取消 30 秒倒计时，同意按钮立即可用
        btnConfirm.text = "同意继续"
        view.findViewById<View>(R.id.btn_cancel).setOnClickListener {
            dialog.dismiss()
            finish()
        }
        btnConfirm.setOnClickListener {
            if (!agreement.isChecked) {
                return@setOnClickListener
            }

            dialog.dismiss()
            globalSPF.edit().putBoolean(SpfConfig.GLOBAL_SPF_CONTRACT, true).apply()
            checkPermissions()
        }
    }

    /**
     * 界面主题样式调整
     */
    private fun updateThemeStyle(themeMode: ThemeMode) {
        val decorView = window.decorView
        var option = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        if (themeMode.isDarkMode) {
            splash_root.setBackgroundColor(Color.parseColor("#121316"))
            window.navigationBarColor = Color.parseColor("#121316")
        } else {
            splash_root.setBackgroundColor(Color.WHITE)
            window.navigationBarColor = Color.WHITE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                option = option or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                option = option or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
        decorView.systemUiVisibility = option
        window.statusBarColor = Color.TRANSPARENT
    }

    private fun getColorAccent(): Int {
        val typedValue = TypedValue()
        this.theme.resolveAttribute(R.attr.colorAccent, typedValue, true)
        return typedValue.data
    }

    /**
     * 开始检查必需权限
     */
    private fun checkPermissions() {
        checkRoot()
    }

    private class CheckFileWrite(private val context: ActivityStartSplash) : Runnable {
        override fun run() {
            context.start_state_text.text = "正在初始化权限与配置..."
            context.hasRoot = true

            context.checkFileWrite(InstallBusybox(context))
        }
    }

    private class InstallBusybox(private val context: ActivityStartSplash) : Runnable {
        override fun run() {
            context.start_state_text.text = "正在准备工具组件..."
            // 首次启动要把 busybox 资产复制到私有目录并通过 root shell 安装 applet 链接，
            // 原实现跑在主线程上（StrictMode 磁盘/Shell 违规，慢机容易 ANR）；改到 IO 线程，
            // Busybox.forceInstall 负责把完成回调和错误弹窗切回主线程。
            GlobalScope.launch(Dispatchers.Main) {
                withContext(Dispatchers.IO) {
                    Busybox(context).forceInstall {
                        context.startToFinish()
                    }
                }
            }
        }

    }

    private fun checkPermission(permission: String): Boolean = PermissionChecker.checkSelfPermission(this.applicationContext, permission) == PermissionChecker.PERMISSION_GRANTED

    /**
     * 检查权限 主要是文件读写权限
     */
    private fun checkFileWrite(next: Runnable) {
        val activity = this
        GlobalScope.launch(Dispatchers.Main) {
            if (hasRoot) {
                withContext(Dispatchers.IO) {
                    GeneralPermissions(activity).grantPermissions()
                }
            }

            if (!(checkPermission(Manifest.permission.READ_EXTERNAL_STORAGE) && checkPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE))) {
                ActivityCompat.requestPermissions(
                        activity,
                        arrayOf(
                                Manifest.permission.READ_EXTERNAL_STORAGE,
                                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                                Manifest.permission.MOUNT_UNMOUNT_FILESYSTEMS,
                                Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Manifest.permission.WAKE_LOCK
                        ),
                        0x11
                )
            }

            // 请求写入设置权限
            val writeSettings = WriteSettings()
            if (!writeSettings.checkPermission(applicationContext)) {
                if (hasRoot) {
                    withContext(Dispatchers.IO) {
                        writeSettings.setPermissionByRoot(applicationContext)
                    }
                } else {
                    // 必须传 Activity：applicationContext 调 startActivity 缺少 NEW_TASK，
                    // 抛出的 AndroidRuntimeException 被 WriteSettings 内部吞掉，授权页永远不会弹出
                    writeSettings.requestPermission(activity)
                }
            }
            next.run()
        }
    }

    private var hasRoot = false

    private fun checkRoot() {
        val disableSeLinux = globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_DISABLE_ENFORCE, false)
        CheckRootStatus(this, {
            if (globalSPF.getBoolean(SpfConfig.GLOBAL_SPF_CONTRACT, false)) {
                CheckFileWrite(this).run()
            } else {
                initContractAction()
            }
        }, disableSeLinux, InstallBusybox(this)).forceGetRoot()
    }

    /**
     * 启动完成
     */
    private fun startToFinish() {
        // 等待 root 检查/安装期间用户可能已经返回退出，此时不要再把界面拉回主页面
        if (isFinishing || isDestroyed) return
        start_state_text.text = "准备就绪"

        val intent = Intent(this.applicationContext, ActivityMain::class.java)
        startActivity(intent)
        finished = true
        finish()
    }
}