package com.omarea.data.customer

import android.content.Context
import android.os.BatteryManager
import com.omarea.common.shell.KernelProrp
import com.omarea.data.EventType
import com.omarea.data.GlobalStatus
import com.omarea.data.IEventReceiver
import com.omarea.library.basic.ScreenState
import com.omarea.model.BatteryStatus
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.store.BatteryHistoryStore
import com.omarea.store.SpfConfig
import java.util.*
import java.util.concurrent.Executors
import kotlin.math.abs

class PowerUtilizationCurve(context: Context) : IEventReceiver {
    private val appContext: Context = context.applicationContext ?: context
    private val storage = BatteryHistoryStore(context)
    private val screenState = ScreenState(context)
    private var timer: Timer? = null
    private var batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    private var globalSPF = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
    private val pendingBatch = ArrayList<BatteryStatus>(16)

    companion object {
        // 采样间隔（毫秒）
        public val SAMPLING_INTERVAL: Long = 3000
        private const val BATCH_FLUSH_SIZE = 15
        private const val MAX_PENDING_SIZE = 200
        private val dbExecutor = Executors.newSingleThreadExecutor()

        @Volatile
        private var activeInstance: PowerUtilizationCurve? = null

        fun clearHistory(storage: BatteryHistoryStore, onCleared: (Boolean) -> Unit) {
            dbExecutor.execute {
                val context = activeInstance?.appContext ?: com.omarea.Scene.context
                if (!com.omarea.utils.KeepAliveManager.clearDaemonCurves(context, charge = false)) {
                    onCleared(false)
                    return@execute
                }
                val cleared = storage.clearData()
                if (cleared) activeInstance?.pendingBatch?.clear()
                onCleared(cleared)
            }
        }
    }

    override fun eventFilter(eventType: EventType): Boolean {
        return when (eventType) {
            EventType.SCREEN_ON,
            EventType.SCREEN_OFF,
            EventType.POWER_CONNECTED,
            EventType.POWER_DISCONNECTED,
            EventType.BATTERY_CHANGED -> true
            else -> false
        }
    }

