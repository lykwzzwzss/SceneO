package com.omarea.library.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A2-4 回归：/proc/swaps 列解析不得抛异常。
 *
 * 缺陷：swapUsedSize / zramUsedSize / zramPriority 三个 getter 里，
 * 取列语句（cols[3] / cols[4]）落在 try **之外**，行短时抛
 * IndexOutOfBoundsException 并从 getter 直接逃逸。
 * 三个 getter 的调用方是 ActivitySwap 里的裸 TimerTask，
 * 异常逃逸会静默打死该 Timer —— swap 用量从此不再刷新，而且不会自愈。
 *
 * /proc/swaps 的列数确实随内核版本与后端（zram / 文件 / 分区）变化：
 *   Filename  Type  Size  Used  Priority
 * 但异常行（读取被截断、su 超时被切成半行）只有 1~2 列，
 * 这正是原实现会崩的输入。
 */
class SwapColumnParseTest {

    private val normalRow = "/dev/block/zram0 partition 2097148 52428 -2"

    @Test
    fun normalRow_parsesUsedAndPriority() {
        assertEquals(52428, SwapUtils.columnAsInt(normalRow, 3))
        assertEquals(-2, SwapUtils.columnAsInt(normalRow, 4))
    }

    @Test
    fun truncatedRow_returnsNullInsteadOfThrowing() {
        // 这两条就是原实现会抛 IndexOutOfBoundsException 的形态
        assertNull(SwapUtils.columnAsInt("/dev/block/zram0", 3))
        assertNull(SwapUtils.columnAsInt("/dev/block/zram0 partition", 3))
        assertNull(SwapUtils.columnAsInt("", 4))
    }

    @Test
    fun nonNumericColumn_returnsNull() {
        assertNull(SwapUtils.columnAsInt("/swapfile file - - -", 3))
        assertNull(SwapUtils.columnAsInt("Filename Type Size Used Priority", 3))
    }

    @Test
    fun negativeIndex_returnsNull() {
        assertNull(SwapUtils.columnAsInt(normalRow, -1))
    }

    @Test
    fun headerRowDoesNotCrash() {
        // 调用方按 startsWith/endsWith 过滤，但 header 仍可能命中 endsWith 分支
        val header = "Filename				Type		Size	Used	Priority"
        assertNull(SwapUtils.columnAsInt(header, 3))
    }
}
