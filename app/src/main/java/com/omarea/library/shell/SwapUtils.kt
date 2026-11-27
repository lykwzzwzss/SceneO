package com.omarea.library.shell

import android.content.Context
import android.util.Log
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.*
import com.omarea.model.ZramWriteBackStat
import java.io.File

/**
 * Created by Hello on 2017/11/01.
 */

class SwapUtils(private val context: Context) {
    enum class VmParameter(val node: String) {
        SWAPPINESS("swappiness"),
        EXTRA_FREE("extra_free_kbytes"),
        WATERMARK_SCALE("watermark_scale_factor")
    }

    private var swapfilePath: String = "/data/swapfile"
    private var swapControlScript = FileWrite.writePrivateShellFile("addin/swap_control.sh", "addin/swap_control.sh", context)
    // 该字段被内存回收路径与设置页并发首调，必须 volatile
    @Volatile
    private var swapForceKswapdScript:String? = null
    // 原来用 script == null 同时表达"未初始化"和"初始化失败"，
    // 失败后每次调用都会重写脚本 + 删日志。单独用一个标志区分两者。
    @Volatile
    private var swapForceKswapdScriptTried: Boolean = false
    private val zramControlScript by lazy {
        FileWrite.writePrivateShellFile("addin/zram_control.sh", "addin/zram_control.sh", context)
    }

    companion object {
        private val swapLock = Any()

        /**
         * 安全地取 /proc/swaps 行内的第 [index] 列并转 Int。
         *
         * /proc/swaps 的列数依赖内核版本与 swap 后端（zram / 文件 / 分区并不完全一致），
         * 原来各 getter 直接写 `cols[3]` / `cols[4]`，且取列语句落在 try 之外 ——
         * 行短时抛出的 IndexOutOfBoundsException 会从 getter 直接逃逸。
         * 三个 getter 的调用方都是 ActivitySwap 里的裸 TimerTask，
         * 异常一旦逃逸就会静默打死该 Timer，swap 用量从此不再刷新。
         *
         * @return 列值，行太短或非数字时返回 null
         */
        @JvmStatic
        fun columnAsInt(row: String, index: Int): Int? {
            if (index < 0) {
                return null
            }
            val cols = row.split(" ")
            if (index >= cols.size) {
                return null
            }
            return cols[index].toIntOrNull()
        }

        fun setVmParameter(parameter: VmParameter, value: Int, keepShell: KeepShell? = null): Boolean {
            val node = "/proc/sys/vm/${parameter.node}"
            val command = "(printf '%s\\n' '$value' > '$node' && [ \"\$(cat '$node')\" = '$value' ]) 2>/dev/null && echo OK"
            return (keepShell?.doCmdSync(command) ?: KeepShellPublic.doCmdSync(command)) == "OK"
        }
    }

    // 是否已创建swapfile文件
    val swapExists: Boolean
        get() {
            return RootFile.itemExists(swapfilePath)
        }

    // 当前已由Scene激活的swap
    val sceneSwaps: String
        get() {
            if (swapExists) {
                val ret = KernelProrp.getProp("/proc/swaps")
                val txt = ret.replace("\t\t", "\t").replace("\t", " ")
                if (txt.contains("/data/swapfile") || txt.contains("/swapfile")) {
                    return "/data/swapfile"
                } else {
                    val loopName = PropsUtils.getProp("vtools.swap.loop").split("/").lastOrNull()
                    if (loopName != null && loopName != "error" && txt.contains(loopName)) {
                        return loopName
                    }
                }
            }
            return ""
        }

    // 获取当前swap的大小
    val swapFileSize: Int
        get() {
            if (swapExists) {

                var size = 0L
                try {
                    size = KeepShellPublic.doCmdSync("ls -l /data/swapfile | awk '{ print \$5 }'").toLong()
                } catch (ex: Exception) {
                    try {
                        size = File("/data/swapfile").length()
                    } catch (ex: Exception) {

                    }
                }
                return (size / 1024 / 1024).toInt()
            }
            return 0
        }

    fun mkswap(size: Int): String? = runFileSwap("create $size")

