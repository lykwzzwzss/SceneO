package com.omarea.data

import android.os.BatteryManager
import com.omarea.common.shell.KernelProrp
import com.omarea.library.shell.BatteryUtils
import com.omarea.permissions.CheckRootStatus.Companion.lastCheckResult
import java.io.File
import java.io.IOException

object GlobalStatus {
    var temperatureCurrent = -1.0
        private set
    private var batteryTempTime = 0L
    fun setBatteryTemperature(temperature: Double) {
        batteryTempTime = System.currentTimeMillis()
        temperatureCurrent = temperature
    }

    /**
     * 获取实时温度（如果举例上次更新已过去较长时间，使用ROOT权限重新获取温度）
     */
    fun updateBatteryTemperature(): Double {
        // 将更新频率控制在>5秒
        if (lastCheckResult && System.currentTimeMillis() - 5000 >= batteryTempTime) {
            // 更新电池温度
            val temperature = BatteryUtils.getBatteryTemperature().temperature
            if (temperature > 10 && temperature < 100) {
                setBatteryTemperature(temperature)
            }
        }
        return temperatureCurrent
    }

    var batteryCapacity = -1
    private val voltageNode = File("/sys/class/power_supply/battery/voltage_now")
    @Volatile
    var batteryVoltage = -1.0

    internal fun readPreciseBatteryVoltage(): Double? {
        if (lastCheckResult) {
            parseMeasuredBatteryVoltage(KernelProrp.getProp(voltageNode.path))?.let { return it }
        }
        return try {
            parseMeasuredBatteryVoltage(voltageNode.readText())
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    // The statistics page takes a one-shot snapshot on entry, which can race the broadcast probe.
    internal fun batteryVoltageForSnapshot(): Double {
        val voltage = batteryVoltage
        return if (voltage <= 6.0 && voltage == voltage.toInt().toDouble()) {
            readPreciseBatteryVoltage() ?: voltage
        } else {
            voltage
        }
    }

    internal fun parseMeasuredBatteryVoltage(value: String?): Double? {
        val raw = value?.trim()?.toDoubleOrNull() ?: return null
        val volts = when {
            raw > 100_000.0 -> raw / 1_000_000.0
            raw > 100.0 -> raw / 1_000.0
            else -> raw
        }
        return volts.takeIf { it in 2.5..6.0 }
    }
    var batteryCurrentNow: Long = -1
    var batteryStatus = BatteryManager.BATTERY_STATUS_UNKNOWN
    var lastPackageName = ""
}