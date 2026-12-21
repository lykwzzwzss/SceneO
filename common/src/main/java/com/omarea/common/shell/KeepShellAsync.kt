package com.omarea.common.shell

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.locks.ReentrantLock

/**
 * Created by Hello on 2018/01/23.
 */
public class KeepShellAsync(private var context: Context?, private var rootMode: Boolean = true) : ShellEvents() {
    companion object {
        private val keepShells = HashMap<String, KeepShellAsync>()
        fun getInstance(key: String): KeepShellAsync {
            synchronized(keepShells) {
                if (!keepShells.containsKey(key)) {
                    keepShells.put(key, KeepShellAsync(null))
                }
                return keepShells.get(key)!!
            }
        }

        fun destoryInstance(key: String) {
            synchronized(keepShells) {
                if (!keepShells.containsKey(key)) {
                    return
                } else {
                    val keepShell = keepShells.get(key)!!
                    keepShells.remove(key)
                    keepShell.tryExit()
                }
            }
        }

        fun destoryAll() {
            synchronized(keepShells) {
                while (keepShells.isNotEmpty()) {
                    val key = keepShells.keys.first()
                    val keepShell = keepShells.get(key)!!
                    keepShells.remove(key)
                    keepShell.tryExit()
                }
            }
        }
    }

    @Volatile
    private var p: Process? = null
    @Volatile
    private var out: BufferedWriter? = null
    private var handler: Handler = Handler(Looper.getMainLooper())
    private val mLock = ReentrantLock()

    fun setHandler(handler: Handler) {
        this.processHandler = handler
    }

    private fun showMsg(msg: String) {
        try {
            if (context != null)
                handler.post {
                    com.omarea.common.ui.AppToast.show(context, msg, Toast.LENGTH_SHORT)
                }
        } catch (ex: Exception) {
        }
    }

    //尝试退出命令行程序
    public fun tryExit() {
        mLock.lock()
        try {
            try {
                out?.close()
            } catch (ex: Exception) {
            }
            out = null
            try {
                p?.destroy()
            } catch (ex: Exception) {
            }
            p = null
        } finally {
            mLock.unlock()
        }
    }

    //获取ROOT超时时间
    private val GET_ROOT_TIMEOUT = 20000L
    // threadStarted / startGeneration / cmdsCache 均由 mLock 保护
    private var threadStarted = false
    private var startGeneration = 0
    private var cmdsCache = StringBuilder()

    private fun getRuntimeShell(cmd: String?, error: Runnable?) {
        var generation = 0
        mLock.lock()
        try {
            if (threadStarted) {
                if (cmd != null) {
                    cmdsCache.append(cmd)
                    cmdsCache.append("\n\n")
                }
                return
            }
            threadStarted = true
            startGeneration++
            generation = startGeneration
        } finally {
            mLock.unlock()
        }

        val thread = Thread(Runnable {
            var startFailed = false
            var notifyFailure = false
            try {
                tryExit()
                p = if (rootMode) ShellExecutor.getSuperUserRuntime() else ShellExecutor.getRuntime()

                if (processHandler != null) {
                    processHandler!!.sendMessage(processHandler!!.obtainMessage(PROCESS_EVENT_STAR))
                }
                val proc = p
                if (proc != null) {
                    Thread(Runnable {
                        val bufferedreader = BufferedReader(InputStreamReader(proc.inputStream))
                        try {
                            while (true) {
                                val line = bufferedreader.readLine()
                                if (line != null) {
                                    if (processHandler != null) {
                                        processHandler!!.sendMessage(processHandler!!.obtainMessage(PROCESS_EVENT_CONTENT, line))
                                    }
                                } else {
                                    break
                                }
                            }
                        } catch (ex: Exception) {
                        } finally {
                            try {
                                bufferedreader.close()
                            } catch (_: Exception) {
                            }
                        }
                    }).start()
                    Thread(Runnable {
                        val bufferedreader = BufferedReader(InputStreamReader(proc.errorStream))
                        try {
                            while (true) {
                                val line = bufferedreader.readLine()
                                if (line != null) {
                                    if (processHandler != null) {
                                        processHandler!!.sendMessage(processHandler!!.obtainMessage(PROCESS_EVENT_ERROR_CONTENT, line))
                                    }
                                } else {
                                    break
                                }
                            }
                        } catch (ex: Exception) {
                        } finally {
                            try {
                                bufferedreader.close()
                            } catch (_: Exception) {
                            }
                        }
                    }).start()
                }
                val writer = proc?.outputStream?.bufferedWriter()
                mLock.lock()
                try {
                    out = writer
                    if (writer == null) {
                        startFailed = true
                    } else if (cmd != null) {
                        writer.write(cmd)
                        writer.write("\n\n")
                        if (cmdsCache.isNotEmpty()) {
                            writer.write(cmdsCache.toString())
                            cmdsCache = StringBuilder()
                        }
                        writer.flush()
                    }
                } finally {
                    mLock.unlock()
                }
            } catch (e: Exception) {
                if (out == null) {
                    startFailed = true
                } else {
                    notifyFailure = true
                }
            } finally {
                // 先复位“正在启动”标记，再触发失败回调：回调里的 doCmd(cmd, true) 需要能真正发起下一次启动
                var currentAttempt = false
                mLock.lock()
                try {
                    currentAttempt = generation == startGeneration
                    if (currentAttempt && startFailed) {
                        // 仍处于“启动中”时先清理进程，避免其他线程抢先发起的新启动被这次 tryExit 误杀
                        tryExit()
                    }
                    if (currentAttempt) {
                        threadStarted = false
                    }
                } finally {
                    mLock.unlock()
                }
                if (currentAttempt) {
                    if (startFailed) {
                        error?.run()
                    } else if (notifyFailure) {
                        showMsg("获取ROOT权限失败！")
                    }
                }
            }
        })
        thread.start()
        handler.postDelayed({
            var timedOut = false
            mLock.lock()
            try {
                if (threadStarted && generation == startGeneration) {
                    // 使本次启动的 generation 失效，防止旧的启动线程在超时后回写 threadStarted；
                    // 在仍持有 mLock 时回收进程，避免刚被别人发起的新启动被误杀
                    startGeneration++
                    tryExit()
                    threadStarted = false
                    timedOut = true
                }
            } finally {
                mLock.unlock()
            }
            if (timedOut) {
                thread.interrupt()
                if (error != null) {
                    error.run()
                } else {
                    showMsg("获取Root权限超时！")
                }
            }
        }, GET_ROOT_TIMEOUT)
    }

    //执行脚本
    public fun doCmd(cmd: String, isRedo: Boolean = false) {
        mLock.lock()
        try {
            val writer = out
            if (p == null || isRedo || writer == null) {
                mLock.unlock()
                getRuntimeShell(cmd, Runnable {
                    //重试一次
                    if (!isRedo)
                        doCmd(cmd, true)
                    else
                        showMsg("Failed execution action!\nError message : Unable to obtain Root permissions\n\n\ncommand : \r\n$cmd")
                })
                return
            } else {
                writer.write(cmd)
                writer.write("\n\n")
                writer.flush()
            }
        } catch (e: IOException) {
            //重试一次
            if (!isRedo)
                doCmd(cmd, true)
            else
                showMsg("Failed execution action!\nError message : " + e.message + "\n\n\ncommand : \r\n" + cmd)
        } finally {
            if (mLock.isHeldByCurrentThread) {
                mLock.unlock()
            }
        }
    }
}
