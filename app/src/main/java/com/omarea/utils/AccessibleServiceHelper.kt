package com.omarea.utils

import android.content.Context
import com.omarea.common.shell.DaemonKernelClient
import com.omarea.library.basic.AccessibleServiceState
import com.omarea.library.shell.AccessibilityServiceUtils
import com.omarea.vtools.AccessibilityScenceMode

/**
 * Created by Hello on 2018/06/03.
 */

class AccessibleServiceHelper {
    // 场景模式服务是否正在运行
    fun serviceRunning(context: Context): Boolean {
        return AccessibleServiceState().serviceRunning(context, "AccessibilityScenceMode")
    }

    // 启动场景模式服务：优先由引擎写回（只动我们这一项），引擎不在时回退 App 端实现
    fun startSceneModeService(context: Context): Boolean {
        if (DaemonKernelClient.sendCommand("A11Y_SET 1") == "OK") return true
        return AccessibilityServiceUtils().startService("${context.packageName}/${AccessibilityScenceMode::class.java.name}")
    }

    // 停止场景模式服务：同样优先由引擎处理，引擎不在时回退
    fun stopSceneModeService(context: Context): Boolean {
        if (DaemonKernelClient.sendCommand("A11Y_SET 0") == "OK") return true
        return AccessibilityServiceUtils().stopService("${context.packageName}/${AccessibilityScenceMode::class.java.name}")
    }

    fun serviceRunning(context: Context, serviceName: String): Boolean {
        return AccessibleServiceState().serviceRunning(context, serviceName)
    }
}
