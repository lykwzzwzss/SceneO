package com.omarea.library.shell

import android.os.Build
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.RootFile
import java.util.*

class ThermalDisguise {
    private final val boardSensorTemp = "/sys/class/thermal/thermal_message/board_sensor_temp"
    private final val migtMaxFreq = "/sys/module/migt/parameters/glk_maxfreq"
    private final val gameServiceApp = "com.xiaomi.gamecenter.sdk.service"
    private final val gameService = "com.xiaomi.gamecenter.sdk.service/.PidService"
    private final val vtoolsStorage = "vtools.thermal.disguise"
    public fun supported (): Boolean {
        if (Build.MANUFACTURER.toUpperCase(Locale.getDefault()) == "XIAOMI") {
            if (PlatformUtils().getCPUName().equals("lahaina")) {
                if (PropsUtils.getProp("init.svc.mi_thermald") == "running") {
                    return RootFile.fileExists(boardSensorTemp)
                }
            }
        }
        return false
    }

    /**
     * 开启温控伪装。
     * 返回 false 表示 shell 报错，调用方应当提示用户，而不是静默当作成功。
     *
     * 关于 chmod 000：它必须在 echo 成功之后才执行，且必须放在最后。
     * 原顺序是 chmod 000 → (无后续 echo 保护)，一旦 echo 36500 被 SELinux 拒绝，
     * 节点就永久停在 000，期间任何读该节点的系统服务都会失败。
     * 这里改为先 echo 再 chmod 000，并在 shell 侧用 `||` 兜底：echo 失败就不锁 000。
     */
    public fun disableMessage (): Boolean {
        val result = KeepShellPublic.doCmdSync("" +
                "chmod 644 \"$boardSensorTemp\" && " +
                "echo 36500 > \"$boardSensorTemp\" && " +
                "chmod 000 \"$boardSensorTemp\" || chmod 644 \"$boardSensorTemp\"; " +
                "chmod 644 \"$migtMaxFreq\" && " +
                "echo 0 0 0 > \"$migtMaxFreq\"; " +
                "echo __MIGT_OK__; " +
                "pm disable $gameService; " +
                "pm clear $gameServiceApp; " +
                "setprop $vtoolsStorage 1; " +
                "echo __DONE__")
        return result != "error" && result.contains("__DONE__")
    }

    /**
     * 关闭温控伪装。返回 false 表示 shell 报错。
     */
    public fun resumeMessage (): Boolean {
        val result = KeepShellPublic.doCmdSync("" +
                "chmod 644 \"$boardSensorTemp\"; " +
                "chmod 644 \"$migtMaxFreq\"; " +
                "pm enable $gameService; " +
                "setprop $vtoolsStorage 0; " +
                "echo __DONE__")
        return result != "error" && result.contains("__DONE__")
    }

    public fun isDisabled (): Boolean {
        return PropsUtils.getProp(vtoolsStorage) == "1" && KeepShellPublic.doCmdSync("ls -l $boardSensorTemp").startsWith("----------")
    }
}