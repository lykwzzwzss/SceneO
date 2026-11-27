package com.omarea.vtools.dialogs

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Context.CLIPBOARD_SERVICE
import android.util.Base64
import android.view.LayoutInflater
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.omarea.common.model.SelectItem
import com.omarea.common.shared.MagiskExtend
import com.omarea.common.ui.AppToast
import com.omarea.common.ui.DialogHelper
import com.omarea.common.ui.DialogItemChooser2
import com.omarea.library.shell.PropsUtils
import com.omarea.vtools.R
import com.omarea.vtools.activities.ActivityBase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Created by Hello on 2017/12/03.
 */

class DialogAddinModifyDevice(var context: ActivityBase) {

    val BACKUP_SUCCESS = "persist.vtools.device.backuped"
    val BACKUP_BRAND = "persist.vtools.brand"
    val BACKUP_MODEL = "persist.vtools.model"
    val BACKUP_PRODUCT = "persist.vtools.product"
    val BACKUP_DEVICE = "persist.vtools.device"
    val BACKUP_MANUFACTURER = "persist.vtools.manufacturer"
    private val backup by lazy { context.getSharedPreferences("scene_device_info_backup", Context.MODE_PRIVATE) }

    private fun getBackupProp(prop: String, default: String): String {
        backup.getString(prop, null)?.let { return it }
        val value = PropsUtils.getProp(prop)
        if (value == "null" || value == "error" || value.isBlank()) {
            return default
        }

        return value
    }

    val brand_prop = "ro.product.brand"
    val name_prop = "ro.product.name"
    val model_prop = "ro.product.model"
    val manufacturer_prop = "ro.product.manufacturer"
    val device_prop = "ro.product.device"

    fun modifyDeviceInfo() {
        //SM-N9500@samsung@samsung@dream2qltezc@dream2qltechn

        val layoutInflater = LayoutInflater.from(context)
        val dialog = layoutInflater.inflate(R.layout.dialog_addin_device, null)
        editModel = dialog.findViewById(R.id.dialog_addin_model) as EditText
        editBrand = dialog.findViewById(R.id.dialog_addin_brand) as EditText
        editProductName = dialog.findViewById(R.id.dialog_addin_name) as EditText
        editDevice = dialog.findViewById(R.id.dialog_addin_device) as EditText
        editManufacturer = dialog.findViewById(R.id.dialog_addin_manufacturer) as EditText

        (dialog.findViewById(R.id.dialog_addin_default) as Button).setOnClickListener {
            setDefault()
        }
        (dialog.findViewById(R.id.dialog_chooser) as Button).setOnClickListener {
            templateChooser()
        }
        DialogHelper.confirm(context, "", "", dialog, DialogHelper.DialogButton("保存", {
            val props = mapOf(
                brand_prop to editBrand.text.toString().trim(),
                name_prop to editProductName.text.toString().trim(),
                model_prop to editModel.text.toString().trim(),
                manufacturer_prop to editManufacturer.text.toString().trim(),
                device_prop to editDevice.text.toString().trim()
            ).filterValues { it.isNotEmpty() }
            if (props.isEmpty()) {
                AppToast.show(context, "请输入要修改的机型信息", Toast.LENGTH_SHORT)
            } else {
                context.lifecycleScope.launch {
                    val message = withContext(Dispatchers.IO) {
                        when {
                            !MagiskExtend.moduleInstalled() -> "请先安装并启用 Scene 附加模块"
                            !backupDefault() -> "无法保存原机型信息，修改已取消"
                            !MagiskExtend.setSystemProps(props) -> "未能保存机型信息"
                            else -> "机型信息已写入模块，手动重启后生效"
                        }
                    }
                    AppToast.show(context, message, Toast.LENGTH_LONG)
                }
            }
        }), DialogHelper.DialogButton("使用帮助", {
            DialogHelper.alert(context, "使用帮助", context.getString(R.string.dialog_addin_device_desc))
        }, false))
        loadCurrent()

        try {
            val cm = context.getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val data = cm.primaryClip
            val item = data?.run { getItemAt(0) }
            val content = item?.text
            if (!content.isNullOrEmpty()) {
                val copyData = String(Base64.decode(content.toString().trim(), Base64.DEFAULT))
                if (Regex("^.*@.*@.*@.*@.*\$").matches(copyData)) {
                    DialogHelper.confirm(context,
                            "可用的模板",
                            "检测到已复制的机型信息：\n\n$copyData\n\n是否立即使用？",
                            {
                                splitCodeStr(copyData)
                            })
                }
            }
        } catch (ex: Exception) {
        }
    }

