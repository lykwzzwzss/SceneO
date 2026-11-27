package com.omarea.permissions

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.omarea.common.shell.KeepShellPublic

/**
 * Created by Hello on 2018/02/03.
 */

class WriteSettings {
    fun checkPermission(context: Context): Boolean {
        return try {
            Settings.System.canWrite(context)
        } catch (ex: Exception) {
            false
        }
    }

    fun setPermissionByRoot(context: Context) {
        KeepShellPublic.doCmdSync("appops set ${context.packageName} WRITE_SETTINGS allow")
    }

    fun requestPermission(context: Context) {
        try {
            com.omarea.common.ui.AppToast.show(context, "请为Scene授予“修改系统设置”权限，以确保“场景模式”功能能正常运行！", Toast.LENGTH_LONG)
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            val uri = Uri.fromParts("package", context.packageName, null)
            intent.data = uri
            context.startActivity(intent)
        } catch (ex: Exception) {
        }
    }
}
