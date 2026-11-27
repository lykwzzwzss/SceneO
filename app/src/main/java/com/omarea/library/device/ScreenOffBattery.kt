package com.omarea.library.device

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Tracks screen-off battery drain using elapsedRealtime, boot_count, and hardware charge counter.
 */
object ScreenOffBattery {
    private const val PREFS = "scene_screen_off_battery"
    private const val START = "start_elapsed"
    private val BATTERY = IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    fun clearHistory(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun onBroadcast(context: Context?, action: String?) {
        if (context == null || action == null) return
        when (action) {
            Intent.ACTION_SCREEN_OFF -> start(context)
            Intent.ACTION_SCREEN_ON -> finish(context)
            Intent.ACTION_POWER_CONNECTED -> {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (prefs.contains(START)) {
                    prefs.edit().remove(START).apply()
                }
            }
        }
    }

    private fun unpluggedBattery(context: Context): Intent? {
        val battery = context.registerReceiver(null, BATTERY) ?: return null
        if (!battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false) ||
            battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) != 0
        ) {
            return null
        }
        return battery
    }

    private fun bootCount(context: Context): Int =
        Settings.Global.getInt(context.contentResolver, "boot_count", -1)

    private fun counter(context: Context): Int {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        return manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: Int.MIN_VALUE
    }

    private fun start(context: Context) {
        val now = SystemClock.elapsedRealtime()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val battery = unpluggedBattery(context)
        if (battery == null) {
            if (prefs.contains(START)) {
                prefs.edit().remove(START).apply()
            }
            return
        }
        prefs.edit()
            .putLong(START, now)
            .putInt("start_boot", bootCount(context))
            .putInt("start_counter", counter(context))
            .putInt("start_level", battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1))
            .putInt("start_scale", battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1))
            .putInt("start_mv", battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1))
            .apply()
    }

    private fun finish(context: Context) {
        val now = SystemClock.elapsedRealtime()
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val start = prefs.getLong(START, -1L)
        if (start < 0L) return

        val edit = prefs.edit().remove(START)
        val battery = unpluggedBattery(context)
        val boot = bootCount(context)
        if (now > start && battery != null && boot >= 0 && boot == prefs.getInt("start_boot", -1)) {
            val first = prefs.getInt("start_counter", -1)
            val last = counter(context)
            val used = if (first > 0 && last > 0) first.toLong() - last.toLong() else -1L
            val startingLevel = prefs.getInt("start_level", -1)
            val endingLevel = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val firstVoltage = prefs.getInt("start_mv", -1)
            val lastVoltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            edit.putLong("duration", now - start)
                .putLong("finished_at", System.currentTimeMillis())
                .putLong("used_uah", used)
                .putFloat(
                    "percent",
                    if (scale > 0 && scale == prefs.getInt("start_scale", -1) &&
                        startingLevel <= scale && endingLevel >= 0 && startingLevel >= endingLevel
                    ) {
                        (startingLevel - endingLevel) * 100f / scale
                    } else {
                        -1f
                    }
                )
                .putFloat(
                    "estimated_mw",
                    if (used >= 0 && firstVoltage > 0 && lastVoltage > 0) {
                        (used * ((firstVoltage + lastVoltage) / 2.0) * 3.6 / (now - start)).toFloat()
                    } else {
                        -1f
                    }
                )
        }
        edit.apply()
    }

    fun formatSummary(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val duration = prefs.getLong("duration", 0L)
        if (duration <= 0L) {
            return "最近息屏耗电：暂无记录（未插电息屏后自动统计）"
        }
        val seconds = duration / 1000L
        val time = String.format(
            Locale.getDefault(),
            "%d:%02d:%02d",
            seconds / 3600L,
            seconds / 60L % 60L,
            seconds % 60L
        )
        val end = Date(prefs.getLong("finished_at", 0L))
        val endTime = DateFormat.getDateFormat(context).format(end) + " " +
            DateFormat.getTimeFormat(context).format(end)
        val used = prefs.getLong("used_uah", -1L)
        val percent = prefs.getFloat("percent", -1f)
        val power = prefs.getFloat("estimated_mw", -1f)
        val details = when {
            used >= 0L && power >= 0f ->
                String.format(Locale.getDefault(), "%.1f mAh · %.0f mW", used / 1000.0, power)
            used >= 0L ->
                String.format(Locale.getDefault(), "%.1f mAh", used / 1000.0)
            percent >= 0f ->
                String.format(Locale.getDefault(), "%.1f%%", percent)
            else -> "未知电量变化"
        }
        return "最近息屏 $time：$details（$endTime）"
    }
}
