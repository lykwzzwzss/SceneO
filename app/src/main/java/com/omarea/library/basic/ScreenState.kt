package com.omarea.library.basic

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.view.Display
import android.view.WindowManager

class ScreenState(private var context: Context) {
    private val mKeyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val screenOffStatus = intArrayOf(
            Display.STATE_OFF,
            Display.STATE_DOZE,
            Display.STATE_DOZE_SUSPEND,
            Display.STATE_ON_SUSPEND
    ).toTypedArray()

    fun isScreenLocked(): Boolean {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val display = windowManager.defaultDisplay
        if (screenOffStatus.contains(display.state)) {
            return true
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            mKeyguardManager.isDeviceLocked || mKeyguardManager.isKeyguardLocked
        } else {
            mKeyguardManager.inKeyguardRestrictedInputMode() || mKeyguardManager.isDeviceLocked || mKeyguardManager.isKeyguardLocked
        }
    }

    /**
     * ⚠️ 名字与语义不符：本方法返回的是"**未锁屏**"，而不是"屏幕是否点亮"。
     *
     * isScreenLocked() 同时判断 Display.state 与 Keyguard，两者不是补集：
     * "亮屏但已锁屏"（充电常亮、解锁前的锁屏界面）会让 isScreenOn() 返回 false。
     *
     * 现有调用方（均按"未锁屏"语义使用，本轮未改动，见 .audit-ledger.md B2-09）：
     *  - data/customer/PowerUtilizationCurve.kt:113/179
     *  - scene_mode/AppSwitchHandler.kt:80/297
     *  - scene_mode/SceneTaskIntentService.kt:85（afterScreenOff 等待息屏）
     *
     * 若确实需要"屏幕是否点亮"，应改用 WindowManager.defaultDisplay.state ==
     * Display.STATE_ON，并单独提交、上真机验证息屏任务的时序，不要在本轮顺手改。
     */
    fun isScreenOn(): Boolean {
        return !isScreenLocked()
    }
}
