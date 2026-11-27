package com.omarea.library.shell

import android.content.Context
import android.util.Log
import com.omarea.common.shell.KeepShellPublic.doCmdSync
import com.omarea.common.shell.KernelProrp.getProp
import com.omarea.model.ProcessInfo
import com.omarea.shell_utils.ToyboxIntaller
import java.util.*

/*
* 进程管理相关
*/
class ProcessUtils(private val context: Context) {
    /*
    VSS- Virtual Set Size 虚拟耗用内存（包含共享库占用的内存）
    RSS- Resident Set Size 实际使用物理内存（包含共享库占用的内存）
    PSS- Proportional Set Size 实际使用的物理内存（比例分配共享库占用的内存）
    USS- Unique Set Size 进程独自占用的物理内存（不包含共享库占用的内存）
    一般来说内存占用大小有如下规律：VSS >= RSS >= PSS >= USS
    ————————————————
    版权声明：本文为CSDN博主「火山石」的原创文章，遵循 CC 4.0 BY-SA 版权协议，转载请附上原文出处链接及本声明。
    原文链接：https://blog.csdn.net/zhangcanyan/java/article/details/84556808
    */
    // pageSize 获取 : getconf PAGESIZE

    private val listCmd: TripleCacheValue = object : TripleCacheValue(context, "ProcessUtilsList") {
        override fun initValue(): String {
            val outsideToybox = ToyboxIntaller(context).install()
            val perfectCmd = "top -o %CPU,RES,SWAP,NAME,PID,USER,COMMAND,CMDLINE -q -b -n 1 -m 65535"
            val outsidePerfectCmd = "$outsideToybox $perfectCmd"
            // String insideCmd = "ps -e -o %CPU,RSS,SHR,NAME,PID,USER,COMMAND,CMDLINE";
            // String insideCmd = "ps -e -o %CPU,RES,SHR,RSS,NAME,PID,S,USER,COMMAND,CMDLINE";
            val insideCmd = "ps -e -o %CPU,RES,SWAP,NAME,PID,USER,COMMAND,CMDLINE"
            val outsideCmd = "$outsideToybox $insideCmd"
            for (cmd in arrayOf(outsidePerfectCmd, perfectCmd, outsideCmd, insideCmd)) {
                val rows = doCmdSync("$cmd 2>&1").split("\n".toRegex()).toTypedArray()
                val result = rows[0]
                if (rows.size > 10 && !(result.contains("bad -o") || result.contains("Unknown option") || result.contains("bad"))) {
                    return cmd
                }
            }
            return ""
        }
    }
    private val detailCmd: TripleCacheValue = object : TripleCacheValue(context, "ProcessUtilsDetail") {
        override fun initValue(): String {
            val outsideToybox = ToyboxIntaller(context).install()
            val perfectCmd = "top -o %CPU,RES,SWAP,NAME,PID,USER,COMMAND,CMDLINE -q -b -n 1 -m 65535"
            val outsidePerfectCmd = "$outsideToybox $perfectCmd"
            // String insideCmd = "ps -e -o %CPU,RSS,SHR,NAME,PID,USER,COMMAND,CMDLINE";
            // String insideCmd = "ps -e -o %CPU,RES,SHR,RSS,NAME,PID,S,USER,COMMAND,CMDLINE";
            val insideCmd = "ps -e -o %CPU,RES,SWAP,NAME,PID,USER,COMMAND,CMDLINE"
            val outsideCmd = "$outsideToybox $insideCmd"
            for (cmd in arrayOf(outsideCmd, insideCmd)) {
                val rows = doCmdSync("$cmd 2>&1").split("\n".toRegex()).toTypedArray()
                val result = rows[0]
                if (rows.size > 10 && !(result.contains("bad -o") || result.contains("Unknown option") || result.contains("bad"))) {
                    return "$cmd --pid "
                }
            }
            return ""
        }
    }

    // 兼容性检查
    fun supported(): Boolean {
        return !(listCmd.toString().isEmpty() || detailCmd.toString().isEmpty())
    }

