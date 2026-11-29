package com.omarea.vtools.activities

import android.content.Intent
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.view.View
import com.omarea.data.GlobalStatus
import com.omarea.library.device.BatteryCapacity
import com.omarea.library.shell.BatteryUtils
import com.omarea.store.ChargeSpeedStore
import com.omarea.vtools.R
import com.omarea.vtools.dialogs.DialogElectricityUnit
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import java.util.*

class ActivityCharge : ActivityBase() {
    private val battery_capacity_chart: com.omarea.ui.BatteryView get() = findViewById(R.id.battery_capacity_chart)
    private val battery_size: android.widget.TextView get() = findViewById(R.id.battery_size)
    private val battrystatus_level: android.widget.TextView get() = findViewById(R.id.battrystatus_level)
    private val charge_state: android.widget.TextView get() = findViewById(R.id.charge_state)
    private val battery_status: android.widget.TextView get() = findViewById(R.id.battery_status)
    private val view_speed: com.omarea.ui.charge.ChargeCurveView get() = findViewById(R.id.view_speed)
    private val view_time: com.omarea.ui.charge.ChargeTimeView get() = findViewById(R.id.view_time)
    private val view_temperature: com.omarea.ui.charge.ChargeTempView get() = findViewById(R.id.view_temperature)
    private val electricity_adj_unit: android.widget.TextView get() = findViewById(R.id.electricity_adj_unit)
    private val more_battery_stats: android.widget.TextView get() = findViewById(R.id.more_battery_stats)
    private val charge_controller: android.widget.TextView get() = findViewById(R.id.charge_controller)
    private lateinit var storage: ChargeSpeedStore
    private var timer: Timer? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_charge)

        setBackArrow()

        storage = ChargeSpeedStore(this)
        electricity_adj_unit.setOnClickListener {
            DialogElectricityUnit().showDialog(this)
        }
        more_battery_stats.setOnClickListener {
            val intent = Intent(context, ActivityPowerUtilization::class.java)
            startActivity(intent)
        }
        GlobalScope.launch(Dispatchers.Main) {
            val supported = kotlinx.coroutines.withContext(Dispatchers.IO) {
                BatteryUtils().qcSettingSupport() || batteryUtils.bpSettingSupport()
            }
            if (isDestroyed || isFinishing) return@launch
            if (supported) {
                charge_controller.visibility = View.VISIBLE
                charge_controller.setOnClickListener {
                    val intent = Intent(context, ActivityChargeController::class.java)
                    startActivity(intent)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        title = getString(R.string.menu_charge)
        lifecycleScope.launch(Dispatchers.IO) {
            if (com.omarea.utils.KeepAliveManager.importDaemonCurves(applicationContext, charge = true)) {
                updateUI()
            }
        }
        timer = Timer().apply {
            schedule(object : TimerTask() {
                override fun run() {
                    updateUI()
                }
            }, 0, 2000)
        }
    }

    override fun onPause() {
        timer?.cancel()
        timer = null
        super.onPause()
    }

    override fun onDestroy() {
        storage.close()
        super.onDestroy()
    }

    private val sumInfo: String
        get() {
            val sum = storage.sum
            return getString(R.string.battery_status_sum).format((if (sum > 0) ("" + sum) else (sum.toString())))
        }

    private var batteryUtils = BatteryUtils()
    private val hander = Handler(Looper.getMainLooper())
    private fun updateUI() {
        val level = GlobalStatus.batteryCapacity
        val temp = GlobalStatus.updateBatteryTemperature()
        val kernelCapacity = batteryUtils.getKernelCapacity(level)
        val batteryMAH = BatteryCapacity().getBatteryCapacity(this).toInt().toString() + "mAh" + "   "
        val voltage = GlobalStatus.batteryVoltage
        hander.post {
            if (isDestroyed || isFinishing) return@post
            view_speed.invalidate()
            view_time.invalidate()
            view_temperature.invalidate()

            charge_state.text = (when (GlobalStatus.batteryStatus) {
                BatteryManager.BATTERY_STATUS_DISCHARGING -> {
                    getString(R.string.battery_status_discharging)
                }
                BatteryManager.BATTERY_STATUS_CHARGING -> {
                    getString(R.string.battery_status_charging)
                }
                BatteryManager.BATTERY_STATUS_FULL -> {
                    getString(R.string.battery_status_full)
                }
                BatteryManager.BATTERY_STATUS_UNKNOWN -> {
                    getString(R.string.battery_status_unknown)
                }
                BatteryManager.BATTERY_STATUS_NOT_CHARGING -> {
                    getString(R.string.battery_status_not_charging)
                }
                else -> getString(R.string.battery_status_unknown)
            }) + sumInfo

            if (kernelCapacity > -1) {
                val str = "$kernelCapacity%"
                val ss = SpannableString(str)
                if (str.contains(".")) {
                    val small = AbsoluteSizeSpan((battrystatus_level.textSize * 0.3).toInt(), false)
                    ss.setSpan(small, str.indexOf("."), str.lastIndexOf("%"), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val medium = AbsoluteSizeSpan((battrystatus_level.textSize * 0.5).toInt(), false)
                    ss.setSpan(medium, str.indexOf("%"), str.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                battrystatus_level.text = ss
            } else {
                battrystatus_level.text = "" + level + "%"
            }

            battery_size.text = batteryMAH
            battery_status.text =
                    getString(R.string.battery_temperature) + temp + "°C\n" +
                    getString(R.string.battery_voltage) + voltage + "v\n" +
                    getString(R.string.battery_electricity) + (
                        (if (GlobalStatus.batteryCurrentNow > 0) {
                            "+"
                        } else {
                            ""
                        }) + GlobalStatus.batteryCurrentNow + "mA"
                    )
            battery_capacity_chart.setData(100f, 100f - level, temp.toFloat())
        }
    }
}
