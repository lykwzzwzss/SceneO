package com.omarea.vtools.dialogs

import android.os.Build
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.omarea.common.shell.KeepShellPublic
import com.omarea.common.ui.AppToast
import com.omarea.common.ui.DialogHelper
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Created by Hello on 2018/01/22.
 */

class DialogAddinWIFI(private val context: FragmentActivity) {
    private suspend fun showOld() {
        var wifiInfo = withContext(Dispatchers.IO) {
            KeepShellPublic.doCmdSync("head -c 524288 /data/misc/wifi/wpa_supplicant.conf")
        }
        if (wifiInfo.isNotEmpty() && wifiInfo != "error") {
            val infos = wifiInfo.split("\n\n")
            val sb = StringBuilder()

            for (row in infos) {
                if (row.trim().startsWith("network=")) {
                    sb.append(row)
                }
            }

            wifiInfo = sb.toString()
                    .replace(Regex("[\\s\\t]{0,}network=\\{"), "\n")
                    .replace(Regex("[\\s\\t]{0,}bssid=.*"), "") //bssid
                    .replace(Regex("[\\s\\t]{0,}ssid="), "\n网络：") //SSID
                    .replace(Regex("[\\s\\t]{0,}psk="), "\n密码：") //密码
                    .replace(Regex("[\\s\\t]{0,}priority=.*"), "") //优先级
                    .replace(Regex("[\\s\\t]{0,}key_mgmt=.*"), "") //加密方式
                    .replace(Regex("[\\s\\t]{0,}id_str=.*"), "") //idstr
                    .replace(Regex("[\\s\\t]{0,}disabled=.*"), "") //disabled
                    .replace("}", "")
                    .replace("\"", "")
                    .trim()

            DialogHelper.alert(context, "已保存的 Wi-Fi 记录", wifiInfo.ifEmpty { "没有可显示的网络记录" })
        } else {
            com.omarea.common.ui.AppToast.show(context, "没有读取到这个文件，也许不支持您的设备吧！", Toast.LENGTH_LONG)
        }
    }

    fun show() {
        val path = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            "/data/misc/apexdata/com.android.wifi/WifiConfigStore.xml"
        } else {
            "/data/misc/wifi/WifiConfigStore.xml"
        }
        context.lifecycleScope.launch {
            val dump = withContext(Dispatchers.IO) {
                KeepShellPublic.doCmdSync("head -c 524288 '$path'")
            }
            if (dump.isBlank() || dump == "error") {
                showOld()
                return@launch
            }
            val result = withContext(Dispatchers.Default) {
                runCatching { parseNetworks(dump) }.getOrNull()
            }
            when {
                result == null -> AppToast.show(context, "当前系统的 Wi-Fi 记录无法解析", Toast.LENGTH_LONG)
                result.isEmpty() -> DialogHelper.alert(context, "已保存的 Wi-Fi 记录", "没有可显示的网络记录")
                else -> DialogHelper.alert(context, "已保存的 Wi-Fi 记录", result)
            }
        }
    }

    private fun parseNetworks(xml: String): String {
        require(!xml.contains("<!DOCTYPE", ignoreCase = true) && !xml.contains("<!ENTITY", ignoreCase = true))
        val factory = DocumentBuilderFactory.newInstance().apply { isExpandEntityReferences = false }
        val builder = factory.newDocumentBuilder()
        builder.setErrorHandler(org.xml.sax.helpers.DefaultHandler())
        val document = ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)).use { builder.parse(it) }
        val networks = document.getElementsByTagName("WifiConfiguration")
        val rows = ArrayList<String>()
        for (i in 0 until networks.length) {
            val fields = networks.item(i).childNodes
            var ssid: String? = null
            var password: String? = null
            for (j in 0 until fields.length) {
                val field = fields.item(j)
                if (field.nodeName != "string") continue
                when (field.attributes?.getNamedItem("name")?.nodeValue) {
                    "SSID" -> ssid = field.textContent
                    "PreSharedKey" -> password = field.textContent
                }
            }
            if (!ssid.isNullOrBlank()) {
                rows.add("网络：$ssid\n密码：${password?.takeUnless { it.isBlank() } ?: "无可显示的密码"}")
            }
        }
        return rows.joinToString("\n\n")
    }
}