    private fun str2Long(str: String): Long {
        return when {
            str.contains("K") -> {
                str.substring(0, str.indexOf("K")).toDouble().toLong()
            }
            str.contains("M") -> {
                (str.substring(0, str.indexOf("M")).toDouble() * 1024).toLong()
            }
            str.contains("G") -> {
                (str.substring(0, str.indexOf("G")).toDouble() * 1048576).toLong()
            }
            else -> {
                str.toLong() / 1024
            }
        }
    }

    // 从进程列表排除的应用
    private val excludeProcess: ArrayList<String> = object : ArrayList<String>() {
        init {
            add("toybox-outside")
            add("toybox-outside64")
            add("ps")
            add("top")
            add("com.omarea.vtools")
        }
    }

    // 解析单行数据
    private fun readRow(row: String): ProcessInfo? {
        val columns = row.split(" +".toRegex()).toTypedArray()
        // 下面用到了 columns[6]，判据必须是 >= 7，否则恰好 6 列的行会抛
        // ArrayIndexOutOfBoundsException 并被 catch 吞掉，进程静默从列表消失。
        if (columns.size >= 7) {
            try {
                val processInfo = ProcessInfo()
                processInfo.cpu = columns[0].toFloat()
                processInfo.res = str2Long(columns[1])
                processInfo.swap = str2Long(columns[2])
                processInfo.name = columns[3]
                if (excludeProcess.contains(processInfo.name)) {
                    return null
                }
                processInfo.pid = columns[4].toInt()
                processInfo.user = columns[5]
                processInfo.command = columns[6]
                // 不能直接用 row.indexOf(command)：command 可能先出现在更靠前的列
                //（例如 NAME/USER）里，截取位置会随之后移。从 command 这一列之后开始找。
                val commandStart = row.indexOf(processInfo.command, row.indexOf(columns[5]) + columns[5].length)
                if (commandStart >= 0) {
                    processInfo.cmdline = row.substring(commandStart + processInfo.command.length).trim { it <= ' ' }
                }
                return processInfo
            } catch (ex: Exception) {
                // Log.e("Scene-ProcessUtils", "" + ex.getMessage() + " -> " + row);
            }
        } else {
            // Log.e("Scene-ProcessUtils", "" + row);
        }
        return null
    }

    companion object {
        /**
         * 合法 Android 包名（含 :子进程 后缀）。
         * 用于 killProcess 拦截"把 shell 元字符塞进进程名"的提权尝试。
         */
        private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*(:[A-Za-z0-9_.]+)?$")

        /**
         * 判断进程名是否可以直接安全地拼进 root shell。
         *
         * killProcess() 会执行 killall -9 <name>;am force-stop <name>;am kill <name>，
         * 而 <name> 来自 ps 的 NAME 列 —— 它是进程自己起的名字，未经任何校验。
         * 一个把 argv[0] 改成 "app_process.x;reboot" 的进程，原本就能让 scene
         * 以 root 身份执行 reboot。这里只放行合法包名形态。
         */
        @JvmStatic
        fun isSafeShellPackageName(name: CharSequence): Boolean {
            return PACKAGE_NAME_REGEX.matches(name)
        }

        /**
         * 跳过 [skipRows] 行表头后返回参与解析的行。
         *
         * 这个函数存在的唯一原因是 B2-01：原实现写成
         * `for (row in rows) { if (index < skipRows) continue; index++ ... }`，
         * continue 在 index++ 之前 —— skipRows=1 时 index 永远是 0，
         * 每一行都命中 continue，allProcess 恒返回空列表。
         * 只有回落到裸 `ps`（startsWith("ps") 为真）的设备才会显现，
         * 因为 toybox 路径以绝对路径开头、skipRows=0。
         * 抽成纯函数以便单测永久钉住这个语义。
         */
        /**
         * 从 /proc/<pid>/stat 里取出进程状态字符（第 3 个字段）。
         *
         * 为什么不用 ps 的 S 列：`listCmd` / `detailCmd` 的列清单里根本没有 S，
         * ProcessInfo.state 全程无人赋值，于是 getState() 永远落到 default 分支
         * 返回 "Unknown" —— 进程详情弹窗（ActivityProcess）里那一行状态从来就没对过。
         * 而 `listCmd` 是 TripleCacheValue 持久化缓存的命令串，改列清单对老用户
         * 不生效（旧串还在 SharedPreferences 里），所以这里改从 /proc 直接读。
         *
         * stat 的第 2 个字段 comm 用括号包住且**可以包含空格和右括号**，
         * 因此必须从最后一个 ')' 之后切分，不能用 split(" ") 直接取下标。
         *
         * @return 单个状态字符（R/S/D/T/t/X/Z/P/I/x/K/W），无法解析时返回 ""
         */
        @JvmStatic
        fun parseProcStatState(stat: String): String {
            val close = stat.lastIndexOf(')')
            if (close < 0 || close + 2 > stat.length) {
                return ""
            }
            val rest = stat.substring(close + 1).trim()
            if (rest.isEmpty()) {
                return ""
            }
            val state = rest.substring(0, 1)
            return if (state[0].isLetter()) state else ""
        }

        @JvmStatic
        fun rowsAfterHeader(rows: List<String>, skipRows: Int): List<String> {
            if (skipRows <= 0) {
                return rows
            }
            return rows.drop(skipRows)
        }
    }

