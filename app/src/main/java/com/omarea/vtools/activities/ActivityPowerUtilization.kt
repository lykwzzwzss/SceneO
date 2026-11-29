package com.omarea.vtools.activities

import android.content.Intent
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import com.omarea.data.GlobalStatus
import com.omarea.library.device.BatteryCapacity
import com.omarea.library.shell.BatteryUtils
import com.omarea.store.BatteryHistoryStore
import com.omarea.ui.power.AdapterBatteryStats
import com.omarea.vtools.R
import com.omarea.vtools.dialogs.DialogElectricityUnit
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*
import kotlin.math.abs

class ActivityPowerUtilization : ActivityBase() {
    private val battery_max_temperature: com.omarea.ui.CpuChartView get() = findViewById(R.id.battery_max_temperature)
    private val battery_max_temperature_text: android.widget.TextView get() = findViewById(R.id.battery_max_temperature_text)
    private val battery_max_output: com.omarea.ui.CpuChartView get() = findViewById(R.id.battery_max_output)
    private val battery_max_output_text: android.widget.TextView get() = findViewById(R.id.battery_max_output_text)
    private val battery_max_intput: com.omarea.ui.CpuChartView get() = findViewById(R.id.battery_max_intput)
    private val battery_max_intput_text: android.widget.TextView get() = findViewById(R.id.battery_max_intput_text)
    private val view_time_title: android.widget.TextView get() = findViewById(R.id.view_time_title)
    private val battery_capacity: android.widget.TextView get() = findViewById(R.id.battery_capacity)
    private val view_time: com.omarea.ui.power.PowerTimeView get() = findViewById(R.id.view_time)
    private val battery_size: android.widget.TextView get() = findViewById(R.id.battery_size)
    private val battery_temperature: android.widget.TextView get() = findViewById(R.id.battery_temperature)
    private val battery_voltage: android.widget.TextView get() = findViewById(R.id.battery_voltage)
    private val battery_status: android.widget.TextView get() = findViewById(R.id.battery_status)
    private val battery_stats: androidx.recyclerview.widget.RecyclerView get() = findViewById(R.id.battery_stats)
    private val electricity_adj_unit: android.widget.TextView get() = findViewById(R.id.electricity_adj_unit)
    private val more_charge: android.widget.TextView get() = findViewById(R.id.more_charge)
    private val charge_controller: android.widget.TextView get() = findViewById(R.id.charge_controller)
    private lateinit var storage: BatteryHistoryStore
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_power_utilization)

        setBackArrow()
        storage = BatteryHistoryStore(context)

        electricity_adj_unit.setOnClickListener {
            DialogElectricityUnit().showDialog(this)
        }
        more_charge.setOnClickListener {
            val intent = Intent(context, ActivityCharge::class.java)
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
        battery_stats.layoutManager = LinearLayoutManager(this).apply {
            orientation = LinearLayoutManager.VERTICAL
            isSmoothScrollbarEnabled = false
        }

        // 切换阶梯模式
        view_time_title.setOnClickListener {
            view_time.setLadder(!view_time.getLadder())
        }
    }

    override fun onResume() {
        super.onResume()
        title = getString(R.string.menu_power_utilization)
        findViewById<android.widget.TextView?>(R.id.screen_off_summary)?.text =
            com.omarea.library.device.ScreenOffBattery.formatSummary(this)
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                com.omarea.utils.KeepAliveManager.importDaemonCurves(applicationContext, charge = false)
            }
            if (imported && !isFinishing && !isDestroyed) {
                updateUI()
            }
        }
        updateUI()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.delete, menu)
        return true
    }

    //右上角菜单
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_delete -> {
                com.omarea.data.customer.PowerUtilizationCurve.clearHistory(storage) { cleared ->
                    runOnUiThread {
                        if (cleared) com.omarea.library.device.ScreenOffBattery.clearHistory(applicationContext)
                        if (!isDestroyed && !isFinishing) {
                            com.omarea.common.ui.AppToast.show(
                                context, if (cleared) "统计记录已清理" else "清理统计记录失败", Toast.LENGTH_SHORT
                            )
                            if (cleared) {
                                findViewById<android.widget.TextView?>(R.id.screen_off_summary)?.text =
                                    com.omarea.library.device.ScreenOffBattery.formatSummary(this)
                                updateUI()
                            }
                        }
                    }
                }
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private var batteryUtils = BatteryUtils()
    private val handler = Handler(Looper.getMainLooper())
    private fun updateUI() {
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val level = GlobalStatus.batteryCapacity
                val temp = GlobalStatus.updateBatteryTemperature()
                val kernelCapacity = batteryUtils.getKernelCapacity(level)
                val batteryMAH = BatteryCapacity().getBatteryCapacity(this@ActivityPowerUtilization).toInt().toString() + "mAh" + "   "
                val voltage = GlobalStatus.batteryVoltageForSnapshot()
                val data = storage.getAvgData()
                val curve = storage.curve
                val maxInput = abs(storage.getMaxIO(BatteryManager.BATTERY_STATUS_CHARGING))
                val maxOutput = abs(storage.getMinIO(BatteryManager.BATTERY_STATUS_DISCHARGING))
                val maxTemperature = abs(storage.getMaxTemperature())
                Triple(
                    listOf(level, temp, kernelCapacity, batteryMAH, voltage, curve),
                    data,
                    intArrayOf(maxInput, maxOutput, maxTemperature)
                )
            }
            if (isDestroyed || isFinishing) return@launch

            val level = snapshot.first[0] as Int
            val temp = snapshot.first[1]
            val kernelCapacity = snapshot.first[2] as Float
            val batteryMAH = snapshot.first[3] as String
            val voltage = snapshot.first[4]
            @Suppress("UNCHECKED_CAST")
            val curve = snapshot.first[5] as List<com.omarea.model.PowerHistory>
            val data = snapshot.second
            val sampleTime = (com.omarea.data.customer.PowerUtilizationCurve.SAMPLING_INTERVAL / 1000).toInt()

            battery_stats.adapter = AdapterBatteryStats(context, (data.filter {
                // 仅显示运行时间超过2分钟的应用数据，避免误差过大
                (it.count * sampleTime) > 120
            }))

            view_time.setSamples(curve)

            if (kernelCapacity > -1) {
                val str = "$kernelCapacity%"
                val ss = SpannableString(str)
                if (str.contains(".")) {
                    val small = AbsoluteSizeSpan((battery_capacity.textSize * 0.45).toInt(), false)
                    ss.setSpan(small, str.indexOf("."), str.lastIndexOf("%"), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val medium = AbsoluteSizeSpan((battery_capacity.textSize * 0.65).toInt(), false)
                    ss.setSpan(medium, str.indexOf("%"), str.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                battery_capacity.text = ss
            } else {
                battery_capacity.text = "" + level + "%"
            }

            battery_status.text = (when (GlobalStatus.batteryStatus) {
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
            })
            battery_voltage.text = "${voltage}v"
            battery_temperature.text = "$temp°C"
            battery_size.text = batteryMAH

            renderMaxState(snapshot.third[0], snapshot.third[1], snapshot.third[2])
        }
    }

    private fun renderMaxState(maxInput: Int, maxOutput: Int, maxTemperature: Int) {
        // 峰值设置
        var batteryInputMax = 10000
        var batteryOutputMax = 3000
        var batteryTemperatureMax = 60

        if (maxInput > batteryInputMax) {
            batteryInputMax = maxInput
        }
        if (maxOutput > batteryOutputMax) {
            batteryOutputMax = maxOutput
        }
        if (maxTemperature > batteryTemperatureMax) {
            batteryTemperatureMax = maxTemperature
        }

        try {
            battery_max_output.setData(batteryOutputMax.toFloat(), batteryOutputMax - maxOutput.toFloat())
            battery_max_output_text.text = maxOutput.toString() + " mA"
            battery_max_intput.setData(batteryInputMax.toFloat(), batteryInputMax - maxInput.toFloat())
            battery_max_intput_text.text = maxInput.toString() + " mA"
            if (maxTemperature < 0) {
                battery_max_temperature.setData(batteryTemperatureMax.toFloat(), batteryTemperatureMax.toFloat())
            } else {
                battery_max_temperature.setData(batteryTemperatureMax.toFloat(), batteryTemperatureMax - maxTemperature.toFloat())
            }
            battery_max_temperature_text.text = maxTemperature.toString() + "°C"
        } catch (ex: Exception) {
        }
    }

    override fun onDestroy() {
        storage.close()
        super.onDestroy()
    }
}
