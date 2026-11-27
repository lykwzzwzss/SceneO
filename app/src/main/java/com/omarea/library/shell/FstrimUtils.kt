package com.omarea.library.shell

import com.omarea.common.shell.KeepShell

class FstrimUtils(private val keepShell: KeepShell) {
    fun run() {
        // 原脚本里每条路径都写了两遍，第二次只会得到 already discarded，白白拉长执行时间
        keepShell.doCmdSync("" +
                "fstrim /data 2>/dev/null\n" +
                "fstrim /system 2>/dev/null\n" +
                "fstrim /cache 2>/dev/null\n" +
                "sm fstrim 2>/dev/null\n")
    }
}
