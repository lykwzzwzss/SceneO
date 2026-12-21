package com.omarea.shell_utils;

import android.os.Environment;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.RootFile;

public class AppErrorLogcatUtils {
    /** 崩溃堆栈文件：CrashHandler 写入，绝不能被 logcat 覆盖。 */
    private String logPath = Environment.getExternalStorageDirectory().getAbsolutePath() + "/Android/vtools-error.log";
    /** 崩溃时抓取的 logcat 快照，与崩溃堆栈分开存放，避免异步 logcat 重定向截断刚写入的堆栈。 */
    private String logcatPath = Environment.getExternalStorageDirectory().getAbsolutePath() + "/Android/vtools-logcat.log";

    public String catLogInfo() {
        if (RootFile.INSTANCE.fileExists(logPath)) {
            String saved = KeepShellPublic.INSTANCE.doCmdSync("tail -n 400 \"" + logPath + "\"");
            if (!saved.isEmpty() && !saved.equals("error")) return saved;
        }
        if (RootFile.INSTANCE.fileExists(logcatPath)) {
            String saved = KeepShellPublic.INSTANCE.doCmdSync("tail -n 400 \"" + logcatPath + "\"");
            if (!saved.isEmpty() && !saved.equals("error")) return saved;
        }
        return KeepShellPublic.INSTANCE.doCmdSync("logcat -d -t 400 --pid " +
                android.os.Process.myPid() + " '*:E'");
    }

    public void catLogInfo2File(int pid) {
        // *:E 必须加引号，否则会被 shell 当 glob 展开后上报 "no matches"，
        // 命令直接失败，日志文件永远是 0 字节（同文件 :16 的写法就是对的）。
        // 此外本方法由 CrashHandler 在 uncaughtException 里同步调用，
        // 若此时 shell 被 dd/logcat 占住，崩溃线程会被挂住最长 10s
        // （KeepShell 的 LOCK_TIMEOUT），用户看到的是"崩溃时死机"。
        // 因此放到独立线程，不阻塞崩溃收尾。
        final String cmd = "logcat -d '*:E' --pid " + pid + " > \"" + logcatPath + "\"";
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                KeepShellPublic.INSTANCE.doCmdSync(cmd);
            }
        }, "vtools-error-logcat");
        t.setDaemon(true);
        t.start();
    }
}
