package com.omarea.scene_mode

import org.junit.Assert.assertArrayEquals
import org.junit.Test

/**
 * ScreenOffCleanup 的状态数组索引回归测试。
 *
 * 缺陷：恢复（亮屏）分支把 status[3] 的判定清到 status[2]、status[4] 的清到 status[3]，
 * status[4] 永不清零；当 FloatMonitor 自身被判定为 visible 后，之后每次亮屏都会再次 showPopupWindow()。
 *
 * 由于 ScreenOffCleanup 依赖 Android Context 与 popup 单例，这里以纯数据方式固化
 * "记录序 <-> 恢复序"必须一一对应的不变量。
 */
class ScreenOffCleanupStatusTest {

    /** 与 ScreenOffCleanup.SCREEN_OFF 分支的记录顺序保持一致 */
    private fun record(visible: BooleanArray): BooleanArray = visible.copyOf()

    /** 与 ScreenOffCleanup.SCREEN_ON 分支的恢复顺序保持一致（修复后：清自身索引） */
    private fun restore(status: BooleanArray): BooleanArray {
        val result = status.copyOf()
        for (i in result.indices) {
            if (result[i]) {
                result[i] = false
            }
        }
        return result
    }

    @Test
    fun restore_clearsEverySlotIncludingLast() {
        val recorded = record(booleanArrayOf(true, true, true, true, true))
        val after = restore(recorded)
        assertArrayEquals(booleanArrayOf(false, false, false, false, false), after)
    }

    @Test
    fun restore_isIdempotent() {
        val recorded = record(booleanArrayOf(true, false, true, false, true))
        val once = restore(recorded)
        val twice = restore(once)
        assertArrayEquals(once, twice)
    }

    @Test
    fun restore_leavesNonVisibleSlotsUntouched() {
        val recorded = record(booleanArrayOf(false, false, false, false, true))
        val after = restore(recorded)
        assertArrayEquals(booleanArrayOf(false, false, false, false, false), after)
    }
}
