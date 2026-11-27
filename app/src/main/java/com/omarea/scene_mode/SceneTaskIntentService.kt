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

        // 等待息屏的接收器必须有上限：
        // 原实现里 waitingForScreenOff 只在真正收到 SCREEN_OFF 时才移除，
        // 若用户之后不再息屏（或把任务禁用掉），EventBus 中的订阅会永久驻留。
        // 超过该时长后主动退订，下一次闹钟触发时会重新注册，行为不变。
        private const val SCREEN_OFF_WAIT_TIMEOUT_MS = 30 * 60 * 1000L
    }

    private val waitHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val waitReceivers = HashMap<String, ScreenDelayTaskReceiver>()

    /** 退订并清理一个"等息屏"等待项，返回该项此前是否存在 */
    @Synchronized
    private fun clearWaiting(taskId: String): Boolean {
        waitReceivers.remove(taskId)?.let { receiver ->
            EventBus.unsubscribe(receiver)
        }
        return waitingForScreenOff.remove(taskId)
    }

    @Synchronized
    private fun registerWaiting(taskId: String, receiver: ScreenDelayTaskReceiver): Boolean {
        waitReceivers[taskId] = receiver
        waitHandler.postDelayed({
            if (clearWaiting(taskId)) {
                android.util.Log.d("SceneTask", "waiting for screen off timed out: " + taskId)
            }
        }, SCREEN_OFF_WAIT_TIMEOUT_MS)
        return true
    }

    override fun onDestroy() {
        waitHandler.removeCallbacksAndMessages(null)
        synchronized(this) {
            for (receiver in waitReceivers.values) {
                EventBus.unsubscribe(receiver)
            }
            waitReceivers.clear()
        }
        waitingForScreenOff.clear()
        super.onDestroy()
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
            // 一次性任务进入"等息屏"分支时同样要重排下一次闹钟。
            // 此前只有非一次性任务会 setTask，导致 oneShot 任务在
            // "屏幕亮但已锁屏" 的唤醒时刻被消费掉且永不再排期。
            if (!oneShot) {
                manager.setTask(task)
            } else if (task.expireDate > System.currentTimeMillis()) {
                // 未过期的一次性任务：保留其 enabled 并留给息屏回调执行
                manager.setTaskAndSave(task)
            }
            if (waitingForScreenOff.add(taskId)) {
                val receiver = ScreenDelayTaskReceiver(taskId, applicationContext)
                registerWaiting(taskId, receiver)
                EventBus.subscribe(receiver)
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
    inner class ScreenDelayTaskReceiver(private val taskId: String, private val context: Context, override val isAsync: Boolean = false) : IEventReceiver {
        override fun onReceive(eventType: EventType, data: HashMap<String, Any>?) {
            EventBus.unsubscribe(this)
            if (!clearWaiting(taskId)) return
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
