package com.omarea.data.publisher

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.omarea.data.EventBus
import com.omarea.data.EventType

/**
 * 监听屏幕开关事件
 * Created by Hello on 2018/01/23.
 */
class ScreenState(private var context: Context) : BroadcastReceiver() {
    private var handler = Handler(Looper.getMainLooper())

    // 本次"点亮周期"是否已经投递过 SCREEN_ON。
    // 只在主线程读写（广播回调与 handler 都在主线程）。
    private var screenOnPublished = false

    // 延迟投递令牌：后到的点亮类广播必须让先前排队的延迟投递失效。
    private var screenOnToken = 0

    /**
     * 投递 SCREEN_ON，同一"点亮周期"内只投递一次。
     *
     * 修复点：原先 ACTION_USER_PRESENT 立即投递，而 ACTION_SCREEN_ON / USER_UNLOCKED
     * 另走 5500ms 延迟投递，两者去重判据只有 `ms == lastChange`。
     * 在无安全锁的设备上 USER_PRESENT 先到、SCREEN_ON 随后到达时，
     * SCREEN_ON 会重设 lastChange 并在 5.5 秒后再投递一次，上层收到两个 SCREEN_ON。
     */
    private fun publishScreenOnOnce() {
        if (screenOnPublished) {
            return
        }
        screenOnPublished = true
        EventBus.publish(EventType.SCREEN_ON)
    }
    override fun onReceive(p0: Context?, p1: Intent?) {
        if (p1 == null) {
            return
        }
        val pendingResult = goAsync()

        // goAsync() 之后必须保证 finish()：分支内 onBroadcast / EventBus.publish
        // 都可能抛异常，若只在末尾普通语句里 finish，异常路径会让广播无法结束。
        // 与 BatteryState.onReceive 的写法保持一致。
        try {
            when (p1.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    com.omarea.library.device.ScreenOffBattery.onBroadcast(p0, p1.action)
                    // 灭屏开启新的点亮周期，并让任何尚未执行的延迟投递失效
                    screenOnPublished = false
                    screenOnToken++
                    EventBus.publish(EventType.SCREEN_OFF)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    com.omarea.library.device.ScreenOffBattery.onBroadcast(p0, p1.action)
                }
                Intent.ACTION_USER_PRESENT -> {
                    // 已解锁，直接投递；同时让 SCREEN_ON 排下的延迟投递失效
                    screenOnToken++
                    publishScreenOnOnce()
                }
                Intent.ACTION_USER_UNLOCKED,
                Intent.ACTION_SCREEN_ON -> {
                    if (p1.action == Intent.ACTION_SCREEN_ON) {
                        com.omarea.library.device.ScreenOffBattery.onBroadcast(p0, p1.action)
                    }
                    val token = ++screenOnToken
                    try {
                        handler.postDelayed({
                            if (token == screenOnToken) {
                                try {
                                    val mKeyguardManager = p0!!.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                                    if (!(mKeyguardManager.isKeyguardLocked || mKeyguardManager.inKeyguardRestrictedInputMode())) {
                                        publishScreenOnOnce()
                                    }
                                } catch (ex: Exception) {
                                }
                            }
                        }, 5500)
                    } catch (ex: Exception) {
                    }
                }
            }
        } finally {
            pendingResult.finish()
        }
    }

    fun autoRegister(): ScreenState {
        val c = if (context.applicationContext != null) context.applicationContext else context
        c.registerReceiver(this, IntentFilter(Intent.ACTION_SCREEN_OFF))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            c.registerReceiver(this, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        }
        c.registerReceiver(this, IntentFilter(Intent.ACTION_SCREEN_ON))
        c.registerReceiver(this, IntentFilter(Intent.ACTION_USER_PRESENT))
        c.registerReceiver(this, IntentFilter(Intent.ACTION_POWER_CONNECTED))

        return this;
    }

    fun unRegister() {
        val c = if (context.applicationContext != null) context.applicationContext else context
        c.unregisterReceiver(this)
    }
}
