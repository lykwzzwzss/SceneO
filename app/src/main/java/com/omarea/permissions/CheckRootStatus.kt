package com.omarea.permissions

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import androidx.core.content.PermissionChecker
import com.omarea.Scene
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.ui.DialogHelper
import com.omarea.utils.CommonCmds
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlin.system.exitProcess

/**
 * 检查获取root权限
 * Created by helloklf on 2017/6/3.
 */

public class CheckRootStatus(var context: Context, private val next: Runnable? = null, private var disableSeLinux: Boolean = false, private val skip: Runnable? = null) {
    var myHandler: Handler = Handler(Looper.getMainLooper())

    var therad: Thread? = null
    public fun forceGetRoot() {
        if (lastCheckResult) {
            reconcileDaemonFromUserEntry()
            if (next != null) {
                myHandler.post(next)
            }
        } else {
            // 该标志由工作线程写、由 15 秒超时线程读，必须同步，
            // 否则超时线程可能读到陈旧的 false，在 root 已经成功时误弹超时对话框。
            val completed = java.util.concurrent.atomic.AtomicBoolean(false)
            therad = Thread {
                setRootStatus(KeepShellPublic.checkRoot())

                if (!completed.compareAndSet(false, true)) {
                    return@Thread
                }

                if (lastCheckResult) {
                    reconcileDaemonFromUserEntry()
                    if (disableSeLinux) {
                        KeepShellPublic.doCmdSync(CommonCmds.DisableSELinux)
                    }
                    if (next != null) {
                        myHandler.post(next)
                    }
                } else {
                    myHandler.post {
                        KeepShellPublic.tryExit()

                        val view = LayoutInflater.from(context).inflate(R.layout.dialog_root_rejected, null)
                        DialogHelper.customDialog(context, view, false).apply {
                            view.findViewById<View>(R.id.btn_retry).setOnClickListener {
                                dismiss()

                                KeepShellPublic.tryExit()
                                if (therad != null && therad!!.isAlive && !therad!!.isInterrupted) {
                                    therad!!.interrupt()
                                    therad = null
                                }
                                forceGetRoot()
                            }
                            view.findViewById<View>(R.id.btn_skip).setOnClickListener {
                                dismiss()
                                skip?.run {
                                    myHandler.post(skip)
                                }
                                //android.os.Process.killProcess(android.os.Process.myPid())
                            }
                        }

                    }
                }
            }
            therad!!.start()
            Thread {
                Thread.sleep(1000 * 15)

                if (!completed.get()) {
                    KeepShellPublic.tryExit()
                    myHandler.post {
                        val view = LayoutInflater.from(context).inflate(R.layout.dialog_root_timeout, null)
                        DialogHelper.customDialog(context, view, false).apply {
                            view.findViewById<View>(R.id.btn_retry).setOnClickListener {
                                if (therad != null && therad!!.isAlive && !therad!!.isInterrupted) {
                                    therad!!.interrupt()
                                    therad = null
                                }
                                forceGetRoot()
                            }
                            view.findViewById<View>(R.id.btn_exit).setOnClickListener {
                                dismiss()

                                exitProcess(0)
                                //android.os.Process.killProcess(android.os.Process.myPid())
                            }
                        }
                    }
                }
            }.start()
        }
    }

    companion object {
        @Volatile
        private var rootStatus = false

        public fun checkRootAsync() {
            GlobalScope.launch(Dispatchers.IO) {
                setRootStatus(KeepShellPublic.checkRoot())
            }
        }

        public fun syncCheckRoot(): Boolean {
            val root = KeepShellPublic.checkRoot()
            setRootStatus(root)
            return root
        }

        // 最后的ROOT检测结果
        val lastCheckResult: Boolean
            get() {
                return rootStatus
            }

        private fun setRootStatus(root: Boolean) {
            rootStatus = root
            Scene.setBoolean("root", root)
        }

        private fun reconcileDaemonFromUserEntry() {
            GlobalScope.launch(Dispatchers.IO) {
                com.omarea.utils.KeepAliveManager.reconcileInstalledDaemon(Scene.context)
            }
        }
    }
}
