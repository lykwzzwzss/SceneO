package com.omarea.library.shell

import com.omarea.common.shell.KeepShellPublic

/**
 * Created by Hello on 2018/06/03.
 */

class AccessibilityServiceUtils {
    fun startService(serviceName: String): Boolean {
        val raw = KeepShellPublic.doCmdSync("settings get secure enabled_accessibility_services").trim()
        val services = raw.split(":")
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "null" }
            .toMutableList()
        if (!services.contains(serviceName)) {
            services.add(serviceName)
        }
        val joined = services.joinToString(":")
        val result = KeepShellPublic.doCmdSync(
            "settings put secure enabled_accessibility_services '$joined'\n" +
            "settings put secure accessibility_enabled 1"
        )
        return result != "error"
    }

    fun stopService(serviceName: String): Boolean {
        val servicesStr = KeepShellPublic.doCmdSync("settings get secure enabled_accessibility_services").trim()
        if (servicesStr.contains(serviceName)) {
            val joined = servicesStr.split(":")
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "null" && it != serviceName }
                .joinToString(":")
            KeepShellPublic.doCmdSync(
                "settings put secure enabled_accessibility_services '$joined'\n" +
                "settings put secure accessibility_enabled 1"
            )
        }
        return true
    }
}