    fun swapOn(priority: Int, useLoop: Boolean = false, keepShell: KeepShell? = null): String? =
        runFileSwap("enable_swap ${if (useLoop) 1 else 0} $priority", keepShell)

    fun swapOff(): String? = runFileSwap("disable_swap")

    fun swapDelete(): String? = runFileSwap("delete")

    private fun runFileSwap(arguments: String, keepShell: KeepShell? = null): String? =
        synchronized(swapLock) {
            val script = swapControlScript ?: return@synchronized "无法加载 Swap 控制脚本"
            val cmd = "sh \"$script\" $arguments"
            when (keepShell?.doCmdSync(cmd) ?: KeepShellPublic.doCmdSync(cmd)) {
                "OK" -> null
                "ACTIVE" -> "请先关闭当前 Swapfile，再重新设置"
                "MISSING" -> "Swapfile 不存在，请先创建"
                "LOOP" -> "无法确认或配置 Swapfile 的 loop 设备"
                "PRIORITY" -> "无法按所选优先级启用 Swapfile，系统 ZRAM 设置未改动"
                "INVALID" -> "Swap 参数无效"
                else -> "Swap 操作未通过校验，请检查内核支持、剩余空间和当前状态"
            }
        }

    // 是否支持zram
    val zramSupport: Boolean
        get() {
            return KeepShellPublic.doCmdSync(
                    "if [ -b /dev/block/zram0 ] || [ -b /dev/zram0 ]; then echo 1; fi") == "1"
        }

    val systemManagesZram: Boolean
        get() = KeepShellPublic.doCmdSync(
            "case \"\$(getprop mmd.zram.enabled):\$(getprop init.svc.mmd)\" in true:*|1:*|*:running) echo 1;; esac"
        ) == "1"

    // 是否支持zram WriteBack
    val zramWriteBackSupport: Boolean
        get() {
            return KeepShellPublic.doCmdSync("if [[ -e /sys/block/zram0/backing_dev ]]; then echo 1; else echo 0; fi;") == "1"
        }

    // 是否已启用zram
    val zramEnabled: Boolean
        get() = zramPriority != null

    // 调整zram大小
    fun resizeZram(sizeMb: Int, algorithm: String, keepShell: KeepShell? = null): String? =
        synchronized(swapLock) {
            if (sizeMb < 0 || !algorithm.matches(Regex("[A-Za-z0-9_-]*"))) {
                return@synchronized "ZRAM 参数无效"
            }
            val script = zramControlScript ?: return@synchronized "无法加载 ZRAM 控制脚本"
            val cmd = "sh \"$script\" ${sizeMb * 1024 * 1024L} '$algorithm'"
            val result = keepShell?.doCmdSync(cmd) ?: KeepShellPublic.doCmdSync(cmd)
            when (result) {
                "OK" -> null
                "MMD" -> "ZRAM 由系统内存管理服务接管"
                "BACKING" -> "ZRAM 已配置写回设备，无法安全重建"
                "UNSUPPORTED" -> "内核未提供所需的 ZRAM 接口"
                "INVALID" -> "ZRAM 大小或压缩算法不受支持"
                "FAILED_RESTORED" -> "ZRAM 调整失败，已恢复原有配置"
                "FAILED_RECOVERY" -> "ZRAM 调整失败且恢复未成功，请检查当前状态"
                else -> "无法调整 ZRAM，请检查 Root 权限或可用内存"
            }
        }

    // ZRAM WritBack 状态
    val writeBackStat: ZramWriteBackStat
        get () {
            return ZramWriteBackStat().apply {
                backingDev = KernelProrp.getProp("/sys/block/zram0/backing_dev")
                val bdStats = KernelProrp.getProp("/sys/block/zram0/bd_stat").trim().split(Regex("[ ]+"))
                if (bdStats.size == 3) {
                    backed = bdStats[0].toInt() * 4
                    backReads = bdStats[1].toInt() * 4
                    backWrites = bdStats[2].toInt() * 4
                }
            }
        }

