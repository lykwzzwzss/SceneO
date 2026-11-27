package com.omarea.scene_mode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import com.omarea.common.shell.KeepShellPublic
import com.omarea.library.permissions.GeneralPermissions
import com.omarea.vtools.popup.FloatPowercfgSelector

class ReceiverSceneMode : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val packageName = intent.getStringExtra("packageName")
        if (packageName.isNullOrEmpty()) {
            return
        }

        // 立即折叠系统通知栏，避免等待广播/权限检查造成关闭延迟
        Thread {
            KeepShellPublic.doCmdSync("cmd statusbar collapse")
        }.start()

        val appContext = context.applicationContext
        if (Settings.canDrawOverlays(appContext) || GeneralPermissions(appContext).ensureOverlayPermission()) {
            FloatPowercfgSelector(appContext).open(packageName)
        } else {
            com.omarea.Scene.toast("为Scene授权显示悬浮窗权限，从而在应用中快速切换模式！", Toast.LENGTH_SHORT)
        }
    }
}
