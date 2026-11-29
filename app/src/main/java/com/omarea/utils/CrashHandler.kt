package com.omarea.utils

import android.content.Context
import android.os.Environment
import com.omarea.common.shell.KeepShellPublic
import com.omarea.shell_utils.AppErrorLogcatUtils
import com.omarea.store.SpfConfig
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.Charset

/**
 * Created by Hello on 2017/5/24.
 */
class CrashHandler : Thread.UncaughtExceptionHandler {
    private var mContext: Context? = null
    private var mDefaultHandler: Thread.UncaughtExceptionHandler? = null

    fun init(ctx: Context) {
        mContext = ctx
        mDefaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, ex: Throwable) {
        if (ex.message != null) {
            try {
                val trace = StringWriter()
                ex.printStackTrace(PrintWriter(trace))
                val fileOutputStream = FileOutputStream(
                        File(Environment.getExternalStorageDirectory().absolutePath + "/Android/vtools-error.log"))
                fileOutputStream.write((ex.message + "\n\n" + trace.toString()).toByteArray(Charset.defaultCharset()))
                fileOutputStream.flush()
                fileOutputStream.close()
            } catch (ex: Exception) {
            }
        }
        AppErrorLogcatUtils().catLogInfo2File(android.os.Process.myPid())
        mContext?.run {
            // 常驻通知现在由 KeepAliveService 的宿主渲染；这里不再碰通知，
            // 只在自动退出时重启自己，随后由 daemon 的亮屏拉活路径把 App 和通知一起带回来。
            if (getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE).getBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, true)) {
                // 崩溃退出只重启自己，不动无障碍服务：
                // 这里曾经把 Scene 无障碍从 enabled_accessibility_services 里移除，
                // 一次崩溃就会永久失去场景模式与低延迟切换，用户只能手动回系统设置里重开。
                // 设置保留时，系统会在 App 进程回来（开机广播、daemon 拉活）后自动重新绑定。
                KeepShellPublic.doCmdSync("killall -9 $packageName || am force-stop $packageName")

                // Thread.setDefaultUncaughtExceptionHandler(mDefaultHandler)
                // throw ex
            } else {
                // val am = getSystemService (Context.ACTIVITY_SERVICE) as ActivityManager
                // am.restartPackage(getPackageName());
            }
        }
    }
}
