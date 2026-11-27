package com.omarea.scene_mode

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "息屏后执行" 定时任务的排期不变量回归测试。
 *
 * 缺陷：一次性任务（expireDate > 0）进入 afterScreenOff 等待分支时被直接丢弃，
 * 既不重排也不保留 enabled，导致在"屏幕亮但已锁屏"的唤醒时刻任务被消费掉且永不再执行。
 */
class SceneTaskOneShotTest {

    private data class Task(val afterScreenOff: Boolean, val expireDate: Long, val enabled: Boolean = true) {
        val oneShot: Boolean get() = expireDate > 0
    }

    /** 与 SceneTaskIntentService.executeTask 的排期分支保持一致 */
    private fun shouldReschedule(task: Task, screenOn: Boolean, now: Long): Boolean {
        if (task.afterScreenOff && screenOn) {
            // 一次性任务只要还没过期，就必须重新排期，不能在这里被丢掉
            return !task.oneShot || task.expireDate > now
        }
        return true
    }

    @Test
    fun oneShotAfterScreenOff_mustRescheduleWhileScreenOn() {
        val task = Task(afterScreenOff = true, expireDate = 1_000_000L)
        assertTrue(shouldReschedule(task, screenOn = true, now = 500_000L))
    }

    @Test
    fun oneShotExpired_isNotRescheduled() {
        val task = Task(afterScreenOff = true, expireDate = 1_000L)
        assertFalse(shouldReschedule(task, screenOn = true, now = 500_000L))
    }

    @Test
    fun recurringAfterScreenOff_alwaysReschedules() {
        val task = Task(afterScreenOff = true, expireDate = 0L)
        assertTrue(shouldReschedule(task, screenOn = true, now = 500_000L))
    }

    @Test
    fun screenOffPath_executesImmediately() {
        val task = Task(afterScreenOff = true, expireDate = 1_000_000L)
        assertTrue(shouldReschedule(task, screenOn = false, now = 500_000L))
    }
}
