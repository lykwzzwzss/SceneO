package com.omarea.scene_mode

import android.content.Context
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile

/**
 * 调度配置相关操作。
 *
 * 应用不再内置调度脚本：模式执行只有两条通道，
 * 1. 外部模块（uperf / uperf Game Turbo）安装时自动生成的入口脚本；
 * 2. 自定义模式（custom_modes.conf，由 daemon 直接执行）。
 */
class CpuConfigInstaller {
    // 模块声明的路径来自外部 JSON，可能带空格，必须整体作为一个 shell 参数传入
    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun removeOutsideConfig() {
        KeepShellPublic.doCmdSync("rm -f " + quote(ModeSwitcher.outsideEntryPath()))
        KeepShellPublic.doCmdSync("rm -f " + quote(ModeSwitcher.OUTSIDE_POWER_CFG_BASE))
    }

    // 校验外部脚本编码/权限（模块生成的脚本可能带 CRLF）
    fun configCodeVerify() {
        try {
            val entry = quote(ModeSwitcher.outsideEntryPath())
            val base = quote(ModeSwitcher.OUTSIDE_POWER_CFG_BASE)
            val cmd = StringBuilder()
            cmd.append("if [[ -f $entry ]]; then \n")
            cmd.append("busybox sed -i 's/\\r//' $entry;\n")
            cmd.append("chown 0:0 $entry;\n")
            cmd.append("chmod 0755 $entry;\n")
            cmd.append("fi;\n")
            cmd.append("if [[ -f $base ]]; then \n")
            cmd.append("busybox sed -i 's/\\r//' $base;\n")
            cmd.append("chown 0:0 $base;\n")
            cmd.append("chmod 0755 $base;\n")
            cmd.append("fi;\n")
            KeepShellPublic.doCmdSync(cmd.toString())
        } catch (_: Exception) {
        }
    }

    // 是否已经安装外部配置文件
    fun outsideConfigInstalled(): Boolean {
        return RootFile.fileNotEmpty(ModeSwitcher.outsideEntryPath())
    }
}