    private fun splitCodeStr(codeStr: String) {
        if (Regex("^.*@.*@.*@.*@.*\$").matches(codeStr)) {
            val deviceInfos = codeStr.split("@")
            editModel.setText(deviceInfos[0])
            editBrand.setText(deviceInfos[1])
            editManufacturer.setText(deviceInfos[2])
            editProductName.setText(deviceInfos[3])
            editDevice.setText(deviceInfos[4])
        }
    }

    private lateinit var editModel: EditText
    private lateinit var editBrand: EditText
    private lateinit var editProductName: EditText
    private lateinit var editDevice: EditText
    private lateinit var editManufacturer: EditText

    private fun loadCurrent() {
        editBrand.setText(android.os.Build.BRAND)
        editModel.setText(android.os.Build.MODEL)
        editProductName.setText(android.os.Build.PRODUCT)
        editDevice.setText(android.os.Build.DEVICE)
        editManufacturer.setText(android.os.Build.MANUFACTURER)
    }

    private fun setDefault() {
        if (getBackupProp(BACKUP_SUCCESS, "false") != "true") {
            editBrand.setText(android.os.Build.BRAND)
            editModel.setText(android.os.Build.MODEL)
            editProductName.setText(android.os.Build.PRODUCT)
            editDevice.setText(android.os.Build.DEVICE)
            editManufacturer.setText(android.os.Build.MANUFACTURER)
        } else {
            editBrand.setText(getBackupProp(BACKUP_BRAND, android.os.Build.BRAND))
            editModel.setText(getBackupProp(BACKUP_MODEL, android.os.Build.MODEL))
            editProductName.setText(getBackupProp(BACKUP_PRODUCT, android.os.Build.PRODUCT))
            editDevice.setText(getBackupProp(BACKUP_DEVICE, android.os.Build.DEVICE))
            editManufacturer.setText(getBackupProp(BACKUP_MANUFACTURER, android.os.Build.MANUFACTURER))
        }
    }

    @SuppressLint("ApplySharedPref")
    private fun backupDefault(): Boolean {
        if (getBackupProp(BACKUP_SUCCESS, "false") == "true") return true
        return backup.edit()
            .putString(BACKUP_BRAND, android.os.Build.BRAND)
            .putString(BACKUP_MODEL, android.os.Build.MODEL)
            .putString(BACKUP_PRODUCT, android.os.Build.PRODUCT)
            .putString(BACKUP_DEVICE, android.os.Build.DEVICE)
            .putString(BACKUP_MANUFACTURER, android.os.Build.MANUFACTURER)
            .putString(BACKUP_SUCCESS, "true")
            .commit()
    }


    private fun templateChooser() {
        val items = ArrayList(context.resources.getStringArray(R.array.device_templates).map {
            SelectItem().apply {
                title = it
            }
        })
        val values = context.resources.getStringArray(R.array.device_templates_data)

        DialogItemChooser2(
                context.themeMode.isDarkMode,
                items,
                arrayListOf(),
                false,
                object : DialogItemChooser2.Callback {
                    override fun onConfirm(selected: List<SelectItem>, status: BooleanArray) {
                        if (selected.isNotEmpty()) {
                            items.indexOf(selected.first()).run {
                                splitCodeStr(values.get(this))
                            }
                        }
                    }
                })
                .show(context.supportFragmentManager, "device-template-chooser")
    }
}
