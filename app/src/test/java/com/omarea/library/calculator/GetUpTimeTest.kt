package com.omarea.library.calculator

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GetUpTime 的边界回归测试。
 *
 * 缺陷：minutes 在 nowTimeValue == getUp 时返回 0，
 * 调用方 TimingTaskManager.setTask 会得到 delay = 0，
 * setExactAndAllowWhileIdle 立刻触发 → 服务重新排程 → 自旋。
 */
class GetUpTimeTest {

    @Test
    fun nextOccurrenceDelay_isAlwaysPositiveAndUnderOneDay() {
        for (getUp in 0 until 1440) {
            val delay = GetUpTime(getUp).nextOccurrenceDelayMillis
            assertTrue("getUp=$getUp delay=$delay 必须为正", delay > 0)
            assertTrue("getUp=$getUp delay=$delay 不能超过一天", delay <= 24 * 60 * 60 * 1000L)
        }
    }

    @Test
    fun nextOccurrenceDelay_neverReturnsZero() {
        for (getUp in 0 until 1440) {
            assertTrue(GetUpTime(getUp).nextOccurrenceDelayMillis != 0L)
        }
    }

    @Test
    fun minutes_isWithinOneDay() {
        for (getUp in 0 until 1440) {
            val minutes = GetUpTime(getUp).minutes
            assertTrue("getUp=$getUp minutes=$minutes", minutes in 1..1440)
        }
    }
}
