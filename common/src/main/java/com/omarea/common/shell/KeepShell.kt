package com.omarea.common.shell

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.*
import java.util.concurrent.locks.ReentrantLock


/**
 * Created by Hello on 2018/01/23.
 */
public class KeepShell(private var rootMode: Boolean = true) {
    @Volatile
    private var p: Process? = null
    @Volatile
    private var out: OutputStream? = null
    @Volatile
    private var reader: BufferedReader? = null
    @Volatile
    private var currentIsIdle = true // 是否处于闲置状态
    public val isIdle: Boolean
        get() {
            return currentIsIdle
        }

    //尝试退出命令行程序
    public fun tryExit() {
        try {
            out?.close()
        } catch (ex: Exception) {
        }
        try {
            reader?.close()
        } catch (ex: Exception) {
        }
        try {
            p?.errorStream?.close()
        } catch (ex: Exception) {
        }
        try {
            p?.destroyForcibly()
        } catch (ex: Exception) {
        }
        enterLockTime = 0L
        out = null
        reader = null
        p = null
        currentIsIdle = true
    }

    private val mLock = ReentrantLock()
    private val LOCK_TIMEOUT = 10000L
    @Volatile
    private var enterLockTime = 0L

    private var checkRootState =
            // "if [[ \$(id -u 2>&1) == '0' ]] || [[ \$(\$UID) == '0' ]] || [[ \$(whoami 2>&1) == 'root' ]] || [[ \$(\$USER_ID) == '0' ]]; then\n" +
            "if [[ \$(id -u 2>&1) == '0' ]] || [[ \$(\$UID) == '0' ]] || [[ \$(whoami 2>&1) == 'root' ]] || [[ \$(set | grep 'USER_ID=0') == 'USER_ID=0' ]]; then\n" +
                    "  echo 'success'\n" +
                    "else\n" +
                    "if [[ -d /cache ]]; then\n" +
                    "  echo 1 > /cache/vtools_root\n" +
                    "  if [[ -f /cache/vtools_root ]] && [[ \$(cat /cache/vtools_root) == '1' ]]; then\n" +
                    "    echo 'success'\n" +
                    "    rm -rf /cache/vtools_root\n" +
                    "    return\n" +
                    "  fi\n" +
                    "fi\n" +
                    "exit 1\n" +
                    "exit 1\n" +
                    "fi\n"

    fun checkRoot(): Boolean {
        val r = doCmdSync(checkRootState).toLowerCase(Locale.getDefault())
        return if (r == "error" || r.contains("permission denied") || r.contains("not allowed") || r.equals("not found")) {
            if (rootMode) {
                tryExit()
            }
            false
        } else if (r.contains("success")) {
            true
        } else {
            if (rootMode) {
                tryExit()
            }
            false
        }
    }

    @Synchronized
    private fun getRuntimeShell() {
        if (p != null) return
        val getSu = Thread(Runnable {
            var locked = false
            try {
                mLock.lockInterruptibly()
                locked = true
                enterLockTime = System.currentTimeMillis()
                p = if (rootMode) ShellExecutor.getSuperUserRuntime() else ShellExecutor.getRuntime()
                out = p!!.outputStream
                reader = p!!.inputStream.bufferedReader()
                if (rootMode) {
                    out?.run {
                        write(checkRootState.toByteArray(Charset.defaultCharset()))
                        flush()
                    }
                }
                val proc = p
                Thread(Runnable {
                    try {
                        proc?.errorStream?.bufferedReader()?.use { errorReader ->
                            while (true) {
                                val errLine = errorReader.readLine() ?: break
                                Log.e("KeepShellPublic", errLine)
                            }
                        }
                    } catch (ex: Exception) {
                        Log.e("c", "" + ex.message)
                    }
                }).start()
            } catch (ex: Exception) {
                Log.e("getRuntime", "" + ex.message)
            } finally {
                enterLockTime = 0L
                // 只有真正拿到锁的线程才能 unlock；等待锁时被 interrupt 的线程并未持有锁
                if (locked) {
                    try {
                        mLock.unlock()
                    } catch (ex: IllegalMonitorStateException) {
                    }
                }
            }
        })
        getSu.start()
        getSu.join(10000)
        if (getSu.state != Thread.State.TERMINATED) {
            // 启动线程仍卡在 su 授权/写入：中断并回收进程，避免它继续占着 mLock 让后续命令永久等待
            enterLockTime = 0L
            getSu.interrupt()
            tryExit()
        }
    }

    private var br = "\n\n".toByteArray(Charset.defaultCharset())

    private val shellOutputCache = StringBuilder()
    private val startTag = "|SH>>|"
    private val endTag = "|<<SH|"
    private val startTagBytes = "\necho '$startTag'\n".toByteArray(Charset.defaultCharset())
    private val endTagBytes = "\necho '$endTag'\n".toByteArray(Charset.defaultCharset())

    //执行脚本
    public fun doCmdSync(cmd: String): String {
        if (mLock.isLocked && enterLockTime > 0 && System.currentTimeMillis() - enterLockTime > LOCK_TIMEOUT) {
            tryExit()
            Log.e("doCmdSync-Lock", "线程等待超时${System.currentTimeMillis()} - $enterLockTime > $LOCK_TIMEOUT")
        }
        getRuntimeShell()

        // 等待锁时被 interrupt 不应把 InterruptedException 抛给调用方：恢复中断标记并按现有约定返回 "error"
        try {
            mLock.lockInterruptibly()
        } catch (ex: InterruptedException) {
            Thread.currentThread().interrupt()
            return "error"
        }
        try {
            enterLockTime = System.currentTimeMillis()
            currentIsIdle = false
            val currentReader = reader ?: return "error"
            val currentOut = out ?: return "error"

            currentOut.write(startTagBytes)
            currentOut.write(cmd.toByteArray(Charset.defaultCharset()))
            currentOut.write(endTagBytes)
            currentOut.flush()

            shellOutputCache.clear()
            var unstart = true
            var finished = false
            while (true) {
                val line = currentReader.readLine() ?: break
                if (line.contains(endTag)) {
                    shellOutputCache.append(line.substring(0, line.indexOf(endTag)))
                    finished = true
                    break
                } else if (line.contains(startTag)) {
                    shellOutputCache.clear()
                    shellOutputCache.append(line.substring(line.indexOf(startTag) + startTag.length))
                    unstart = false
                } else if (!unstart) {
                    shellOutputCache.append(line)
                    shellOutputCache.append("\n")
                }
            }
            if (!finished) {
                // shell 在结束标记之前退出/EOF：绝不能把残留缓存当作成功结果返回
                tryExit()
                return "error"
            }
            return shellOutputCache.toString().trim()
        }
        catch (e: Exception) {
            tryExit()
            Log.e("KeepShellAsync", "" + e.message)
            return "error"
        } finally {
            enterLockTime = 0L
            mLock.unlock()

            currentIsIdle = true
        }
    }

    // 执行脚本，并对结果进行ResourceID翻译
    public fun doCmdSync(shellCommand: String, shellTranslation: ShellTranslation): String {
        val rows = doCmdSync(shellCommand).split("\n")
        if (rows.isNotEmpty()) {
            return shellTranslation.resolveRows(rows)
        } else {
            return ""
        }
    }
}
