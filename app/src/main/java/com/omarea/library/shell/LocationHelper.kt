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
    fun enableGPS(): Boolean {
        // 1:GPS      2:GPRS WIFI      3: ALL
        return applyLocationMode("3")
    }

    /**
     * 禁用GPS
     */
    fun disableGPS(): Boolean {
        return applyLocationMode("0")
    }

    /**
     * 禁用定位
     */
    fun disableLocation(): Boolean {
        return applyLocationMode("0")
    }

    /**
     * 写入 location_mode 并回读确认。
     *
     * location_mode 自 API 28 起由 LocationManagerService 托管，
     * 部分 ROM 会在 settings put 之后立刻把值覆盖回去 ——
     * 原来只下发不同读，用户以为"已关 GPS"而实际没关（静默失效）。
     * 回读不一致时退回 svc location，再不一致就如实返回 false。
     */
    private fun applyLocationMode(mode: String): Boolean {
        val result = KeepShellPublic.doCmdSync(
            "settings put secure location_mode $mode\n" +
            "settings get secure location_mode"
        )
        if (result != "error" && result.trim().endsWith(mode)) {
            return true
        }
        // 兜底：直接走 location service
        val svc = if (mode == "0") "disable" else "enable"
        val fallback = KeepShellPublic.doCmdSync(
            "svc location $svc\n" +
            "settings get secure location_mode"
        )
        return fallback != "error" && fallback.trim().endsWith(mode)
    }
}
