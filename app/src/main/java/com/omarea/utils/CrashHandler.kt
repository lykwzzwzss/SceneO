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
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        // 同一进程重复 init 时不能把自己保存成“上一个处理器”，否则兜底路径会无限递归
        if (previous !== this) {
            mDefaultHandler = previous
        }
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    private fun writeCrashLog(ctx: Context, payload: ByteArray) {
        val targets = ArrayList<File>(3)
        // 应用内部私有目录无需任何权限且不受外置存储挂载状态影响，作为最先尝试的兜底
        try {
            targets.add(File(ctx.filesDir, "vtools-error.log"))
        } catch (_: Throwable) {
        }
        try {
            // 应用专属外置目录在 Android 11+ 同样无需存储权限；可能未挂载而返回 null
            ctx.getExternalFilesDir(null)?.let { targets.add(File(it, "vtools-error.log")) }
        } catch (_: Throwable) {
        }
        try {
            @Suppress("DEPRECATION")
            targets.add(File(Environment.getExternalStorageDirectory().absolutePath + "/Android/vtools-error.log"))
        } catch (_: Throwable) {
        }
        for (file in targets) {
            try {
                file.parentFile?.mkdirs()
                FileOutputStream(file).use { out ->
                    out.write(payload)
                    out.flush()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun shouldTripRapidCrashBreaker(ctx: Context): Boolean {
        return try {
            val spf = ctx.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
            val uptime = SystemClock.elapsedRealtime() - initElapsedMs
            if (uptime > 10_000L) {
                // 必须同步 commit：apply() 异步落盘，紧接着进程就被 kill，计数可能根本没写进磁盘
                spf.edit().putInt("rapid_crash_count", 0).commit()
                return false
            }
            val now = System.currentTimeMillis()
            val lastMs = spf.getLong("last_rapid_crash_ms", 0L)
            val count = if (now - lastMs <= 60_000L) spf.getInt("rapid_crash_count", 0) + 1 else 1
            spf.edit()
                .putLong("last_rapid_crash_ms", now)
                .putInt("rapid_crash_count", count)
                .commit()
            count >= 2
        } catch (_: Throwable) {
            false
        }
    }

    override fun uncaughtException(thread: Thread, ex: Throwable) {
        val ctx = mContext
        try {
            val trace = StringWriter()
            ex.printStackTrace(PrintWriter(trace))
            // printStackTrace 已包含异常类名、message 以及完整 Caused by 链，message 为空也不会丢类型信息
            val header = ex.message ?: ex.javaClass.name
            val payload = (header + "\n\n" + trace.toString()).toByteArray(Charset.defaultCharset())
            if (ctx != null) {
                writeCrashLog(ctx, payload)
            }
        } catch (_: Throwable) {
            // OOM 等 Error 也不能让日志/熔断/收尾逻辑中断
        }
        try {
            AppErrorLogcatUtils().catLogInfo2File(android.os.Process.myPid())
        } catch (_: Throwable) {
        }
        try {
            if (ctx != null) {
                val rapidCrash = shouldTripRapidCrashBreaker(ctx)
                // 常驻通知现在由 KeepAliveService 的宿主渲染；这里不再碰通知，
                // 只在自动退出时重启自己，随后由 daemon 的亮屏拉活路径把 App 和通知一起带回来。
                if (!rapidCrash && ctx.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
                        .getBoolean(SpfConfig.GLOBAL_SPF_AUTO_EXIT, true)) {
                    // 崩溃退出只重启自己，不动无障碍服务：
                    // 这里曾经把 Scene 无障碍从 enabled_accessibility_services 里移除，
                    // 一次崩溃就会永久失去场景模式与低延迟切换，用户只能手动回系统设置里重开。
                    // 设置保留时，系统会在 App 进程回来（开机广播、daemon 拉活）后自动重新绑定。
                    KeepShellPublic.doCmdSync("killall -9 ${ctx.packageName} || am force-stop ${ctx.packageName}")
                    // 能走到这里说明进程还活着（无 Root / shell 不可用 / 两条命令都未生效），
                    // 继续落到下面的默认处理器收尾，绝不能让“主线程已死”的进程驻留。
                }
            }
        } catch (_: Throwable) {
        }
        // 快速崩溃熔断、关闭自动退出，或上面的自杀命令没有生效：统一交给系统默认处理器杀进程
        try {
            mDefaultHandler?.uncaughtException(thread, ex)
        } catch (_: Throwable) {
        }
        // 默认处理器为空或自身抛异常时的最后兜底，避免崩溃循环/僵尸进程
        try {
            android.os.Process.killProcess(android.os.Process.myPid())
        } catch (_: Throwable) {
        }
        kotlin.system.exitProcess(10)
    }
}
