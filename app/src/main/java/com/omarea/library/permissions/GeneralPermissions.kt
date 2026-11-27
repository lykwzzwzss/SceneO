package com.omarea.library.permissions

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.PermissionChecker
import com.omarea.common.shell.KeepShellPublic
import com.omarea.permissions.CheckRootStatus

class GeneralPermissions(private val context: Context) {
    private fun checkPermission(permission: String): Boolean = PermissionChecker.checkSelfPermission(context, permission) == PermissionChecker.PERMISSION_GRANTED

    /**
     * 检查并在具备 Root 权限时自动授予悬浮窗权限
     */
    fun ensureOverlayPermission(): Boolean {
        if (Settings.canDrawOverlays(context)) {
            return true
        }
        if (CheckRootStatus.lastCheckResult || KeepShellPublic.checkRoot()) {
            KeepShellPublic.doCmdSync("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
            return Settings.canDrawOverlays(context)
        }
        return false
    }


    /**
     * 批量授予应用所需的 root 侧权限。
     * @return 整段脚本是否成功执行（原来无返回值，失败对调用方完全不可见）
     */
    fun grantPermissions(): Boolean {
        val shellStr = StringBuilder()
        // 必需的权限
        val requiredPermission = arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.CHANGE_CONFIGURATION,
                Manifest.permission.WRITE_SECURE_SETTINGS,
                Manifest.permission.SYSTEM_ALERT_WINDOW,
                Manifest.permission.MANAGE_EXTERNAL_STORAGE,
                // Manifest.permission.UNINSTALL_SHORTCUT,
                // Manifest.permission.INSTALL_SHORTCUT
        )
        requiredPermission.forEach {
            if (it == Manifest.permission.MANAGE_EXTERNAL_STORAGE) {
                // 所有文件访问权限（便于内置文件选择器加载文件）
                if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                    shellStr.append("appops set --uid ${context.packageName} MANAGE_EXTERNAL_STORAGE allow\n")
                }
            } else if (it == Manifest.permission.SYSTEM_ALERT_WINDOW) {
                if (!Settings.canDrawOverlays(context)) {
                    val option = it.substring("android.permission.".length)
                    shellStr.append("appops set ${context.packageName} ${option} allow\n")
                }
            } else {
                if (!checkPermission(it)) {
                    val option = it.substring("android.permission.".length)
                    shellStr.append("appops set ${context.packageName} ${option} allow\n")
                    // CHANGE_CONFIGURATION / WRITE_SECURE_SETTINGS 的 protectionLevel 是
                    // signature|privileged，pm grant 只会返回
                    // "Error: Permission ... is not a changeable permission type"，
                    // 白白往 shell 里多塞一条必然失败的命令。
                    if (it != Manifest.permission.WRITE_SECURE_SETTINGS &&
                            it != Manifest.permission.CHANGE_CONFIGURATION) {
                        shellStr.append("pm grant ${context.packageName} $it\n")
                    }
                }
            }
        }

        if (!checkPermission(Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)) {
            shellStr.append("dumpsys deviceidle whitelist +${context.packageName};\n")
        }

        /*
        // 不支持使用ROOT权限进行设置
        if (!checkPermission(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE)) {
            cmds.append("pm grant ${context.packageName} android.permission.BIND_NOTIFICATION_LISTENER_SERVICE;\n")
        }
        if (!checkPermission(Manifest.permission.WRITE_SETTINGS)) {
            cmds.append("pm grant ${context.packageName} android.permission.WRITE_SETTINGS;\n")
        }
        */
        if (shellStr.isEmpty()) {
            return true
        }
        // 原来丢弃返回值，用户点完"一键授权"拿不到任何成功/失败反馈
        return KeepShellPublic.doCmdSync(shellStr.toString()) != "error"
    }
}