package com.omarea.shell_utils;

import android.os.Environment;

import com.omarea.common.shell.KeepShellPublic;
import com.omarea.common.shell.RootFile;

public class AppErrorLogcatUtils {
    private String logPath = Environment.getExternalStorageDirectory().getAbsolutePath() + "/Android/vtools-error.log";

    public String catLogInfo() {
        if (RootFile.INSTANCE.fileExists(logPath)) {
            String saved = KeepShellPublic.INSTANCE.doCmdSync("tail -n 400 \"" + logPath + "\"");
            if (!saved.isEmpty() && !saved.equals("error")) return saved;
        }
        return KeepShellPublic.INSTANCE.doCmdSync("logcat -d -t 400 --pid " +
                android.os.Process.myPid() + " '*:E'");
    }

    public void catLogInfo2File(int pid) {
        KeepShellPublic.INSTANCE.doCmdSync("logcat -d *:E --pid " + pid + " > \"" + logPath + "\"");
    }
}
