package com.omarea.krscript

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.omarea.common.shell.KeepShellPublic

class TryOpenActivity(private val context:  Context, private val activity:String) {
    private fun getIntent(): Intent? {
        try {
            val intent = if (activity.contains("/")) (Intent(Intent.ACTION_VIEW).apply {
                val info = activity.split("/")
                val packageName = info.first()
                val className = info.last()
                setClassName(packageName, if (className.startsWith(".")) (packageName + className) else className)
            }) else {
                Intent(activity)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return intent
        } catch (ex: java.lang.Exception) {
            return null
        }
    }
    private fun isSafeAmArg(value: String): Boolean {
        return value.matches(Regex("^[A-Za-z0-9._/$:-]+$"))
    }

    fun tryOpen(): Boolean {
        if (activity.startsWith("am ")) {
            // 不再把整段 activity 原样交给 root shell：仅允许 am start/start-activity + 白名单参数，并逐 token 转义
            val command = AmCommandGuard.toSafeCommand(activity) ?: return false
            return KeepShellPublic.doCmdSync(command).contains("Start")
            // am start -W -n com.miui.voiceassist/com.xiaomi.voiceassistant.AiSettings.AiShortcutActivity -a action.intent.action.VIEW
        } else {
            try {
                context.startActivity(getIntent())
                return true
            } catch (ex: SecurityException) {
                val success = if (!isSafeAmArg(activity)) {
                    false
                } else if (activity.contains("/")) {
                    KeepShellPublic.doCmdSync("am start-activity -W -n '" + activity + "'").contains("ok")
                } else {
                    KeepShellPublic.doCmdSync("am start-activity -W -a '" + activity + "'").contains("ok")
                }
                if (success) {
                    return true
                } else {
                    com.omarea.common.ui.AppToast.show(context, context.getString(R.string.kr_slice_activity_fail), Toast.LENGTH_SHORT)
                    return false
                }
            } catch (ex: Exception) {
                com.omarea.common.ui.AppToast.show(context, context.getString(R.string.kr_slice_activity_fail), Toast.LENGTH_SHORT)
                return false
            }
        }
    }
}