    // 充电前的电量
    private var capacityBeforeRecharge = -1
    override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
        if (com.omarea.utils.KeepAliveManager.isDaemonManagingCurves(appContext)) {
            cancelUpdate()
            return
        }
        when (eventType) {
            EventType.SCREEN_ON -> startUpdate()
            EventType.SCREEN_OFF -> {
                cancelUpdate()
                dbExecutor.execute {
                    recordSampleLocked()
                    flushBatchLocked()
                }
            }
            EventType.POWER_CONNECTED -> {
                capacityBeforeRecharge = GlobalStatus.batteryCapacity
                dbExecutor.execute { flushBatchLocked() }
            }
            EventType.POWER_DISCONNECTED -> {
                val shouldClear = (GlobalStatus.batteryCapacity > 85 && GlobalStatus.batteryCapacity - capacityBeforeRecharge > 1) ||
                    GlobalStatus.batteryCapacity - capacityBeforeRecharge > 40
                dbExecutor.execute {
                    if (shouldClear) {
                        pendingBatch.clear()
                        storage.clearData()
                    } else {
                        flushBatchLocked()
                    }
                }
                startUpdate()
            }
            EventType.BATTERY_CHANGED -> {
                if (GlobalStatus.batteryStatus != BatteryManager.BATTERY_STATUS_CHARGING) {
                    capacityBeforeRecharge = GlobalStatus.batteryCapacity
                }
                startUpdate()
            }
            else -> {
            }
        }
    }

    override val isAsync: Boolean
        get() = true

    override fun onSubscribe() {
        activeInstance = this
        if (!com.omarea.utils.KeepAliveManager.isDaemonManagingCurves(appContext)) {
            startUpdate()
        }
    }

    override fun onUnsubscribe() {
        dbExecutor.execute { flushBatchLocked() }
        if (activeInstance === this) {
            activeInstance = null
        }
    }

    @Synchronized
    private fun startUpdate() {
        if (com.omarea.utils.KeepAliveManager.isDaemonManagingCurves(appContext)) {
            cancelUpdate()
            return
        }
        if (screenState.isScreenOn()) {
            if (timer == null) {
                timer = Timer().apply {
                    scheduleAtFixedRate(object : TimerTask() {
                        override fun run() {
                            dbExecutor.execute { saveLogLocked() }
                        }
                    }, 0, SAMPLING_INTERVAL)
                }
            }
        }
    }

    private fun updateBatteryStatus() {
        GlobalStatus.batteryCurrentNow = (
            batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) /
                globalSPF.getInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
        )
        GlobalStatus.batteryCapacity = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

        val batteryStatus = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
        if (batteryStatus != BatteryManager.BATTERY_STATUS_UNKNOWN) {
            GlobalStatus.batteryStatus = batteryStatus
        }

        GlobalStatus.updateBatteryTemperature()
    }

    private fun parseMeasuredTemp(rawStr: String?): Double? {
        if (rawStr == null || rawStr == "NA") return null
        val raw = rawStr.toDoubleOrNull() ?: return null
        return if (raw in -400.0..1200.0) raw / 10.0 else null
    }

    private fun recordSampleLocked() {
        // Rust scene_daemon 声明支持 curve 能力时由其单源采样，避免双端重复写入
        com.omarea.utils.KeepAliveManager.runAppCurveWrite(appContext) {
            recordSampleInnerLocked()
        }
    }

    private fun recordSampleInnerLocked() {
        if (GlobalStatus.batteryCapacity < 1 || GlobalStatus.batteryStatus == BatteryManager.BATTERY_STATUS_UNKNOWN) {
            updateBatteryStatus()
        } else {
            GlobalStatus.batteryCurrentNow = (
                batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) /
                    globalSPF.getInt(SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT, SpfConfig.GLOBAL_SPF_CURRENT_NOW_UNIT_DEFAULT)
            )
        }

        val bat = KernelProrp.getProps(
            listOf(
                "/sys/class/power_supply/battery/voltage_now",
                "/sys/class/power_supply/battery/temp"
            )
        )
        val measuredVoltage = GlobalStatus.parseMeasuredBatteryVoltage(bat.getOrNull(0))
        val measuredTemp = parseMeasuredTemp(bat.getOrNull(1))
            ?: GlobalStatus.temperatureCurrent.toDouble()

        val status = BatteryStatus().apply {
            time = System.currentTimeMillis()
            this.temperature = measuredTemp
            status = GlobalStatus.batteryStatus
            io = GlobalStatus.batteryCurrentNow.toInt()
            powerMw = if (measuredVoltage != null) abs(io * measuredVoltage).toInt() else -1
            screenOn = screenState.isScreenOn()
            capacity = GlobalStatus.batteryCapacity
            packageName = ModeSwitcher.getCurrentPowermodeApp()
            mode = ModeSwitcher.getCurrentPowerMode()
        }

        pendingBatch.add(status)
        if (pendingBatch.size > MAX_PENDING_SIZE) {
            pendingBatch.subList(0, pendingBatch.size - MAX_PENDING_SIZE).clear()
        }
    }

    private fun saveLogLocked() {
        recordSampleLocked()
        if (pendingBatch.size >= BATCH_FLUSH_SIZE) {
            flushBatchLocked()
        }
    }

    private fun flushBatchLocked() {
        if (pendingBatch.isEmpty()) return
        val snapshot = ArrayList(pendingBatch)
        if (storage.insertBatch(snapshot)) {
            val count = minOf(snapshot.size, pendingBatch.size)
            pendingBatch.subList(0, count).clear()
        }
    }

    @Synchronized
    private fun cancelUpdate() {
        timer?.run {
            cancel()
            timer = null
        }
    }
}
