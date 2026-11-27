package com.omarea.vtools.dialogs

import android.content.Context
import android.view.LayoutInflater
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.omarea.common.shared.RawText
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.ui.AppToast
import com.omarea.common.ui.DialogHelper
import com.omarea.store.SpfConfig
import com.omarea.vtools.R
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Created by Hello on 2018/01/17.
 */

class DialogCustomMAC(private val context: FragmentActivity) {
    private val spf = context.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)

    fun modifyMAC(mode: Int) {
        val layoutInflater = LayoutInflater.from(context)
        val dialog = layoutInflater.inflate(R.layout.dialog_addin_mac, null)
        val macInput = dialog.findViewById(R.id.dialog_addin_mac_input) as EditText
        val autoChange = dialog.findViewById(R.id.dialog_addin_mac_autochange) as CheckBox
        macInput.setText(spf.getString(SpfConfig.GLOBAL_SPF_MAC, "ec:d0:9f:af:95:01"))

        autoChange.isChecked = spf.getInt(SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE, 0) == mode

        DialogHelper.confirm(context, "自定义WIFI MAC", "", dialog, {
            val mac = macInput.text.toString().trim().replace('-', ':').lowercase(Locale.ROOT)
            if (!Regex("[0-9a-f]{2}(?::[0-9a-f]{2}){5}").matches(mac) ||
                mac == "00:00:00:00:00:00" || mac.substring(0, 2).toInt(16) and 1 != 0) {
                AppToast.show(context, "请输入有效的单播 MAC 地址", Toast.LENGTH_LONG)
                return@confirm
            }

            val raw = if (mode == SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE_1) {
                RawText.getRawText(context, R.raw.change_mac_1)
            } else if (mode == SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE_2) {
                RawText.getRawText(context, R.raw.change_mac_2)
            } else {
                RawText.getRawText(context, R.raw.change_mac_1)
            }
            val persist = autoChange.isChecked
            context.lifecycleScope.launch {
                val confirmed = withContext(Dispatchers.IO) {
                    val shell = "mac=\"$mac\"\n" + raw +
                        "\n[ \"\$(cat /sys/class/net/wlan0/address 2>/dev/null)\" = \"\$mac\" ] && echo SCENE_MAC_OK"
                    val ok = KeepShellPublic.doCmdSync(shell).lineSequence().lastOrNull() == "SCENE_MAC_OK"
                    if (ok) {
                        val edit = spf.edit().putString(SpfConfig.GLOBAL_SPF_MAC, mac)
                        if (persist) {
                            edit.putInt(SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE, mode)
                        } else {
                            edit.remove(SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE)
                        }
                        edit.apply()
                    } else if (!persist && spf.getInt(SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE, 0) == mode) {
                        spf.edit().remove(SpfConfig.GLOBAL_SPF_MAC_AUTOCHANGE_MODE).apply()
                    }
                    ok
                }
                AppToast.show(context, if (confirmed) "MAC 已修改" else "系统未确认 MAC 已修改", Toast.LENGTH_SHORT)
            }
        })
    }
}
