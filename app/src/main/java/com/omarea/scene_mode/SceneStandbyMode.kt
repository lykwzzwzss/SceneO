package com.omarea.scene_mode

import android.content.Context
import com.omarea.common.shell.KeepShell
import com.omarea.model.AppInfo.AppType.SYSTEM
import com.omarea.model.AppInfo.AppType.USER
import com.omarea.utils.AppListHelper
import com.omarea.vtools.R

class SceneStandbyMode(private val context: Context, private val keepShell: KeepShell) {
    companion object {
        public val configSpfName = "SceneStandbyList"
    }

    private val stateProp = "persist.vtools.suspend"

    public fun getCmds(on: Boolean): String {
        val cmds = StringBuffer()
        if (on) {
            val apps = AppListHelper(context).getAll()
            val command = if (on) "suspend" else "unsuspend"

            val blackListConfig = context.getSharedPreferences(configSpfName, Context.MODE_PRIVATE)
            val whiteList = context.resources.getStringArray(R.array.scene_standby_white_list)
            for (app in apps) {
                if (!whiteList.contains(app.packageName)) {
                    if (
                            ((app.appType == SYSTEM || app.updated) && blackListConfig.getBoolean(app.packageName.toString(), false)) ||
                            (app.appType == USER && (!app.updated) && blackListConfig.getBoolean(app.packageName.toString(), true))
                    ) {
                        cmds.append("pm ")
                        cmds.append(command)
                        cmds.append(" \"")
                        cmds.append(app.packageName)
                        cmds.append("\"\n")
                        if (on) {
                            cmds.append("am force-stop ")
                            cmds.append(" \"")
                            cmds.append(app.packageName)
                            cmds.append("\"\n")
                            // TODO:真的要这么做吗？
                            // if (app.packageName.equals("com.google.android.gsf")) {
                            //     cmds.append("pm disable com.google.android.gsf 2> /dev/null\n")
                            // }
                        }
                    }
                }
            }
            cmds.append("\n")
            cmds.append("sync\n")
            cmds.append("echo 3 > /proc/sys/vm/drop_caches\n")
            cmds.append("setprop ")
            cmds.append(stateProp)
            cmds.append(" 1")
            cmds.append("\n")
        } else {
            // pm unsuspend 只接受包名一个参数，原先末尾多传了一个 "1"，
            // 在部分机型上会让整条命令报错，导致批量解冻静默失败。
            cmds.append("for app in `pm list package | cut -f2 -d ':'`; do\n" +
                    "      pm unsuspend \$app > /dev/null\n" +
                    "    done\n")
            cmds.append("setprop ")
            cmds.append(stateProp)
            cmds.append(" 0")
            cmds.append("\n")
        }
        return cmds.toString()
    }

    /**
     * 读取当前待机模式标记。
     * 首次开机该属性为空、shell 异常时 KeepShell 返回 "error"，两者都不应被当成有效状态。
     */
    private fun currentState(): String? {
        val value = keepShell.doCmdSync("getprop $stateProp")
        return if (value == "error") null else value
    }

    public fun on() {
        if (currentState() == "1") {
            return
        }
        keepShell.doCmdSync(getCmds(true))
    }

    public fun off() {
        if (currentState() == "0") {
            return
        }
        keepShell.doCmdSync(getCmds(false))
    }
}
