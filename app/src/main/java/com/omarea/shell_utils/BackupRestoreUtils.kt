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
        // 上次探测的时间戳。探测失败时 bootPartPath 等会保持空串，
        // 原先的缓存判断（bootPartPath 非空且文件仍存在）永远不成立，
        // 于是分区名不匹配的机型上，每次进页面 / 每次刷写都会重探一轮
        // （最多 8 次 itemExists + 4 次 find，每次都是一条 root 往返）。
        // 加 TTL 既避免重复探测，又保留"用户刚授权 root 后能重试"的语义。
        private const val PROBE_CACHE_TTL_MS = 30_000L
        @Volatile private var lastProbeTime = 0L

        /** 单引号 shell 字面量：镜像路径来自用户文件，可含空格、引号、$()、反引号等任意字符。 */
        private fun shellLiteral(value: String): String {
            return "'" + value.replace("'", "'\"'\"'") + "'"
        }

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
            // 30 秒内不重复探测（无论上次成功与否），避免频繁 root 往返
            val now = System.currentTimeMillis()
            if (lastProbeTime != 0L && now - lastProbeTime < PROBE_CACHE_TTL_MS) {
                return bootPartPath.isNotEmpty() || recPartPath.isNotEmpty() ||
                    dtboPartPath.isNotEmpty() || persistPartPath.isNotEmpty()
            }
            lastProbeTime = now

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
    private fun weakSelf(): java.lang.ref.WeakReference<BackupRestoreUtils> =
        java.lang.ref.WeakReference(this)

    fun flashBoot(path: String) {
        isSupport()
        FlashImgThread(weakSelf(), path, bootPartPath).start()
    }

    fun flashRecovery(path: String) {
        isSupport()
        FlashImgThread(weakSelf(), path, recPartPath).start()
    }

    fun flashDTBO(path: String) {
        isSupport()
        FlashImgThread(weakSelf(), path, dtboPartPath).start()
    }

    fun flashPersist(path: String) {
        isSupport()
        FlashImgThread(weakSelf(), path, persistPartPath).start()
    }

    // 不能用 inner class：它会隐式持有 BackupRestoreUtils，而后者持有 Activity，
    // dd 可能跑几十秒，期间用户按返回，Activity 就被这条线程钉住无法回收；
    // showMsg / showProgressBar 也会 post 到已经 finish 的 Activity 上。
    // 改成嵌套类 + WeakReference，并且只在真正要发消息的那一瞬取强引用，
    // 绝不在 doCmdSync 期间持有（否则等于没改）。
    internal class FlashImgThread(
        private val owner: java.lang.ref.WeakReference<BackupRestoreUtils>,
        var inputPath: String,
        var outputPath: String
    ) : Thread() {
        override fun run() {
            if (outputPath.isEmpty() || !RootFile.itemExists(outputPath)) {
                owner.get()?.showMsg("未找到对应分区或暂不支持您的设备！", true)
                return
            }
            owner.get()?.showMsg("即将刷入\n$inputPath\n请勿操作手机！", true)
            owner.get()?.showProgressBar()
            val result = KeepShellPublic.doCmdSync("dd if=${shellLiteral(inputPath)} of=${shellLiteral(outputPath)} && sync && echo __OK__")
            val done = owner.get()
            if (result.contains("__OK__")) {
                done?.showMsg("操作成功！", true)
            } else {
                done?.showMsg("镜像刷入失败", true)
            }
            done?.hideProgressBar()
        }
    }

    fun saveBoot() {
        isSupport()
        SaveImgThread(weakSelf(), bootPartPath, "boot").start()
    }

    fun saveRecovery() {
        isSupport()
        SaveImgThread(weakSelf(), recPartPath, "recovery").start()
    }

    fun saveDTBO() {
        isSupport()
        SaveImgThread(weakSelf(), dtboPartPath, "dtbo").start()
    }

    fun savePersist() {
        isSupport()
        SaveImgThread(weakSelf(), persistPartPath, "persist").start()
    }

    // 同 FlashImgThread：改成嵌套类 + WeakReference
    internal class SaveImgThread(
        private val owner: java.lang.ref.WeakReference<BackupRestoreUtils>,
        var inputPath: String,
        var outputName: String
    ) : Thread() {
        override fun run() {
            val outPath = "${CommonCmds.SDCardDir}/$outputName.img"

            if (inputPath.isEmpty() || !RootFile.itemExists(inputPath)) {
                owner.get()?.showMsg("未找到对应分区或暂不支持您的设备！", true)
                return
            }
            owner.get()?.showProgressBar()
            val result = KeepShellPublic.doCmdSync("dd if=${shellLiteral(inputPath)} of=${shellLiteral(outPath)} && sync && echo __OK__")
            val done = owner.get()
            if (result.contains("__OK__")) {
                done?.showMsg("分区镜像导出成功，已保存为$outPath ！", true)
            } else {
                done?.showMsg("分区镜像导出失败！", true)
            }
            done?.hideProgressBar()
        }
    }
}
