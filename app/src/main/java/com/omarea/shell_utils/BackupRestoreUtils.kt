package com.omarea.shell_utils

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile
import com.omarea.common.ui.ProgressBarDialog
import com.omarea.utils.CommonCmds

/**
 * Created by Hello on 2017/11/01.
 */

class BackupRestoreUtils(var context: Activity) {
    val dialog: ProgressBarDialog = ProgressBarDialog(context)
    internal var myHandler: Handler = Handler(Looper.getMainLooper())

    companion object {
        private var bootPartPath = ""
        private var recPartPath = ""
        private var dtboPartPath = ""
        private var persistPartPath = ""

        private fun resolvePartitionPath(name: String, slotSuffix: String): String {
            val candidates = ArrayList<String>()
            if (slotSuffix.isNotEmpty()) {
                candidates.add("/dev/block/bootdevice/by-name/$name$slotSuffix")
                candidates.add("/dev/block/by-name/$name$slotSuffix")
            }
            candidates.add("/dev/block/bootdevice/by-name/$name")
            candidates.add("/dev/block/by-name/$name")

            for (path in candidates) {
                if (RootFile.itemExists(path)) {
                    return path
                }
            }

            val patterns = if (slotSuffix.isNotEmpty()) {
                listOf("$name$slotSuffix", name)
            } else {
                listOf(name)
            }
            for (pattern in patterns) {
                val found = KeepShellPublic.doCmdSync(
                    "find /dev/block/platform -type l -iname '$pattern' 2>/dev/null | head -n 1"
                ).trim()
                if (found.startsWith("/dev/block/") && RootFile.itemExists(found)) {
                    return found
                }
            }
            return ""
        }

        fun isSupport(): Boolean {
            if (bootPartPath.isNotEmpty() && RootFile.itemExists(bootPartPath)) {
                return true
            }
            val rawSuffix = KeepShellPublic.doCmdSync("getprop ro.boot.slot_suffix").trim()
            val slotSuffix = if (rawSuffix.startsWith("_")) rawSuffix else ""

            bootPartPath = resolvePartitionPath("boot", slotSuffix)
            recPartPath = resolvePartitionPath("recovery", slotSuffix)
            dtboPartPath = resolvePartitionPath("dtbo", slotSuffix)
            persistPartPath = resolvePartitionPath("persist", "")

            return bootPartPath.isNotEmpty() ||
                recPartPath.isNotEmpty() ||
                dtboPartPath.isNotEmpty() ||
                persistPartPath.isNotEmpty()
        }
    }

    //显示进度条
    fun showProgressBar() {
        myHandler.post {
            dialog.showDialog("正在执行操作...")
        }
    }

    //隐藏进度条
    fun hideProgressBar() {
        myHandler.post {
            dialog.hideDialog()
        }
    }

    //显示文本消息
    fun showMsg(msg: String, longMsg: Boolean) {
        myHandler.post {
            com.omarea.common.ui.AppToast.show(context, msg, if (longMsg) Toast.LENGTH_LONG else Toast.LENGTH_SHORT)
        }
    }

    //刷入Boot
    fun flashBoot(path: String) {
        isSupport()
        FlashImgThread(path, bootPartPath).start()
    }

    fun flashRecovery(path: String) {
        isSupport()
        FlashImgThread(path, recPartPath).start()
    }

    fun flashDTBO(path: String) {
        isSupport()
        FlashImgThread(path, dtboPartPath).start()
    }

    fun flashPersist(path: String) {
        isSupport()
        FlashImgThread(path, persistPartPath).start()
    }

    internal inner class FlashImgThread(var inputPath: String, var outputPath: String) : Thread() {
        override fun run() {
            if (outputPath.isEmpty() || !RootFile.itemExists(outputPath)) {
                showMsg("未找到对应分区或暂不支持您的设备！", true)
                return
            }
            showMsg("即将刷入\n$inputPath\n请勿操作手机！", true)
            showProgressBar()
            val result = KeepShellPublic.doCmdSync("dd if=\"$inputPath\" of=\"$outputPath\" && sync && echo __OK__")
            if (result.contains("__OK__")) {
                showMsg("操作成功！", true)
            } else {
                showMsg("镜像刷入失败", true)
            }
            hideProgressBar()
        }
    }

    fun saveBoot() {
        isSupport()
        SaveImgThread(bootPartPath, "boot").start()
    }

    fun saveRecovery() {
        isSupport()
        SaveImgThread(recPartPath, "recovery").start()
    }

    fun saveDTBO() {
        isSupport()
        SaveImgThread(dtboPartPath, "dtbo").start()
    }

    fun savePersist() {
        isSupport()
        SaveImgThread(persistPartPath, "persist").start()
    }

    internal inner class SaveImgThread(var inputPath: String, var outputName: String) : Thread() {
        override fun run() {
            val outPath = "${CommonCmds.SDCardDir}/$outputName.img"

            if (inputPath.isEmpty() || !RootFile.itemExists(inputPath)) {
                showMsg("未找到对应分区或暂不支持您的设备！", true)
                return
            }
            showProgressBar()
            val result = KeepShellPublic.doCmdSync("dd if=\"$inputPath\" of=\"$outPath\" && sync && echo __OK__")
            if (result.contains("__OK__")) {
                showMsg("分区镜像导出成功，已保存为$outPath ！", true)
            } else {
                showMsg("分区镜像导出失败！", true)
            }
            hideProgressBar()
        }
    }
}
