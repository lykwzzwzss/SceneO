package com.omarea.library.shell

import android.content.Context
import android.provider.Settings
import com.omarea.common.shell.KeepShellPublic

// 勿扰模式
class ZenModeUtils(private val context: Context) {
    /*
        // 静音模式（基本已经被勿扰模式取代）
        val audioManager = this.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
    */

    // 从 Settings.Global 复制的
    val ZEN_MODE_OFF = 0

    // val ZEN_MODE_IMPORTANT_INTERRUPTIONS = 1
    val ZEN_MODE_NO_INTERRUPTIONS = 2
    // val ZEN_MODE_ALARMS = 3

    // putInt 返回 Boolean：true = 写入被系统拒绝（同时会打一条 SecurityException）。
    // 原写法语义正确但把"成功"和"失败"写在 if/else 里，很容易被读反；
    // 这里改成显式的 !put，并把 shell 回退的结果也纳入返回值。
    fun on(): Boolean = apply(ZEN_MODE_NO_INTERRUPTIONS)

    fun off(): Boolean = apply(ZEN_MODE_OFF)

    private fun apply(mode: Int): Boolean {
        val contentResolver = context.contentResolver
        // putInt 成功返回 false（未抛异常）；失败返回 true
        if (!Settings.Global.putInt(contentResolver, "zen_mode", mode)) {
            return true
        }
        // 无 WRITE_SECURE_SETTINGS 权限时走 root
        return KeepShellPublic.doCmdSync("settings put global zen_mode $mode") != "error"
    }
}