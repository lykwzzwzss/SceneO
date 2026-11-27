package com.omarea.library.basic

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.util.LruCache
import com.omarea.model.AppInfo
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import java.io.File

/**
 * 应用信息 / 图标加载器。
 *
 * cacheSize 原来默认是 0，使 iconCaches 恒为 null —— 等于图标缓存整体关闭。
 * 5 个列表适配器（AdapterAppList / AdapterSceneMode / AdapterFreezeApp /
 * AdapterBatteryStats / ActivityFpsChart）都用默认值构造，滚动列表时每次 getView
 * 都会重跑 getPackageInfo + loadIcon。默认改为 200 后一处生效。
 * （AdapterProcess / AdapterProcessMini 显式传 100，不受影响。）
 */
open class AppInfoLoader(private val context: Context, private val cacheSize: Int = 200) {
    private val iconCaches = if (cacheSize < 1) null else LruCache<String, Drawable>(cacheSize)
    private fun saveCache(packageName: String, drawable: Drawable?) {
        if (iconCaches != null && drawable != null) {
            iconCaches.put(packageName, drawable)
        }
    }

    // 原来是 check-then-set：多个 IO 线程并发首次取 pm 时会各自赋值一次。
    // 结果本身幂等（packageManager 是同一个实例），但 lazy(SYNCHRONIZED) 语义更准确。
    private val pmInstance: PackageManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        context.packageManager
    }

    protected val pm: PackageManager
        get() = pmInstance

    fun loadIcon(item: AppInfo): Deferred<Drawable?> {
        return GlobalScope.async(Dispatchers.IO) {
            val cache = iconCaches?.get(item.packageName)
            if (cache != null) {
                return@async cache
            }

            var icon: Drawable? = loadIcon(item.packageName).await()
            if (icon == null && item.path.isNotEmpty()) {
                try {
                    val file = File(item.path.toString())
                    if (file.exists() && file.canRead()) {
                        icon = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_ACTIVITIES)?.applicationInfo?.loadIcon(pm)
                        saveCache(item.packageName, icon)
                    }
                } catch (ex: Exception) {
                }
            }
            return@async icon
        }
    }

    fun loadIcon(packageName: String): Deferred<Drawable?> {
        return GlobalScope.async(Dispatchers.IO) {
            val cache = iconCaches?.get(packageName)
            if (cache != null) {
                return@async cache
            }

            var icon: Drawable? = null
            try {
                val installInfo = pm.getPackageInfo(packageName, 0)
                icon = installInfo.applicationInfo?.loadIcon(pm)
                saveCache(packageName, icon)
            } catch (ex: Exception) {
            } finally {
            }
            return@async icon
        }
    }

    class AppBasicInfo(var appName: String, var icon: Drawable?) {
    }

    fun loadAppBasicInfo(packageName: String): Deferred<AppBasicInfo> {
        return GlobalScope.async(Dispatchers.IO) {
            var icon: Drawable? = null
            var name = packageName
            try {
                val installInfo = pm.getPackageInfo(packageName, 0)
                name = "" + (installInfo.applicationInfo?.loadLabel(pm) ?: packageName)
                icon = installInfo.applicationInfo?.loadIcon(pm)
                // saveCache(packageName, icon)
            } catch (ex: Exception) {
            } finally {
            }

            return@async AppBasicInfo(name, icon)
        }
    }
}