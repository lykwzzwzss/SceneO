package com.omarea.vtools.activities

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.omarea.scene_mode.ModeSwitcher
import com.omarea.vtools.popup.FloatPowercfgSelector

class ActivityPowerModeTile : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (ModeSwitcher().modeConfigCompleted()) {
            if (!com.omarea.library.permissions.GeneralPermissions(this).ensureOverlayPermission()) {
                com.omarea.Scene.toast("为Scene授权显示悬浮窗权限，从而在应用中快速切换模式！", Toast.LENGTH_SHORT)
            } else {
                FloatPowercfgSelector(this.applicationContext).open(this.packageName)
            }

        } else {
            com.omarea.common.ui.AppToast.show(this, "性能配置未完成，无法使用快捷切换！", Toast.LENGTH_SHORT);
        }
        finish()
    }
}
