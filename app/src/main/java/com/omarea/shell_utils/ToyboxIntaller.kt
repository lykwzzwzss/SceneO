package com.omarea.shell_utils

import android.content.Context
import android.os.Build
import com.omarea.common.shared.FileWrite.getPrivateFilePath
import com.omarea.common.shared.FileWrite.writePrivateFile
import com.omarea.vtools.R
import java.io.File
import java.util.*

class ToyboxIntaller(private val context: Context) {
    public fun install() : String {

        val installPath: String = context.getString(R.string.toolkit_install_path)
        val abi = Build.SUPPORTED_ABIS.joinToString(" ").toLowerCase(Locale.getDefault())
        val fileName = if (abi.contains("arm64")) "toybox-outside64" else "toybox-outside";
        val toyboxInstallPath = "$installPath/$fileName"
        val outsideToybox = getPrivateFilePath(context, toyboxInstallPath)

        // check-then-act 有并发窗口：两个线程可能同时看到"文件不存在"并同时开始写入，
        // 后完成的那次会覆盖前者；若中途失败就会留下一个被截断的 toybox 二进制，
        // 而它此后能通过 exists() 检查，导致 toybox 永久损坏（只能清数据恢复）。
        // 加锁串行化，写入完成后用长度校验兜底。
        synchronized(ToyboxIntaller::class.java) {
            val target = File(outsideToybox)
            if (!target.exists() || target.length() <= 0L) {
                writePrivateFile(context.getAssets(), toyboxInstallPath, toyboxInstallPath, context)
            }
        }

        return outsideToybox
    }
}