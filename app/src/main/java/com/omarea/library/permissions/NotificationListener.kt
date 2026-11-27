package com.omarea.library.permissions

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationManagerCompat

/**
 * 通知监听器 判断是否要拦截
 */
class NotificationListener {
    fun getPermission(context: Context): Boolean {
        val packageNames = NotificationManagerCompat.getEnabledListenerPackages(context);
        if (packageNames.contains(context.getPackageName())) {
            return true;
        }
        return false;
    }

    @RequiresApi(Build.VERSION_CODES.LOLLIPOP_MR1)
    fun setPermission(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            // 非 Activity 上下文（applicationContext / Service）启动 Activity 必须带 NEW_TASK，
            // 否则 API 28+ 直接抛 AndroidRuntimeException。
            // FloatPowercfgSelector 传进来的正是 applicationContext，
            // 原来这个异常被下面的空 catch 吞掉，表现为"点了没反应"，该开关 100% 打不开。
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (ex: Exception) {
            android.util.Log.e("Scene-NotificationListener", "open notification listener settings failed: " + ex.message)
        }
    }
}
