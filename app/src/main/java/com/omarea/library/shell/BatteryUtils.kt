package com.omarea.library.shell

import android.content.Context
import android.os.Build
import com.omarea.Scene
import com.omarea.common.shared.FileWrite
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.shell.KernelProrp
import com.omarea.common.shell.RootFile
import com.omarea.model.BatteryStatus

/**
 * Created by Hello on 2017/11/01.
 */

class BatteryUtils {
    companion object {
        private var fastChargeScript = ""
        private var changeLimitRunning = false
        private var isFirstRun = true

        /**
         * 获取电池温度
         */
        // @Deprecated("", ReplaceWith("GlobalStatus"), DeprecationLevel.ERROR)
        public fun getBatteryTemperature(): BatteryStatus {
            val batteryInfo = KeepShellPublic.doCmdSync("dumpsys battery")
            val batteryInfos = batteryInfo.split("\n")

            // 由于部分手机相同名称的参数重复出现，并且值不同，为了避免这种情况，加个额外处理，同名参数只读一次
            var levelReaded = false
            var tempReaded = false
            var statusReaded = false
            val batteryStatus = BatteryStatus()

            for (item in batteryInfos) {
                val info = item.trim()
                val index = info.indexOf(":")
                if (index > Int.MIN_VALUE && index < info.length - 1) {
                    val value = info.substring(info.indexOf(":") + 1).trim()
                    try {
                        if (info.startsWith("status")) {
                            if (!statusReaded) {
                                batteryStatus.statusText = value
                                statusReaded = true
                            } else {
                                continue
                            }
                        } else if (info.startsWith("level")) {
                            if (!levelReaded) {
                                batteryStatus.capacity = value.toInt()
                                levelReaded = true
                            } else continue
                        } else if (info.startsWith("temperature")) {
                            if (!tempReaded) {
                                tempReaded = true
                                batteryStatus.temperature = (value.toFloat() / 10.0)
                            } else continue
                        }
                    } catch (ex: java.lang.Exception) {

                    }
                }
            }
            return batteryStatus
        }
    }

    //获取电池信息
    /*else if (info.startsWith("POWER_SUPPLY_TIME_TO_EMPTY_AVG=")) {
                        stringBuilder.append("平均耗尽 = ");
                        int val = Integer.parseInt(info.substring(keyword.length(), info.length()));
                        stringBuilder.append(((val / 3600.0) + "    ").substring(0, 4));
                        stringBuilder.append("小时");
                    } else if (info.startsWith("POWER_SUPPLY_TIME_TO_FULL_AVG=")) {
                        stringBuilder.append("平均充满 = ");
                        int val = Integer.parseInt(info.substring(keyword.length(), info.length()));
                        stringBuilder.append(((val / 3600.0) + "    ").substring(0, 4));
                        stringBuilder.append("小时");
                    }*/

    private fun str2voltage(str: String): String {
        val value = str.substring(0, if (str.length > 4) 4 else str.length).toDouble()

        return (when {
            value > 3000 -> {
                value / 1000
            }
            value > 300 -> {
                value / 100
            }
            value > 30 -> {
                value / 10
            }
            else -> {
                value
            }
        }).toString() + "v"
    }

