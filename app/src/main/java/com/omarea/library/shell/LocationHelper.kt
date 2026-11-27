package com.omarea.library.shell

import android.os.Build
import com.omarea.common.shell.KeepShellPublic

/**
 * 定位功能开关
 */
class LocationHelper {
    /**
     * 启用GPS
     */
    fun enableGPS() {
        // 1:GPS      2:GPRS WIFI      3: ALL
        KeepShellPublic.doCmdSync("settings put secure location_mode 3")
    }

    /**
     * 禁用GPS
     */
    fun disableGPS() {
        KeepShellPublic.doCmdSync("settings put secure location_mode 0")
    }

    /**
     * 禁用定位
     */
    fun disableLocation() {
        KeepShellPublic.doCmdSync("settings put secure location_mode 0")
    }
}
