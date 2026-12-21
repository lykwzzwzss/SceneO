package com.omarea.common.shell

/**
 * scene_daemon 的 KGET/KGETM2 是行协议，路径会被拼进命令并按 | 拆分。
 * sysfs/procfs 节点路径中不应当出现空白、控制字符、竖线或 ..。
 */
object KernelPathValidator {
    @JvmStatic
    fun isValidReadPath(path: String): Boolean {
        if (path.length < 6) return false
        if (!path.startsWith("/sys/") && !path.startsWith("/proc/")) return false
        if (path.contains("..")) return false
        for (ch in path) {
            if (ch == '|' || ch == '\n' || ch == '\r' || ch == '\t' || ch == ' ') return false
            if (ch.code < 0x20 || ch.code == 0x7f) return false
        }
        return true
    }
}
