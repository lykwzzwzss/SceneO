package com.omarea.library.shell

import android.content.Context
import android.util.Log
import com.omarea.common.shared.FileWrite
import com.omarea.common.shared.RawText
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile
import com.omarea.vtools.R
import java.nio.charset.Charset

public class CGroupMemoryUtlis(private val context: Context) {
    companion object {
        // 在 init() 的锁内写入、在 setGroup() 的锁外读取（任意线程），必须 volatile
        @Volatile private var supported: Boolean? = null
        @Volatile private var memcgShell: String? = null
        public val inited: Boolean
            get () {
                return memcgShell != null
            }
    }

    public val isSupported: Boolean
        get() {
            supported?.let { return it }
            // 探测本身是两次 root 往返，多线程并发首次取值会各跑一遍。
            // 用类级锁保证只探测一次（结果幂等，锁内再查一次即可）。
            synchronized(CGroupMemoryUtlis::class.java) {
                supported?.let { return it }
                val detected = RootFile.fileExists("/dev/memcg/tasks") || RootFile.fileExists("/sys/fs/cgroup/memory/tasks")
                supported = detected
                return detected
            }
        }

    @Synchronized
    public fun init() {
        // memcgShell 为null为未初始化或初始化失败状态，需要先执行初始化
        // 加锁原因：init() 会被 setGroup() 从多个线程（切换应用的后台线程、
        // 悬浮窗 TimerTask）调用，原来的 check-then-act 会让并发调用各自
        // 重写两个 shell 脚本并重跑 init 脚本，既浪费 root 往返，
        // 也可能读到对方写了一半的文件。
        if (memcgShell == null && isSupported) {
            val initShell = RawText.getRawText(context, R.raw.memcg_set_init).toByteArray(Charset.defaultCharset())
            val execShell = RawText.getRawText(context, R.raw.memcg_set).toByteArray(Charset.defaultCharset())
            val initOutName = "memcg_set_init.sh"
            val execOutName = "memcg_set.sh"
            if (
                    FileWrite.writePrivateFile(initShell, initOutName, context) &&
                    FileWrite.writePrivateFile(execShell, execOutName, context)
            ) {
                val shellPath = FileWrite.getPrivateFilePath(context, initOutName)
                KeepShellPublic.doCmdSync("sh $shellPath")
                val fullExecPath = FileWrite.getPrivateFilePath(context, execOutName)
                memcgShell = "sh $fullExecPath '%s' '%s' > /dev/null 2>&1 &"
            }
        }
    }

    public fun setGroup(packageName: String, group: String) {
        if (!isSupported) {
            return
        }

        init()

        // 取到局部快照再用：init() 之外 memcgShell 可能被并发改写，
        // 直接 memcgShell!! + String.format 中间存在 NPE 窗口。
        val shell = memcgShell
        if (shell != null) {
            val groupPath = (if (group.isNotEmpty()) {
                ("/$group")
            } else {
                ""
            })
            val cmd = String.format(shell, packageName, groupPath)
            KeepShellPublic.doCmdSync(cmd)
        } else {
            Log.e("Scene", "CGroup Init Fail!")
            return
        }
    }
}