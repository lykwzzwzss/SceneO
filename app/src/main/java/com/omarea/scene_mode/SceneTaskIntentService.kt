package com.omarea.scene_mode

import android.app.IntentService
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.widget.Toast
import com.omarea.data.EventBus
import com.omarea.data.EventType
import com.omarea.data.GlobalStatus
import com.omarea.data.IEventReceiver
import com.omarea.library.basic.ScreenState
import com.omarea.store.TimingTaskStorage
import java.util.concurrent.ConcurrentHashMap

class SceneTaskIntentService : IntentService("SceneTaskIntentService") {
    companion object {
        private val waitingForScreenOff = ConcurrentHashMap.newKeySet<String>()
    }

    override fun onHandleIntent(intent: Intent?) {
        intent?.run {
            val taskId = if (intent.hasExtra("taskId")) intent.getStringExtra("taskId") else null
            taskId?.run {
                executeTask(this)
            }
        }
    }

    private fun executeTask(taskId: String) {
        val task = TimingTaskStorage(this).load(taskId) ?: return
        if (!task.enabled) return

        val discharging = GlobalStatus.batteryStatus == BatteryManager.BATTERY_STATUS_DISCHARGING
        val skipMessage = when {
            task.chargeOnly && discharging -> "未在充电状态，跳过定时任务"
            task.batteryCapacityRequire > 0 && discharging &&
                GlobalStatus.batteryCapacity < task.batteryCapacityRequire ->
                "电量低于${task.batteryCapacityRequire}%，跳过定时任务"
            else -> null
        }
        val manager = TimingTaskManager(this)
        val oneShot = task.expireDate > 0
        if (skipMessage == null && task.afterScreenOff && ScreenState(this).isScreenOn()) {
            if (!oneShot) manager.setTask(task)
            if (waitingForScreenOff.add(taskId)) {
                EventBus.subscribe(ScreenDelayTaskReceiver(taskId, applicationContext))
            }
            return
        }

        if (oneShot) {
            task.enabled = false
            manager.setTaskAndSave(task)
        } else {
            manager.setTask(task)
        }
        if (skipMessage != null) com.omarea.common.ui.AppToast.show(this, skipMessage, Toast.LENGTH_LONG)
        else TaskActionsExecutor(task.taskActions, task.customTaskActions, this).run()
    }

    // 屏幕关闭后才执行的任务
    class ScreenDelayTaskReceiver(private val taskId: String, private val context: Context, override val isAsync: Boolean = false) : IEventReceiver {
        override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
            EventBus.unsubscribe(this)
            if (!waitingForScreenOff.remove(taskId)) return
            val taskIntent = Intent(context, SceneTaskIntentService::class.java)
            taskIntent.putExtra("taskId", taskId)
            taskIntent.action = taskId

            this.context.startService(taskIntent)
        }

        override fun onSubscribe() {

        }

        override fun onUnsubscribe() {

        }

        override fun eventFilter(eventType: EventType): Boolean {
            return eventType == EventType.SCREEN_OFF
        }
    }
}
