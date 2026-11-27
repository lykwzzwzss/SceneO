package com.omarea.data

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

object EventBus {
    private val eventReceivers = CopyOnWriteArrayList<IEventReceiver>()

    /**
     * 异步事件执行器。
     *
     * 此前每收到一个异步事件、每个 receiver 都会 new 一条裸 Thread：
     * 息屏/亮屏这类会连锁触发多个 receiver 的高频事件会瞬间拉起大量线程，
     * 属线程风暴。这里改为固定并发上限 + 有界队列，队列满时退化为同步执行，
     * 既不丢事件也不会无限堆积线程。
     */
    private val threadSeq = AtomicInteger(0)
    private val asyncExecutor = ThreadPoolExecutor(
        2, 4, 30L, TimeUnit.SECONDS,
        LinkedBlockingQueue(128),
        { r -> Thread(r, "scene-eventbus-" + threadSeq.incrementAndGet()).apply { isDaemon = true } },
        ThreadPoolExecutor.CallerRunsPolicy()
    )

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
                        dispatchAsync(eventReceiver, eventType, data)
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

    private fun dispatchAsync(eventReceiver: IEventReceiver, eventType: EventType, data: HashMap<String, Any>?) {
        asyncExecutor.execute {
            try {
                eventReceiver.onReceive(eventType, data)
            } catch (ex: Exception) {
                Log.e("SceneEventBus", "async dispatch failed: " + ex.message)
            }
        }
    }
}
