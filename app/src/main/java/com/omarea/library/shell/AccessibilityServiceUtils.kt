package com.omarea.library.shell

import com.omarea.common.shell.KeepShellPublic

/**
 * Created by Hello on 2018/06/03.
 */

class AccessibilityServiceUtils {
    fun startService(serviceName: String): Boolean {
        val raw = KeepShellPublic.doCmdSync("settings get secure enabled_accessibility_services").trim()
        // doCmdSync 失败返回 "error"。若把它当服务名写回去，
        // 会整值覆盖掉用户已有的无障碍服务列表（TalkBack 等会随之被系统停用），
        // 且用户无法自行恢复。读失败时直接放弃，不做任何写入。
        if (raw == "error") {
            return false
        }
        val services = raw.split(":")
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "null" && it != "error" }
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
        // 同上：读失败时不做任何写入
        if (servicesStr == "error") {
            return false
        }
        // 不能用 contains：com.x/.A 是 com.x/.AB 的子串，
        // 会把不相关的服务一起判断进来（stopService 时则误判为"存在"）。
        val current = servicesStr.split(":").map { it.trim() }
        if (current.contains(serviceName)) {
            val remaining = servicesStr.split(":")
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != "null" && it != "error" && it != serviceName }
            val joined = remaining.joinToString(":")
            // 剔完最后一项后必须把总开关关掉：原来无论剩几项都写 accessibility_enabled 1，
            // 结果是"服务列表为空但无障碍总开关仍为开"，系统设置里显示异常。
            val enabled = if (remaining.isEmpty()) 0 else 1
            val result = KeepShellPublic.doCmdSync(
                "settings put secure enabled_accessibility_services '$joined'\n" +
                "settings put secure accessibility_enabled $enabled"
            )
            // 原来无条件 return true，写入失败也报成功
            return result != "error"
        }
        return true
    }
}
