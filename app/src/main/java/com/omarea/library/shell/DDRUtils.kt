package com.omarea.library.shell

import com.omarea.common.shell.KeepShellPublic

class DDRUtils() {
    fun getDDRType(): Int {
        // od -An -tx 只是去掉了地址列，仍保留前导空格，且多字节节点输出形如 " 05 00 00 00"。
        // 原来直接对整串做精确比较，永远不成立 —— DDR 类型恒为未知，且因为返回值是 0，
        // HardwareInfo 不会落盘缓存，每次启动都要重跑一次 od 往返。
        val result = KeepShellPublic.doCmdSync("od -An -tx /proc/device-tree/memory/ddr_device_type")
                .trim().split(Regex("\\s+")).firstOrNull() ?: ""
        when (result) {
            "05" -> {
                return 3
            }
            "07" -> {
                return 4
            }
            "08" -> {
                return 5
            }
        }
        return 0
    }
}
