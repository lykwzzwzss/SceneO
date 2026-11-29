package com.omarea.data.customer

import android.content.Context
import com.omarea.data.EventType
import com.omarea.data.GlobalStatus
import com.omarea.data.IEventReceiver
import com.omarea.utils.KeepAliveManager
import java.util.*

class BatteryReceiver(private var service: Context, override val isAsync: Boolean = true) : IEventReceiver {
    override fun eventFilter(eventType: EventType): Boolean {
        return when (eventType) {
            EventType.POWER_CONNECTED,
            EventType.POWER_DISCONNECTED,
            EventType.CHARGE_CONFIG_CHANGED -> true
            else -> false
        }
    }

    @Synchronized
    override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
        // 这里只做事件转发，不依赖已初始化的电量：早期的 POWER_CONNECTED 也要送到引擎
        when (eventType) {
            EventType.POWER_CONNECTED,
            EventType.POWER_DISCONNECTED -> KeepAliveManager.notifyDaemonPowerChanged(service)
            // 配置项已经由 SharedPreferences 监听器触发 requestConfigSync（150ms 去抖）。
            // 这里再直接调 syncDaemonConfig 会让同一次改动同步两遍，所以走同一个去抖队列。
            EventType.CHARGE_CONFIG_CHANGED -> KeepAliveManager.requestConfigSync(service)
            else -> Unit
        }
    }

    override fun onSubscribe() {}

    override fun onUnsubscribe() {}
}
