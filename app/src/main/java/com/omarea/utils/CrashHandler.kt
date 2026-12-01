package com.omarea.utils

import android.content.Context
import android.os.Environment
import android.os.SystemClock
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
    private var initElapsedMs: Long = 0L

    fun init(ctx: Context) {
        mContext = ctx.applicationContext ?: ctx
        initElapsedMs = SystemClock.elapsedRealtime()
        mDefaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    private fun writeCrashLog(ctx: Context, payload: ByteArray) {
        val targets = ArrayList<File>(2)
        // 应用私有目录在 Android 11+ 无需存储权限即可写入，保证现场不丢失
        val privateDir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        targets.add(File(privateDir, "vtools-error.log"))
        @Suppress("DEPRECATION")
        targets.add(File(Environment.getExternalStorageDirectory().absolutePath + "/Android/vtools-error.log"))
        for (file in targets) {
            try {
                file.parentFile?.mkdirs()
                FileOutputStream(file).use { out ->
                    out.write(payload)
                    out.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun shouldTripRapidCrashBreaker(ctx: Context): Boolean {
        return try {
            val spf = ctx.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
            val uptime = SystemClock.elapsedRealtime() - initElapsedMs
            if (uptime > 10_000L) {
                spf.edit().putInt("rapid_crash_count", 0).apply()
                return false
            }
            val now = System.currentTimeMillis()
            val lastMs = spf.getLong("last_rapid_crash_ms", 0L)
            val count = if (now - lastMs <= 60_000L) spf.getInt("rapid_crash_count", 0) + 1 else 1
            spf.edit()
                .putLong("last_rapid_crash_ms", now)
                .putInt("rapid_crash_count", count)
                .apply()
            count >= 2
        } catch (_: Exception) {
            false
        }
    }

    override fun uncaughtException(thread: Thread, ex: Throwable) {
        val ctx = mContext
        try {
            val trace = StringWriter()
            ex.printStackTrace(PrintWriter(trace))
            val header = ex.message ?: ex.javaClass.name
            val payload = (header + "\n\n" + trace.toString()).toByteArray(Charset.defaultCharset())
            if (ctx != null) {
                writeCrashLog(ctx, payload)
            }
        } catch (_: Exception) {
        }
        AppErrorLogcatUtils().catLogInfo2File(android.os.Process.myPid())
        ctx?.run {
            val rapidCrash = shouldTripRapidCrashBreaker(this)
            // 常驻通知现在由 KeepAliveService 的宿主渲染；这里不再碰通知，
            // 只在自动退出时重启自己，随后由 daemon 的亮屏拉活路径把 App 和通知一起带回来。
            if (!rapidCrash && getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE).getBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, true)) {
                // 崩溃退出只重启自己，不动无障碍服务：
                // 这里曾经把 Scene 无障碍从 enabled_accessibility_services 里移除，
                // 一次崩溃就会永久失去场景模式与低延迟切换，用户只能手动回系统设置里重开。
                // 设置保留时，系统会在 App 进程回来（开机广播、daemon 拉活）后自动重新绑定。
                KeepShellPublic.doCmdSync("killall -9 $packageName || am force-stop $packageName")
            } else {
                mDefaultHandler?.uncaughtException(thread, ex)
            }
        }
    }
}
