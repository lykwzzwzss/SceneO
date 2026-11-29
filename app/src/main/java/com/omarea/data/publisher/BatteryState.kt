package com.omarea.data.publisher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.data.GlobalStatus
import com.omarea.data.customer.BatteryReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BatteryState(private val applicationContext: Context) : BroadcastReceiver() {

    // 最后的电量百分比（用于判断是否有电量变化）
    private var lastCapacity = 0

    // 最后的充电状态（用于判断是否有状态）
    private var lastStatus = BatteryManager.BATTERY_STATUS_UNKNOWN

    // bms
    private var batteryManager: BatteryManager? = null
    private val voltageScope = CoroutineScope(Dispatchers.Main)
    private var voltageRead: Job? = null
    private var lastVoltageProbe: Long? = null
    private var lastBroadcastVoltage: Int? = null

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == null) {
            return
        }

        val pendingResult = goAsync()
        try {
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            var capacity = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1).toDouble() / 10.0f
            if (capacity == -1) {
                if (batteryManager == null) {
                    batteryManager = context.applicationContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                }
                capacity = batteryManager!!.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            }

            GlobalStatus.batteryStatus = status
            // 引擎在跑时以它的 sysfs 读数为准（通知、曲线、各页面同源）；
            // 引擎不在才退回收到的广播值。缓存读取，不做阻塞 IPC。
            val daemonBattery = com.omarea.utils.KeepAliveManager.cachedDaemonBattery()
            val useDaemon = daemonBattery != null && daemonBattery.capacity > 0
            if (useDaemon) {
                capacity = daemonBattery!!.capacity
                GlobalStatus.batteryCurrentNow = daemonBattery.currentMilliamps
                if (daemonBattery.temperatureC in 1.0..100.0) {
                    GlobalStatus.setBatteryTemperature(daemonBattery.temperatureC)
                }
                if (daemonBattery.millivolts > 0) {
                    GlobalStatus.batteryVoltage = daemonBattery.millivolts / 1000.0
                }
            } else if (intent.hasExtra(BatteryManager.EXTRA_VOLTAGE)) {
                updateVoltage(intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0))
            }
            if (!useDaemon) {
                GlobalStatus.setBatteryTemperature(temp)
            }
            GlobalStatus.batteryCapacity = capacity

            // 判断是否在充电
            // val chargePlug = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1)
            // val onCharge = chargePlug == BatteryManager.BATTERY_PLUGGED_AC || chargePlug == BatteryManager.BATTERY_PLUGGED_USB || chargePlug == BatteryManager.BATTERY_PLUGGED_WIRELESS

            if (status != BatteryManager.BATTERY_STATUS_UNKNOWN && status != lastStatus) {
                lastStatus = status
                if (status.equals(BatteryManager.BATTERY_STATUS_CHARGING)) {
                    EventBus.publish(EventType.POWER_CONNECTED)
                } else if (status.equals(BatteryManager.BATTERY_STATUS_FULL)) {
                    EventBus.publish(EventType.BATTERY_FULL)
                }
            }

            if (action == Intent.ACTION_BATTERY_LOW) {
                EventBus.publish(EventType.BATTERY_LOW)
            } else if (action == Intent.ACTION_BATTERY_CHANGED) {
                EventBus.publish(EventType.BATTERY_CHANGED)
            } else if (action == Intent.ACTION_POWER_DISCONNECTED) {
                EventBus.publish(EventType.POWER_DISCONNECTED)
            } else if (action == Intent.ACTION_POWER_CONNECTED) {
                EventBus.publish(EventType.POWER_CONNECTED)
            }
            if (lastCapacity != capacity) {
                lastCapacity = capacity
                EventBus.publish(EventType.BATTERY_CAPACITY_CHANGED)
            }
        } catch (ex: Exception) {
        } finally {
            pendingResult.finish()
        }
    }

    private fun updateVoltage(raw: Int) {
        val previous = lastBroadcastVoltage
        lastBroadcastVoltage = raw
        val broadcastVolts = GlobalStatus.parseMeasuredBatteryVoltage(raw.toString()) ?: when {
            raw > 1000 -> raw / 1000.0
            raw > 100 -> raw / 100.0
            raw > 10 -> raw / 10.0
            else -> raw.toDouble()
        }
        if (previous != raw || raw > 6) {
            GlobalStatus.batteryVoltage = broadcastVolts
        }
        // Some ROMs expose only whole volts through ACTION_BATTERY_CHANGED.
        if (raw > 6 || voltageRead?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (lastVoltageProbe?.let { now - it < 5000L } == true) return
        lastVoltageProbe = now
        voltageRead = voltageScope.launch {
            val measured = withContext(Dispatchers.IO) {
                GlobalStatus.readPreciseBatteryVoltage()
            }
            if (lastBroadcastVoltage == raw) {
                GlobalStatus.batteryVoltage = measured ?: broadcastVolts
            }
        }
    }

    fun registerReceiver() {
        val batteryChangedReciver = this
        applicationContext.run {
            //启动完成
            registerReceiver(batteryChangedReciver, IntentFilter(Intent.ACTION_BOOT_COMPLETED))
            //电源连接
            registerReceiver(batteryChangedReciver, IntentFilter(Intent.ACTION_POWER_CONNECTED))
            //电源断开
            registerReceiver(batteryChangedReciver, IntentFilter(Intent.ACTION_POWER_DISCONNECTED))
            //电量变化
            registerReceiver(batteryChangedReciver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            //电量不足
            registerReceiver(batteryChangedReciver, IntentFilter(Intent.ACTION_BATTERY_LOW))
        }
        // 充电控制模块
        EventBus.subscribe(BatteryReceiver(applicationContext))
    }
}