    // 获取所有进程
    val allProcess: ArrayList<ProcessInfo>
        get() {
            val processInfoList = ArrayList<ProcessInfo>()
            val cmd = this.listCmd.toString()
            if (cmd.isNotEmpty()) {
                val skipRows = if (cmd.startsWith("ps")) 1 else 0
                val rows = doCmdSync(cmd).split("\n".toRegex())
                for (row in rowsAfterHeader(rows, skipRows)) {
                    val processInfo = readRow(row.trim { it <= ' ' })
                    if (processInfo != null) {
                        processInfoList.add(processInfo)
                    }
                }
            }
            return processInfoList
        }

    // 获取进程详情
    fun getProcessDetail(pid: Int): ProcessInfo? {
        val cmd = this.detailCmd.toString()
        if (cmd.isNotEmpty()) {
            val r = doCmdSync(cmd + pid)
            Log.d("Scene-SWAP", cmd + pid)
            Log.d("Scene-SWAP", "" + r)
            val rows = r.split("\n".toRegex()).toTypedArray()
            if (rows.size > 1) {
                val row = readRow(rows[1].trim { it <= ' ' })
                if (row != null) {
                    // state 原本无人赋值，getState() 恒为 "Unknown"（见 parseProcStatState）
                    row.state = parseProcStatState(getProp("/proc/$pid/stat"))
                    row.cpuSet = getProp("/proc/$pid/cpuset")
                    row.cGroup = getProp("/proc/$pid/cgroup")
                    row.oomAdj = getProp("/proc/$pid/oom_adj")
                    row.oomScore = getProp("/proc/$pid/oom_score")
                    row.oomScoreAdj = getProp("/proc/$pid/oom_score_adj")
                }
                return row
            }
        }
        return null
    }

    // 强制结束进程
    fun killProcess(pid: Int) {
        doCmdSync("kill -9 $pid")
    }

    private val androidProcessRegex = Regex(".*\\..*")
    private fun isAndroidProcess(processInfo: ProcessInfo): Boolean {
        return processInfo.command.contains("app_process") && processInfo.name.matches(androidProcessRegex)
    }

    // 强制结束进程
    fun killProcess(processInfo: ProcessInfo) {
        if (isAndroidProcess(processInfo)) {
            val packageName = if (processInfo.name.contains(":")) processInfo.name.substring(0, processInfo.name.indexOf(":")) else processInfo.name
            // name 来自 ps 的 NAME 列，即进程自报的 argv[0]/comm，**不受包管理器校验**。
            // 直接拼进 root shell 意味着任何进程只要把名字起成 "app_process.x;..." 就能
            // 在 scene 的 root 上下文里执行任意命令。这里只放行合法包名字符，
            // 不匹配就退回按 PID 杀（少一点"顺手强停"，但不引入提权面）。
            if (!isSafeShellPackageName(packageName)) {
                killProcess(processInfo.pid)
                return
            }
            doCmdSync(String.format("killall -9 %s;am force-stop %s;am kill %s", packageName, packageName, packageName))
        } else {
            killProcess(processInfo.pid)
        }
    }

}