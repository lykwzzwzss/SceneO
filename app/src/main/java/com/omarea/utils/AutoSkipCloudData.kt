package com.omarea.utils

import android.content.Context
import com.omarea.Scene
import com.omarea.store.AutoSkipConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class AutoSkipCloudData {
    companion object {
        private val updating = AtomicBoolean(false)
        private const val MAX_RESPONSE_CHARS = 1_048_576
    }

    fun updateConfig(context: Context, showMsg: Boolean) {
        if (!updating.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        GlobalScope.launch(Dispatchers.IO) {
            try {
                val url = URL("https://vtools.oss-cn-beijing.aliyuncs.com/addin/auto-skip-config-v1.json")
                val connection = url.openConnection()
                // 设置连接方式：get
                // connection.setRequestMethod("GET");
                // 设置连接主机服务器的超时时间：15000毫秒
                connection.connectTimeout = 15000
                // 设置读取远程返回的数据时间：60000毫秒
                connection.readTimeout = 20000
                val stringBuilder = StringBuilder()
                BufferedReader(InputStreamReader(connection.getInputStream(), Charsets.UTF_8)).use { bufferedReader ->
                    val buffer = CharArray(4096)
                    while (true) {
                        val count = bufferedReader.read(buffer)
                        if (count < 0) break
                        require(stringBuilder.length + count <= MAX_RESPONSE_CHARS)
                        stringBuilder.append(buffer, 0, count)
                    }
                }
                val data = JSONArray(stringBuilder.toString())
                val rules = LinkedHashMap<String, String>()
                for (index in 0 until data.length()) {
                    val row = data.getJSONObject(index)
                    val activity = row.getString("activity").trim()
                    val id = row.getString("viewId").trim()
                    require(activity.isNotEmpty() && id.substringBefore(":id/", "").isNotEmpty() &&
                        id.substringAfter(":id/", "").isNotEmpty())
                    val existing = rules.put(activity, id)
                    require(existing == null || existing == id)
                }
                require(rules.isNotEmpty())
                AutoSkipConfigStore(appContext).use { it.replaceRules(rules) }
                if (showMsg) {
                    Scene.toast("从云端获得 ${rules.size} 条自动跳过规则")
                }
            } catch (ex: Exception) {
                android.util.Log.w("SceneAutoSkip", "Unable to update auto-skip rules", ex)
                if (showMsg) {
                    Scene.toast("获取云端配置数据失败~")
                }
            } finally {
                updating.set(false)
            }
        }
    }
}
