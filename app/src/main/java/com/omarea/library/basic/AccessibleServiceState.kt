package com.omarea.library.basic

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager

class AccessibleServiceState {
    fun serviceRunning(context: Context, serviceName: String): Boolean {
        val m = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val serviceInfos = m.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        // 不能只用 endsWith：别的应用里同名的 Service 类
        //（如 com.other/.OmareaService）也会被判定为本应用服务在运行。
        // id 的标准形式是 "<包名>/<类名>"，两者都要对上。
        val expectedClass = if (serviceName.contains("/")) {
            serviceName.substringAfter("/")
        } else {
            serviceName
        }
        val expectedPackage = if (serviceName.contains("/")) {
            serviceName.substringBefore("/")
        } else {
            context.packageName
        }
        for (serviceInfo in serviceInfos) {
            val id = serviceInfo.id ?: continue
            val pkg = id.substringBefore("/", "")
            val cls = id.substringAfter("/", "")
            if (pkg != expectedPackage) {
                continue
            }
            if (cls == expectedClass || cls.endsWith(".$expectedClass")) {
                return true
            }
        }
        return false
    }
}