package com.omarea.vtools.activities

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.shell.GAppsUtilis
import com.omarea.permissions.CheckRootStatus
import com.omarea.scene_mode.SceneMode
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import java.lang.ref.WeakReference

class ActivityQuickStart : Activity() {
    private val start_state_text: android.widget.TextView get() = findViewById(R.id.start_state_text)
    lateinit var appPackageName: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_quick_start)
        actionBar?.setDisplayHomeAsUpEnabled(true)

        //  得到当前界面的装饰视图
        val decorView = getWindow().getDecorView()
        //让应用主题内容占用系统状态栏的空间,注意:下面两个参数必须一起使用 stable 牢固的
        val option = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        decorView.setSystemUiVisibility(option)
        //设置状态栏颜色为透明
        getWindow().setStatusBarColor(Color.TRANSPARENT)

        val pkg = intent.getStringExtra("packageName")
        val pkgPattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*$")
        if (pkg.isNullOrEmpty() || !pkgPattern.matches(pkg)) {
            start_state_text.text = "无效的快捷方式！"
        } else {
            appPackageName = pkg
            val pm = packageManager

            var appInfo: ApplicationInfo? = null
            try {
                appInfo = pm.getApplicationInfo(appPackageName, 0)
            } catch (ex: Exception) {
            }
            if (appInfo != null && appInfo.enabled && (appInfo.flags and ApplicationInfo.FLAG_SUSPENDED) == 0) {
                startApp()
            } else {
                checkRoot(CheckRootSuccess(this, appPackageName))
            }
        }
    }

    private class CheckRootSuccess(context: ActivityQuickStart, private var appPackageName: String) : Runnable {
        private var context: WeakReference<ActivityQuickStart> = WeakReference(context)
        override fun run() {
            val activity = context.get() ?: return
            activity.start_state_text.text = "正在启动应用..."

            if (appPackageName == "com.android.vending") {
                GAppsUtilis().enable(KeepShellPublic.secondaryKeepShell)
            } else {
                KeepShellPublic.doCmdSync("pm unsuspend ${appPackageName}\npm unhide ${appPackageName}\npm enable ${appPackageName}\n")
            }
            activity.startApp()
        }
    }

    private fun startApp() {
        val pm = packageManager
        try {
            val appIntent = pm.getLaunchIntentForPackage(appPackageName)
            if (appIntent != null) {
                Thread {
                    // LauncherApps().startMainActivity()
                    appIntent.flags = Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NEW_TASK
                    startActivity(appIntent)
                    // overridePendingTransition(0, 0)
                    SceneMode.getCurrentInstance()?.setFreezeAppStartTime(appPackageName)
                }.start()
                return
            }
        } catch (ex: Exception) {
            start_state_text.text = "启动应用失败！"
        }

        var appInfo: ApplicationInfo? = null
        try {
            appInfo = pm.getApplicationInfo(appPackageName, 0)
        } catch (ex: Exception) {
        }
        if (appInfo == null) {
            start_state_text.text = "应用似乎已被卸载！"
        } else {
            start_state_text.text = "启动应用失败！"
        }
    }

    override fun onPause() {
        super.onPause()
        this.finish()
    }

    @SuppressLint("ApplySharedPref", "CommitPrefEdits")
    private fun checkRoot(next: Runnable) {
        val globalConfig = getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)

        val disableSeLinux = globalConfig.getBoolean(SpfConfig.GLOBAL_SPF_DISABLE_ENFORCE, false)
        CheckRootStatus(this, next, disableSeLinux).forceGetRoot()
    }
}