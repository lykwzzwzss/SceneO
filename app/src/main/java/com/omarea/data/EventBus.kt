package com.omarea.data

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

object EventBus {
    private val eventReceivers = CopyOnWriteArrayList<IEventReceiver>()

    /**
     * 发布事件
     *
     * @param eventType 事件类型
     */
    fun publish(eventType: EventType?, data: HashMap<String, Any>? = null) {
        if (eventType == null || eventReceivers.isEmpty()) return
        for (eventReceiver in eventReceivers) {
            try {
                if (eventReceiver.eventFilter(eventType)) {
                    if (eventReceiver.isAsync) {
                        HandlerThread(eventReceiver, eventType, data).start()
                    } else {
                        eventReceiver.onReceive(eventType, data)
                    }
                }
            } catch (ex: Exception) {
                Log.e("SceneEventBus", "" + ex.message)
            }
        }
    }

    /**
     * 订阅事件
     *
     * @param eventReceiver 事件接收器
     */
    fun subscribe(eventReceiver: IEventReceiver) {
        if (eventReceivers.addIfAbsent(eventReceiver)) {
            eventReceiver.onSubscribe()
        }
    }

    /**
     * 取消订阅事件
     *
     * @param eventReceiver 事件接收器
     */
    fun unsubscribe(eventReceiver: IEventReceiver) {
        if (eventReceivers.remove(eventReceiver)) {
            eventReceiver.onUnsubscribe()
        }
    }

    internal class HandlerThread(
        private val eventReceiver: IEventReceiver,
        private val eventType: EventType,
        private val data: HashMap<String, Any>?
    ) : Thread() {
        override fun run() {
            eventReceiver.onReceive(eventType, data)
        }
    }
}