    val zramCurrentSizeMB: Int
        get () {
            val currentSize = KeepShellPublic.doCmdSync("cat /sys/block/zram0/disksize")
            try {
                return (currentSize.toLong() / 1024 /1024).toInt()
            } catch (ex: java.lang.Exception) {
                return 0
            }
        }

    // 获取可用的ZRAM压缩算法
    val compAlgorithmOptions: Array<String>
        get() {
            val compAlgorithmItems = KernelProrp.getProp("/sys/block/zram0/comp_algorithm").split(" ")
            return compAlgorithmItems.map {
                it.replace("[", "").replace("]", "")
            }.toTypedArray()
        }

    // 获取当前使用的ZRAM压缩算法
    var compAlgorithm: String
        get() {
            val compAlgorithmItems = KernelProrp.getProp("/sys/block/zram0/comp_algorithm").split(" ")
            val result = compAlgorithmItems.find {
                it.startsWith("[") && it.endsWith("]")
            }
            if (result != null) {
                return result.replace("[", "").replace("]", "").trim()
            }
            return ""
        }
        set(value) {
            KeepShellPublic.doCmdSync("echo 1 > /sys/block/zram0/reset")
            KernelProrp.setProp("/sys/block/zram0/comp_algorithm", value)
        }

    // 强制触发内存回收
    // level    0:极微    1:轻微    2:更重    3:极端
    fun forceKswapd(level: Int): String {
        if (!swapForceKswapdScriptTried) {
            synchronized(this) {
                if (!swapForceKswapdScriptTried) {
                    swapForceKswapdScript = FileWrite.writePrivateShellFile("addin/force_compact.sh", "addin/force_compact.sh", context)
                    KeepShellPublic.doCmdSync("rm /cache/force_compact.log 2>/dev/null")
                    swapForceKswapdScriptTried = true
                }
            }
        }

        // 路径必须加引号：部分定制 ROM 的私有目录路径含空格，
        // 裸拼接会让 sh 只拿到路径的前半段。
        val script = swapForceKswapdScript
        if (!script.isNullOrEmpty()) {
            return KeepShellPublic.getInstance("swap-clear", true).doCmdSync("sh \"$script\" $level")
        }
        return "Fail!"
    }

    val procSwaps: MutableList<String>
        get() {
            val ret = KernelProrp.getProp("/proc/swaps")
            var txt = ret.replace("\t\t", "\t").replace("\t", " ")
            while (txt.contains("  ")) {
                txt = txt.replace("  ", " ")
            }
            val rows = txt.split("\n").toMutableList()
            return rows
        }

    val swapUsedSize: Int
        get() {
            var loopName: String? = PropsUtils.getProp("vtools.swap.loop").split("/").lastOrNull()
            if (loopName != null && !loopName.contains("loop")) {
                loopName = null
            }
            for (row in procSwaps) {
                if (row.startsWith("/swapfile ") || row.startsWith("/data/swapfile ") || (loopName != null && row.contains(loopName))) {
                    // 取列必须放在 try 之内（原来在 try 之前）：
                    // /proc/swaps 行异常时 cols[3] 会抛 IndexOutOfBoundsException，
                    // 而调用方是 ActivitySwap 里的裸 TimerTask —— 异常逃逸会打死该 Timer，
                    // 之后 swap 用量再也不刷新，且不会再恢复。
                    val used = columnAsInt(row, 3)
                    if (used != null) {
                        return used / 1024
                    }
                    break
                }
            }
            return -1
        }

    val zramUsedSize: Int
        get() {
            for (row in procSwaps) {
                if (row.substringBefore(' ').endsWith("/zram0")) {
                    // 同 swapUsedSize：走 columnAsInt，避免越界异常从 getter 逃逸打死 Timer。
                    val used = columnAsInt(row, 3)
                    if (used != null) {
                        return used / 1024
                    }
                    break
                }
            }
            return -1
        }

    val zramPriority: Int?
        get() {
            for (row in procSwaps) {
                if (row.substringBefore(' ').endsWith("/zram0")) {
                    // 同上：走 columnAsInt，越界不能从 getter 逃逸。
                    val priority = columnAsInt(row, 4)
                    if (priority != null) {
                        return priority
                    }
                    break
                }
            }
            return null
        }
}
