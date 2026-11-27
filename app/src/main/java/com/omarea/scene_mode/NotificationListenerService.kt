package com.omarea.scene_mode

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

// 通知监听（游戏勿扰）
class NotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) {
            return
        }
        /*
        if (sbn.isOngoing) {
            com.omarea.common.ui.AppToast.show(this,  sbn.id.toString() + "正在后台运行...", Toast.LENGTH_SHORT)
            return
        }
        */
        if (sbn.isClearable) {
            val instance = SceneMode.getCurrentInstance()
            if (instance == null) {
                // Log.e("vtool-disnotice", "辅助服务未启动")
                return
            } else {
                /*
                if (sbn.isOngoing) {
                    // 正在前台运行！！？
                    cancelNotification(sbn.key)
                } else {
                    if (instance.onNotificationPosted()) {
                        cancelNotification(sbn.key)
                    }
                }
                */
                if (instance.onNotificationPosted()) {
                    // 原第一行 `sbn.notification.flags.and(FLAG_AUTO_CANCEL)` 是无副作用的死代码：
                    // 结果被直接丢弃，导致"只取消 AUTO_CANCEL 通知"的判断从未生效，
                    // 实际行为是不加区分地取消全部可清除通知。这里保持既有产品行为不变（全部拦截），
                    // 仅删除死语句，并让取消失败不再被完全吞掉。
                    try {
                        cancelNotification(sbn.key)
                    } catch (ex: Exception) {
                        android.util.Log.e("SceneNotification", "cancelNotification failed: " + ex.message)
                    }
                }
            }
        }
    }
}
