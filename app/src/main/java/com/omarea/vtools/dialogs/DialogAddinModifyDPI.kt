package com.omarea.vtools.dialogs

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Point
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.LayoutInflater
import android.widget.*
import androidx.lifecycle.lifecycleScope
import com.omarea.common.shared.MagiskExtend
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.ui.AppToast
import com.omarea.common.ui.DialogHelper
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Created by Hello on 2017/12/03.
 */

class DialogAddinModifyDPI(var context: Activity) {
    private companion object {
        var previewPending = false
    }
    private val BACKUP_SCREEN_DPI: String = "screen_dpi"
    private val BACKUP_SCREEN_RATIO: String = "screen_ratio"
    private val BACKUP_SCREEN_WIDTH: String = "screen_width"
    private val DEFAULT_RATIO: Float = 16 / 9f
    private val DEFAULT_DPI: Int = 320
    private val DEFAULT_WIDTH: Int = 720

    @SuppressLint("ApplySharedPref")
    private fun backupDisplay(point: Point, dm: DisplayMetrics, context: Context) {
        val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE);
        if (!spf.contains(BACKUP_SCREEN_RATIO)) {
            spf.edit().putFloat(BACKUP_SCREEN_RATIO, point.y / point.x.toFloat()).commit()
        }
        if (!spf.contains(BACKUP_SCREEN_DPI) || !spf.contains(BACKUP_SCREEN_WIDTH)) {
            spf.edit().putInt(BACKUP_SCREEN_DPI, dm.densityDpi).commit()
            spf.edit().putInt(BACKUP_SCREEN_WIDTH, point.x).commit()
        }
    }

    private fun getHeightScaleValue(width: Int): Int {
        val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE);
        return (width * spf.getFloat(BACKUP_SCREEN_RATIO, DEFAULT_RATIO)).toInt()
    }

    private fun getDpiScaleValue(width: Int): Int {
        val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE);
        return (spf.getInt(BACKUP_SCREEN_DPI, DEFAULT_DPI) * width / spf.getInt(BACKUP_SCREEN_WIDTH, DEFAULT_WIDTH))
    }

    fun modifyDPI(display: Display, context: androidx.fragment.app.FragmentActivity) {
        val layoutInflater = LayoutInflater.from(context)
        val dialog = layoutInflater.inflate(R.layout.dialog_addin_dpi, null)
        val dpiInput = dialog.findViewById(R.id.dialog_addin_dpi_dpiinput) as EditText
        val widthInput = dialog.findViewById(R.id.dialog_addin_dpi_width) as EditText
        val heightInput = dialog.findViewById(R.id.dialog_addin_dpi_height) as EditText
        val quickChange = dialog.findViewById(R.id.dialog_addin_dpi_quickchange) as CheckBox

        val dm = DisplayMetrics()
        display.getMetrics(dm)
        val point = Point()
        display.getRealSize(point)

        backupDisplay(point, dm, context);

        dpiInput.setText(dm.densityDpi.toString())
        widthInput.setText(point.x.toString())
        heightInput.setText(point.y.toString())

        quickChange.isChecked = true
        dialog.findViewById<Button>(R.id.dialog_dpi_720).setOnClickListener {
            val width = 720
            widthInput.setText(width.toString())
            val height = getHeightScaleValue(width)
            heightInput.setText(height.toString())
            dpiInput.setText((dm.densityDpi.toFloat() * width / point.x).toInt().toString())
        }
        dialog.findViewById<Button>(R.id.dialog_dpi_1080).setOnClickListener {
            val width = 1080
            widthInput.setText(width.toString())
            heightInput.setText(getHeightScaleValue(width).toString())
            dpiInput.setText(getDpiScaleValue(width).toString())
        }
        dialog.findViewById<Button>(R.id.dialog_dpi_2k).setOnClickListener {
            val width = 1440
            widthInput.setText(width.toString())
            heightInput.setText(getHeightScaleValue(width).toString())
            dpiInput.setText(getDpiScaleValue(width).toString())
        }
        dialog.findViewById<Button>(R.id.dialog_dpi_4k).setOnClickListener {
            val width = 2160
            widthInput.setText(width.toString())
            heightInput.setText(getHeightScaleValue(width).toString())
            dpiInput.setText(getDpiScaleValue(width).toString())
        }

        val dialogInstance = DialogHelper.confirm(context, "DPI、分辨率", "", dialog, {
            val dpi = dpiInput.text.toString().trim().toIntOrNull()
            val width = widthInput.text.toString().trim().toIntOrNull()
            val height = heightInput.text.toString().trim().toIntOrNull()
            if (dpi == null || dpi < 96) {
                AppToast.show(context, "请输入有效的 DPI", Toast.LENGTH_SHORT)
                return@confirm
            }

            if (quickChange.isChecked) {
                if (width == null || height == null || width < 320 || height < 480) {
                    AppToast.show(context, "请输入有效的分辨率", Toast.LENGTH_SHORT)
                    return@confirm
                }
                if (previewPending) {
                    AppToast.show(context, "请先确认或撤销上一次显示设置", Toast.LENGTH_SHORT)
                    return@confirm
                }
                val before = KeepShellPublic.doCmdSync("wm size; wm density")
                if (effectiveSize(before) == null || effectiveDensity(before) == null) {
                    AppToast.show(context, "无法读取当前显示配置，未进行修改", Toast.LENGTH_SHORT)
                    return@confirm
                }
                val previousSize = displayValue(before, "Override size", "[0-9]+x[0-9]+") ?: "reset"
                val previousDpi = displayValue(before, "Override density", "[0-9]+") ?: "reset"
                val restore = { KeepShellPublic.doCmdSync("wm size $previousSize; wm density $previousDpi") }
                val size = "${width}x$height"
                val applied = KeepShellPublic.doCmdSync("wm size $size && wm density $dpi && echo OK")
                val after = KeepShellPublic.doCmdSync("wm size; wm density")
                if (applied != "OK" || effectiveSize(after) != size || effectiveDensity(after) != dpi.toString()) {
                    restore()
                    AppToast.show(context, "显示设置未通过校验，已尝试恢复原设置", Toast.LENGTH_LONG)
                } else {
                    autoResetConfirm { restore() }
                }
            } else {
                context.lifecycleScope.launch {
                    val message = withContext(Dispatchers.IO) {
                        when {
                            !MagiskExtend.moduleInstalled() -> "持久 DPI 需要启用 Scene 附加模块"
                            !MagiskExtend.setSystemProps(mapOf(
                                "ro.sf.lcd_density" to dpi.toString(),
                                "vendor.display.lcd_density" to dpi.toString()
                            )) -> "未能保存 DPI 到附加模块"
                            else -> "DPI 已写入模块，手动重启后生效。分辨率请用快速设置调整。"
                        }
                    }
                    AppToast.show(context, message, Toast.LENGTH_LONG)
                }
            }
        }, {})

        dialog.findViewById<Button>(R.id.dialog_dpi_reset).setOnClickListener {
            if (previewPending) {
                AppToast.show(context, "请先确认或撤销上一次显示设置", Toast.LENGTH_SHORT)
                return@setOnClickListener
            }
            if (dialogInstance.isShowing == true) {
                try {
                    dialogInstance.dismiss()
                } catch (ex: java.lang.Exception) {
                }
            }
            resetDisplay()
        }
    }

    private fun displayValue(text: String, label: String, pattern: String): String? =
        Regex("(?m)^${Regex.escape(label)}:\\s*($pattern)\\s*$").find(text)?.groupValues?.get(1)

    private fun effectiveSize(text: String): String? =
        displayValue(text, "Override size", "[0-9]+x[0-9]+")
            ?: displayValue(text, "Physical size", "[0-9]+x[0-9]+")

    private fun effectiveDensity(text: String): String? =
        displayValue(text, "Override density", "[0-9]+")
            ?: displayValue(text, "Physical density", "[0-9]+")

    private fun autoResetConfirm(restore: () -> Unit) {
        previewPending = true
        var dialog: DialogHelper.DialogWrap? = null
        var timeoutView: TextView? = null
        val timer = object : CountDownTimer(30_000, 1_000) {
            override fun onTick(remaining: Long) {
                timeoutView?.text = ((remaining + 999) / 1_000).toString()
            }

            override fun onFinish() {
                previewPending = false
                dialog?.dismiss()
                restore()
            }
        }.start()
        Handler(Looper.getMainLooper()).postDelayed({
            if (!previewPending || context.isFinishing || context.isDestroyed) return@postDelayed
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_addin_dpi_confirm, null)
            timeoutView = view.findViewById<TextView>(R.id.dpi_modify_timeout).apply { text = "28" }
            val confirmation = DialogHelper.customDialog(context, view, false)
            dialog = confirmation
            view.findViewById<Button>(R.id.btn_cancel).setOnClickListener {
                timer.cancel()
                previewPending = false
                confirmation.dismiss()
                restore()
            }
            view.findViewById<Button>(R.id.btn_confirm).setOnClickListener {
                timer.cancel()
                previewPending = false
                confirmation.dismiss()
            }
        }, 2_000)
    }

    private fun resetDisplay() {
        val result = KeepShellPublic.doCmdSync("wm size reset && wm density reset && echo OK")
        if (result != "OK") AppToast.show(context, "未能恢复默认显示设置", Toast.LENGTH_SHORT)
    }
}