    val batteryInfo: String
        get() {
            val bms = "/sys/class/power_supply/bms/uevent"
            val battery = "/sys/class/power_supply/battery/uevent"
            val path = (when {
                RootFile.fileExists(bms) -> {
                    bms
                }
                RootFile.fileExists(battery) -> {
                    battery
                }
                else -> {
                    ""
                }
            })
            if (path.isNotEmpty()) {
                val batteryInfos = KernelProrp.getProp(path)
                val infos = batteryInfos.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
                val stringBuilder = StringBuilder()
                var io = ""
                var mahLength = 0
                for (info in infos) {
                    try {
                        if (info.startsWith("POWER_SUPPLY_CHARGE_FULL=")) {
                            val keyword = "POWER_SUPPLY_CHARGE_FULL="
                            stringBuilder.append("充满容量 = ")
                            // 定长 +4 在 "POWER_SUPPLY_CHARGE_FULL=0" 这类短值上会越界，
                            // 而外层是空 catch，只会静默丢行。
                            stringBuilder.append(info.substring(keyword.length).let { if (it.length > 4) it.substring(0, 4) else it })
                            if (mahLength == 0) {
                                val value = info.substring(keyword.length, info.length)
                                mahLength = value.length
                            }
                            stringBuilder.append("mAh")
                        } else if (info.startsWith("POWER_SUPPLY_CHARGE_FULL_DESIGN=")) {
                            val keyword = "POWER_SUPPLY_CHARGE_FULL_DESIGN="
                            stringBuilder.append("设计容量 = ")
                            stringBuilder.append(info.substring(keyword.length).let { if (it.length > 4) it.substring(0, 4) else it })
                            stringBuilder.append("mAh")
                            val value = info.substring(keyword.length, info.length)
                            mahLength = value.length
                        } else if (info.startsWith("POWER_SUPPLY_TEMP=")) {
                            val keyword = "POWER_SUPPLY_TEMP="
                            stringBuilder.append("电池温度 = ")
                            // 原来用定长 substring 取前 3 / 前 2 位，
                            // "POWER_SUPPLY_TEMP=5" 这类短值直接越界。
                            // 改为按数值解析，同时保留原有"除以 10"的温度换算。
                            val temp = info.substring(keyword.length).trim()
                            val rawTemp = temp.toIntOrNull()
                            if (rawTemp != null) {
                                stringBuilder.append(if (rawTemp < 0) "-" else "")
                                stringBuilder.append(if (kotlin.math.abs(rawTemp) >= 100) {
                                    kotlin.math.abs(rawTemp) / 10f
                                } else {
                                    kotlin.math.abs(rawTemp)
                                })
                            } else {
                                stringBuilder.append(temp)
                            }
                            stringBuilder.append("°C")
                        } else if (info.startsWith("POWER_SUPPLY_TEMP_WARM=")) {
                            val keyword = "POWER_SUPPLY_TEMP_WARM="
                            stringBuilder.append("警戒温度 = ")
                            // parseInt 遇到空值/非数字会抛异常，而外层是空 catch，
                            // 结果是"整行静默消失"。改为 toIntOrNull 兜住。
                            val raw = info.substring(keyword.length).trim()
                            stringBuilder.append(raw.toIntOrNull()?.let { it / 10 } ?: raw)
                            stringBuilder.append("°C")
                        } else if (info.startsWith("POWER_SUPPLY_TEMP_COOL=")) {
                            val keyword = "POWER_SUPPLY_TEMP_COOL="
                            stringBuilder.append("低温温度 = ")
                            val raw = info.substring(keyword.length).trim()
                            stringBuilder.append(raw.toIntOrNull()?.let { it / 10 } ?: raw)
                            stringBuilder.append("°C")
                        } else if (info.startsWith("POWER_SUPPLY_VOLTAGE_NOW=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_NOW="
                            stringBuilder.append("当前电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_VOLTAGE_MAX_DESIGN=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_MAX_DESIGN="
                            stringBuilder.append("设计电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_VOLTAGE_MIN=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_MIN="
                            stringBuilder.append("最小电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_VOLTAGE_MAX=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_MAX="
                            stringBuilder.append("最大电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_BATTERY_TYPE=")) {
                            val keyword = "POWER_SUPPLY_BATTERY_TYPE="
                            stringBuilder.append("电池类型 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } else if (info.startsWith("POWER_SUPPLY_TECHNOLOGY=")) {
                            val keyword = "POWER_SUPPLY_TECHNOLOGY="
                            stringBuilder.append("电池技术 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } else if (info.startsWith("POWER_SUPPLY_CYCLE_COUNT=")) {
                            val keyword = "POWER_SUPPLY_CYCLE_COUNT="
                            stringBuilder.append("循环次数 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } else if (info.startsWith("POWER_SUPPLY_CONSTANT_CHARGE_VOLTAGE=")) {
                            val keyword = "POWER_SUPPLY_CONSTANT_CHARGE_VOLTAGE="
                            stringBuilder.append("充电电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_CAPACITY=")) {
                            val keyword = "POWER_SUPPLY_CAPACITY="
                            stringBuilder.append("电池电量 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                            stringBuilder.append("%")
                        } else if (info.startsWith("POWER_SUPPLY_MODEL_NAME=")) {
                            val keyword = "POWER_SUPPLY_MODEL_NAME="
                            stringBuilder.append("模块/型号 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } else if (info.startsWith("POWER_SUPPLY_CHARGE_TYPE=")) {
                            val keyword = "POWER_SUPPLY_CHARGE_TYPE="
                            stringBuilder.append("充电类型 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } else if (info.startsWith("POWER_SUPPLY_RESISTANCE_NOW=")) {
                            val keyword = "POWER_SUPPLY_RESISTANCE_NOW="
                            stringBuilder.append("电阻/阻值 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } /* else if (info.startsWith("POWER_SUPPLY_VOLTAGE_AVG=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_AVG="
                            stringBuilder.append("平均电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } */ else if (info.startsWith("POWER_SUPPLY_CURRENT_NOW=")) {
                            val keyword = "POWER_SUPPLY_CURRENT_NOW="
                            io = info.substring(keyword.length, info.length)
                            continue
                        } else if (info.startsWith("POWER_SUPPLY_CONSTANT_CHARGE_CURRENT=")) {
                            val keyword = "POWER_SUPPLY_CONSTANT_CHARGE_CURRENT="
                            io = info.substring(keyword.length, info.length)
                            continue
                        } else {
                            continue
                        }
                        stringBuilder.append("\n")
                    } catch (ignored: Exception) {
                        stringBuilder.append("\n")
                    }
                }

                if (io.isNotEmpty() && mahLength != 0) {
                    // io 来自 POWER_SUPPLY_CURRENT_NOW，可能是 "error" 或非数字；
                    // 原来这里抛异常会被外层空 catch 吞掉，整行"放电速度"静默消失。
                    val ioValue = io.trim().toLongOrNull()
                    if (ioValue != null) {
                        val val2 = if (mahLength < 5) ioValue else (ioValue / Math.pow(10.0, (mahLength - 4).toDouble())).toLong()
                        stringBuilder.insert(0, "放电速度 = " + val2 + "mA\n")
                    }
                }

                return stringBuilder.toString()
            } else {
                return ""
            }
        }

    val usbInfo: String
        get() {
            if (RootFile.fileExists("/sys/class/power_supply/usb/uevent")) {
                val batteryInfos = KernelProrp.getProp("/sys/class/power_supply/usb/uevent")
                val infos = batteryInfos.split("\n".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()
                val stringBuilder = StringBuilder()
                var voltage = 0F
                var electricity = 0F
                var pdAuth = false
                for (info in infos) {
                    try {
                        if (info.startsWith("POWER_SUPPLY_VOLTAGE_NOW=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_NOW="
                            stringBuilder.append("当前电压 = ")
                            val v = str2voltage(info.substring(keyword.length, info.length))
                            voltage = v.replace("v", "").toFloat()
                            stringBuilder.append(v)
                        } /* else if (info.startsWith("POWER_SUPPLY_VOLTAGE_MAX=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_MAX="
                            stringBuilder.append("最大电压 = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_VOLTAGE_MAX_DESIGN=")) {
                            val keyword = "POWER_SUPPLY_VOLTAGE_MAX_DESIGN="
                            stringBuilder.append("最大电压(设计) = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } */ else if (info.startsWith("POWER_SUPPLY_CURRENT_MAX=")) {
                            val keyword = "POWER_SUPPLY_CURRENT_MAX="
                            val v = (info.substring(keyword.length).trim().toLongOrNull() ?: 0L) / 1000 / 1000.0f
                            if (v > 0) {
                                stringBuilder.append("最大电流 = ")
                                stringBuilder.append(v)
                                stringBuilder.append("A")
                            } else {
                                continue
                            }
                        } else if (info.startsWith("POWER_SUPPLY_PD_VOLTAGE_MAX=")) {
                            val keyword = "POWER_SUPPLY_PD_VOLTAGE_MAX="
                            stringBuilder.append("最大电压(PD) = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_CONNECTOR_TEMP=")) {
                            val keyword = "POWER_SUPPLY_CONNECTOR_TEMP="
                            stringBuilder.append("接口温度 = ")
                            val v = info.substring(keyword.length).trim().toIntOrNull()
                            stringBuilder.append(if (v != null) (v / 10.0f).toString() else info.substring(keyword.length).trim())
                            stringBuilder.append("°C")
                        } else if (info.startsWith("POWER_SUPPLY_PD_VOLTAGE_MIN=")) {
                            val keyword = "POWER_SUPPLY_PD_VOLTAGE_MIN="
                            stringBuilder.append("最小电压(PD) = ")
                            stringBuilder.append(str2voltage(info.substring(keyword.length, info.length)))
                        } else if (info.startsWith("POWER_SUPPLY_PD_CURRENT_MAX=")) {
                            val keyword = "POWER_SUPPLY_PD_CURRENT_MAX="
                            val v = (info.substring(keyword.length).trim().toLongOrNull() ?: 0L) / 1000 / 1000.0f
                            if (v > 0) {
                                stringBuilder.append("最大电流(PD) = ")
                                stringBuilder.append(v)
                                stringBuilder.append("A")
                            } else {
                                continue
                            }
                        } else if (info.startsWith("POWER_SUPPLY_INPUT_CURRENT_NOW=")) {
                            val keyword = "POWER_SUPPLY_INPUT_CURRENT_NOW="
                            val v = info.substring(keyword.length).trim().toLongOrNull() ?: 0L
                            electricity = v / 1000 / 1000.0f
                            continue
                        } else if (info.startsWith("POWER_SUPPLY_QUICK_CHARGE_TYPE=")) {
                            val keyword = "POWER_SUPPLY_QUICK_CHARGE_TYPE="
                            stringBuilder.append("快充类型 = ")
                            val type = info.substring(keyword.length, info.length)
                            if (type == "0") {
                                stringBuilder.append("慢速充电")
                            } else {
                                stringBuilder.append("类型")
                                stringBuilder.append(type)
                            }
                        } else if (info.startsWith("POWER_SUPPLY_REAL_TYPE=")) {
                            val keyword = "POWER_SUPPLY_REAL_TYPE="
                            stringBuilder.append("输电协议 = ")
                            stringBuilder.append(info.substring(keyword.length, info.length))
                        } else if (info.startsWith("POWER_SUPPLY_HVDCP3_TYPE=")) {
                            val keyword = "POWER_SUPPLY_HVDCP3_TYPE="
                            stringBuilder.append("高压快充 = ")
                            val type = info.substring(keyword.length, info.length)
                            if (type == "0") {
                                stringBuilder.append("否")
                            } else {
                                stringBuilder.append("类型")
                                stringBuilder.append(type)
                            }
                        } else if (info.startsWith("POWER_SUPPLY_PD_AUTHENTICATION=")) {
                            val keyword = "POWER_SUPPLY_PD_AUTHENTICATION="
                            stringBuilder.append("PD认证 = ")
                            pdAuth = info.substring(keyword.length, info.length) == "1"
                            stringBuilder.append(if (pdAuth) "已认证" else "未认证")
                        } else {
                            continue
                        }
                        stringBuilder.append("\n")
                    } catch (ignored: Exception) {
                        stringBuilder.append("\n")
                    }
                }
                if (!pdAuth && voltage > 0 && electricity > 0) {
                    stringBuilder.append("当前电流 = ")
                    stringBuilder.append(electricity)
                    stringBuilder.append("A")

                    stringBuilder.append("\n参考功率 = ")
                    stringBuilder.append((voltage * electricity * 100).toInt() / 100f)
                    stringBuilder.append("W")
                }

                return stringBuilder.toString()
            } else {
                return ""
            }
        }

    //快充是否支持修改充电速度设置
    fun qcSettingSupport(): Boolean {
        return (
            RootFile.itemExists("/sys/class/power_supply/battery/constant_charge_current_max") ||
            (
                // Xiaomi 11Pro/Ultra
                mi11ProSeries &&
                RootFile.itemExists("/sys/class/power_supply/battery/constant_charge_current")
            )
        )
    }

    fun stepChargeSupport(): Boolean {
        return RootFile.itemExists("/sys/class/power_supply/battery/step_charging_enabled")
    }

    fun getStepCharge(): Boolean {
        return KernelProrp.getProp("/sys/class/power_supply/battery/step_charging_enabled") == "1"
    }

    fun setStepCharge(stepCharge: Boolean) {
        KernelProrp.setProp("/sys/class/power_supply/battery/step_charging_enabled", if (stepCharge) "1" else "0")
    }

    // Xiaomi 11Pro/Ultra
    private val mi11ProSeries : Boolean
        get () {
            return (Build.DEVICE == "mars" || Build.DEVICE == "star")
        }

    private var useMainConstant: Boolean? = false // null
    fun getQcLimit(): String {
        if (useMainConstant == null) {
            useMainConstant = RootFile.fileExists("/sys/class/power_supply/main/constant_charge_current_max")
        }

        var limit = if (useMainConstant == true) {
            KernelProrp.getProp("/sys/class/power_supply/main/constant_charge_current_max")
        } else {
            if (mi11ProSeries) {
                KernelProrp.getProp("/sys/class/power_supply/battery/constant_charge_current")
            } else {
                KernelProrp.getProp("/sys/class/power_supply/battery/constant_charge_current_max")
            }
        }
        when {
            limit.length > 3 -> {
                limit = limit.substring(0, limit.length - 3) + "mA"
            }
            limit.isNotEmpty() -> {
                try {
                    if (Integer.parseInt(limit) == 0) {
                        limit = "0"
                    }
                } catch (ignored: Exception) {
                }

            }
            else -> {
                return "?mA"
            }
        }
        return limit
    }

    //快充是否支持电池保护
    fun bpSettingSupport(): Boolean {
        return RootFile.itemExists("/sys/class/power_supply/battery/battery_charging_enabled") ||
                RootFile.itemExists("/sys/class/power_supply/battery/input_suspend") ||
                RootFile.itemExists("/sys/class/qcom-battery/input_suspend")
    }

    // 设置充电速度限制
    fun setChargeInputLimit(limit: Int, context: Context, force: Boolean = false): Boolean {
        if (changeLimitRunning && !force) {
            return false
        } else {
            synchronized(Scene.context) {
                // 必须 try/finally 复位：changeLimitRunning 只在两条正常返回路径上被清掉，
                // 一旦 FileWrite / doCmdSync / IO 抛异常，它就会永久卡在 true，
                // 之后所有调用都在方法开头直接 return false —— 充电限速静默失效且无法自愈。
                changeLimitRunning = true
                return try {
                    if (fastChargeScript.isEmpty()) {
                        val output = FileWrite.writePrivateShellFile("addin/fast_charge.sh", "addin/fast_charge.sh", context)
                        val output2 = FileWrite.writePrivateShellFile("addin/fast_charge_run_once.sh", "addin/fast_charge_run_once.sh", context)
                        if (output != null && output2 != null) {
                            if (isFirstRun) {
                                KeepShellPublic.getInstance("setChargeInputLimit", true).doCmdSync("sh $output2")
                                isFirstRun = false
                            }

                            fastChargeScript = "sh $output "
                        }
                    }

                    if (fastChargeScript.isNotEmpty()) {
                        // 原来这里是 3000→limit 的逐档循环，每档一次 doCmdSync（最多 7 个来回），
                        // 而每次往返都要抢 KeepShell 的锁 —— 滑杆松手时会冻结 UI 0.4~1.5s。
                        // fast_charge.sh 本身就支持 only_taller=1 的"只升不降"语义，
                        // 所以整段爬坡可以放进一条 shell 里跑完，往返次数 7 → 1。
                        val ramp = if (limit > 3000 && !mi11ProSeries) {
                            val steps = StringBuilder()
                            var current = 3000
                            while (current < (limit - 300) && current < 5000) {
                                steps.append("$fastChargeScript$current 1\n")
                                current += 300
                            }
                            steps.toString()
                        } else {
                            ""
                        }
                        KeepShellPublic.getInstance("setChargeInputLimit", true)
                            .doCmdSync(ramp + "$fastChargeScript$limit 0")
                        true
                    } else {
                        false
                    }
                } finally {
                    changeLimitRunning = false
                }
            }
        }
    }

    fun pdSupported(): Boolean {
        return RootFile.fileExists("/sys/class/power_supply/usb/pd_allowed") || RootFile.fileExists("/sys/class/power_supply/usb/pd_active")
    }

    fun pdAllowed(): Boolean {
        // 与 setAllowed() 保持同一取源口径：优先 pd_allowed，
        // 只有 pd_allowed 时才退回 pd_active，否则状态与写入对不上。
        return if (RootFile.fileExists("/sys/class/power_supply/usb/pd_allowed")) {
            KernelProrp.getProp("/sys/class/power_supply/usb/pd_allowed") == "1"
        } else {
            KernelProrp.getProp("/sys/class/power_supply/usb/pd_active") == "1"
        }
    }

    fun setAllowed(boolean: Boolean): Boolean {
        val value = if (boolean) "1" else "0"
        val builder = java.lang.StringBuilder()
        builder.append("chmod 777 /sys/class/power_supply/usb/pd_allowed 2>/dev/null\n")
        builder.append("echo $value > /sys/class/power_supply/usb/pd_allowed 2>/dev/null\n")
        // pd_active 不能无条件写 1：取消勾选时它会把 PD 通路重新激活，
        // 与刚写入的 pd_allowed=0 直接冲突，最终状态取决于厂商内核实现。
        if (boolean) {
            builder.append("chmod 777 /sys/class/power_supply/usb/pd_active 2>/dev/null\n")
            builder.append("echo 1 > /sys/class/power_supply/usb/pd_active 2>/dev/null\n")
        }
        if (KeepShellPublic.doCmdSync(builder.toString()) == "error") {
            return false
        }
        // 回读确认，并让"只有 pd_active 没有 pd_allowed"的机型也能正确反映状态
        // （原来 pdAllowed() 只读 pd_allowed，这类机型开关永远打不开也关不掉）。
        return if (RootFile.fileExists("/sys/class/power_supply/usb/pd_allowed")) {
            KernelProrp.getProp("/sys/class/power_supply/usb/pd_allowed") == value
        } else {
            (KernelProrp.getProp("/sys/class/power_supply/usb/pd_active") == "1") == boolean
        }
    }

    fun pdActive(): Boolean {
        return KernelProrp.getProp("/sys/class/power_supply/usb/pd_active") == "1"
    }

    public fun getChargeFull(): Int {
        val value = KernelProrp.getProp("/sys/class/power_supply/bms/charge_full")
        return if (Regex("^[0-9]+").matches(value)) (value.toInt() / 1000) else 0
    }

    public fun setChargeFull(mAh: Int) {
        KernelProrp.setProp("/sys/class/power_supply/bms/charge_full", (mAh * 1000).toString())
    }

    public fun getCapacity(): Int {
        val value = KernelProrp.getProp("/sys/class/power_supply/battery/capacity")
        return if (Regex("^[0-9]+").matches(value)) value.toInt() else 0
    }

    public fun setCapacity(capacity: Int) {
        KernelProrp.setProp("/sys/class/power_supply/battery/capacity", capacity.toString())
    }

    private var kernelCapacitySupported: Boolean? = null

    // 从内核读取可以精确到0.01的电量，但有些内核数值是错的，所以需要和系统反馈的电量(approximate)比对，如果差距太大则认为内核数值无效，不再读取
    public fun getKernelCapacity(approximate: Int): Float {
        if (kernelCapacitySupported == null) {
            kernelCapacitySupported = RootFile.fileExists("/sys/class/power_supply/bms/capacity_raw")
        }
        if (kernelCapacitySupported == true) {
            try {
                val raw = KernelProrp.getProp("/sys/class/power_supply/bms/capacity_raw")
                val capacityValue = raw.toInt()

                val valueMA = if (Math.abs(capacityValue - approximate) > Math.abs((capacityValue / 100f) - approximate)) {
                    capacityValue / 100f
                } else {
                    raw.toFloat()
                }
                // 如果和系统反馈的电量差距超过5%，则认为数值无效，不再读取
                return if (Math.abs(valueMA - approximate) > 5) {
                    kernelCapacitySupported = false
                    -1f
                } else {
                    valueMA
                }
            } catch (ex: java.lang.Exception) {
                kernelCapacitySupported = false
            }
        }
        return -1f
    }
}
