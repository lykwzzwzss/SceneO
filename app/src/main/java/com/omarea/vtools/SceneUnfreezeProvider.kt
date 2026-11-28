package com.omarea.vtools

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.util.Log
import com.omarea.Scene
import com.omarea.scene_mode.SceneMode
import com.omarea.store.SceneConfigStore
import com.omarea.store.SpfConfig

class SceneUnfreezeProvider : ContentProvider() {
    private val packageNamePattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*$")

    // 冻结 Test: adb shell content delete --uri content://com.omarea.vtools.SceneUnfreezeProvider --where "id in ('com.estrongs.android.pop')"
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
        val caller = callingPackage
        if (caller != null && caller != context?.packageName && !whiteList.contains(caller)) {
            return 0
        }
        if (selection != null) {
            val store = SceneConfigStore(context)
            val apps = store.queryAppConfig(selection, selectionArgs)
            var count = 0
            for (app in apps) {
                if (app.freeze) {
                    SceneMode.freezeApp(app.packageName)
                    count ++
                }
            }
            store.close()
            // Log.d("SceneFreezeProvider", ">" + count)
            return count
        }
        return 0
    }

    private val whiteList = arrayOf(
            "android",
            "com.android.quicksearchbox", // 搜索
            "com.android.settings", // 设置
            // nova
            "com.teslacoilsw.launcher",
            // poco
            "com.mi.android.globallauncher",
            // miui
            "com.miui.home",
            // lawnchair 测试版
            "ch.deletescape.lawnchair.ci",
            // 一加桌面
            "net.oneplus.launcher",
            // 一加氢桌面
            "net.oneplus.h2launcher",
            // 一加hydrogen桌面
            "com.oneplus.hydrogen.launcher",
            // 微软桌面
            "com.microsoft.launcher",
            // LineageOS桌面
            "org.lineageos.trebuchet",
            // 魔趣桌面
            "org.mokee.lawnchair",
            // Pixel 启动器
            "com.google.android.apps.nexuslauncher")

    override fun getType(uri: Uri): String {
        return "application/json"
    }

    // 解冻
    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val caller = callingPackage ?: return null
        if (caller != context?.packageName && !whiteList.contains(caller)) return null
        val packageName = values?.getAsString("packageName") ?: return null
        if (!packageNamePattern.matches(packageName)) return null
        SceneMode.unfreezeApp(packageName)
        return uri
    }

    override fun onCreate(): Boolean {
        return true;
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?,
                       selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        return null
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<String>?): Int {
        return 0
    }
}
