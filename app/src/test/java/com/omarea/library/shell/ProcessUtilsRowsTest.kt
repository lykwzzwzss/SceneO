package com.omarea.library.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ProcessUtils.rowsAfterHeader 的回归测试。
 *
 * 缺陷（B2-01，阻断级）：allProcess 里 skipRows 判断写在 index++ 之前，
 * `for (row in rows) { if (index < skipRows) continue; index++ ... }`
 * 在 skipRows=1 时 index 永远是 0，于是每一行都 continue，
 * 进程列表恒返回空 —— 进程管理页 / 悬浮窗任务管理器 / 首页进程卡片全部空白。
 *
 * 触发面：toybox 资产解压失败（无 root / /data 无空间 / SELinux 拒绝）后
 * 回落到裸 `ps -e -o ...`，该串 startsWith("ps") 为真 -> skipRows=1。
 * toybox 路径以绝对路径开头，skipRows=0，所以长期未暴露。
 */
class ProcessUtilsRowsTest {

    private val header = "  %CPU   RES   SWAP   NAME    PID   USER   COMMAND   CMDLINE"
    private val row1 = "   1.2  1024    128  system  1234  system  system_server  /system/bin/system_server"
    private val row2 = "   0.3   512      0  u0_a12  5678  u0_a12  com.example.app  com.example.app"

    @Test
    fun rowsAfterHeader_skipsExactlyOneHeaderRow() {
        val rows = ProcessUtils.rowsAfterHeader(listOf(header, row1, row2), 1)
        assertEquals(2, rows.size)
        assertEquals(row1, rows[0])
        assertEquals(row2, rows[1])
    }

    @Test
    fun rowsAfterHeader_keepsEveryRowWhenSkipIsZero() {
        // toybox 走绝对路径，skipRows=0，一行都不能丢
        val rows = ProcessUtils.rowsAfterHeader(listOf(header, row1, row2), 0)
        assertEquals(3, rows.size)
    }

    @Test
    fun rowsAfterHeader_regressionNeverReturnsEmptyForNonEmptyInput() {
        // 这就是 B2-01 的核心断言：只要有数据行，就绝不能返回空
        val rows = ProcessUtils.rowsAfterHeader(listOf(header, row1, row2), 1)
        assertTrue("回归：skipRows=1 绝不能让进程列表变空", rows.isNotEmpty())
    }

    @Test
    fun rowsAfterHeader_emptyInputStaysEmpty() {
        assertTrue(ProcessUtils.rowsAfterHeader(listOf(""), 1).isEmpty())
        assertTrue(ProcessUtils.rowsAfterHeader(emptyList(), 1).isEmpty())
    }

    @Test
    fun rowsAfterHeader_skipLargerThanInputIsSafe() {
        // 命令失败只返回 "error"（一行）时，skipRows=1 会清空，不能越界崩溃
        assertTrue(ProcessUtils.rowsAfterHeader(listOf("error"), 1).isEmpty())
        assertTrue(ProcessUtils.rowsAfterHeader(listOf("error"), 5).isEmpty())
    }

    @Test
    fun rowsAfterHeader_negativeSkipKeepsAll() {
        assertEquals(3, ProcessUtils.rowsAfterHeader(listOf(header, row1, row2), -1).size)
    }

    // ---- isSafeShellPackageName：root shell 注入面的回归 ----
    // killProcess(ProcessInfo) 会把 ps 的 NAME 列直接拼进
    // "killall -9 <name>;am force-stop <name>;am kill <name>" 并以 root 执行。
    // NAME 是进程自定义的，所以这条边界必须挡住元字符。

    @Test
    fun safePackageName_acceptsOrdinaryPackages() {
        assertTrue(ProcessUtils.isSafeShellPackageName("com.omarea.vtools"))
        assertTrue(ProcessUtils.isSafeShellPackageName("android.process.acore"))
        assertTrue(ProcessUtils.isSafeShellPackageName("a"))
        assertTrue(ProcessUtils.isSafeShellPackageName("com_example_app"))
    }

    @Test
    fun safePackageName_acceptsSubProcessSuffix() {
        assertTrue(ProcessUtils.isSafeShellPackageName("com.example.app:remote"))
        assertTrue(ProcessUtils.isSafeShellPackageName("com.example.app:push.service_1"))
    }

    @Test
    fun safePackageName_rejectsShellMetacharacters() {
        // 这 5 条就是本修复要挡住的真实攻击形态
        assertFalse(ProcessUtils.isSafeShellPackageName("app_process.x;reboot"))
        assertFalse(ProcessUtils.isSafeShellPackageName("app.x|id"))
        assertFalse(ProcessUtils.isSafeShellPackageName("app x"))
        assertFalse(ProcessUtils.isSafeShellPackageName("app.x`id`"))
        assertFalse(ProcessUtils.isSafeShellPackageName("app.x$(id)"))
    }

    // ---- parseProcStatState：进程详情里"状态"一行的唯一数据来源 ----
    // 原实现查遍全仓库都找不到对 ProcessInfo.state 的赋值，
    // getState() 永远走 default 返回 "Unknown"。
    // /proc/<pid>/stat 的格式是 "pid (comm) state ..."，
    // 而 comm 允许包含空格与右括号，所以必须从最后一个 ')' 之后切分。

    @Test
    fun parseProcStatState_readsOrdinaryRow() {
        assertEquals("R", ProcessUtils.parseProcStatState("1234 (system_server) R 1 1234 1234 0 -1 4194560"))
        assertEquals("S", ProcessUtils.parseProcStatState("5678 (com.example.app) S 1 5678 5678 0 -1 4194304"))
        assertEquals("Z", ProcessUtils.parseProcStatState("99 (zombie_proc) Z 1 99 99 0 -1 0"))
    }

    @Test
    fun parseProcStatState_handlesParensAndSpacesInComm() {
        // comm 里出现右括号和空格时，按第一个 ')' 切分会取到错误的状态字符
        assertEquals("S", ProcessUtils.parseProcStatState("42 (my (weird) proc) S 1 42 42"))
        assertEquals("R", ProcessUtils.parseProcStatState("7 (a b c) R 1 7 7"))
    }

    @Test
    fun parseProcStatState_rejectsMalformedRows() {
        assertEquals("", ProcessUtils.parseProcStatState(""))
        assertEquals("", ProcessUtils.parseProcStatState("garbage without parens"))
        assertEquals("", ProcessUtils.parseProcStatState("1234 (no_state)"))
        // "error" 是 doCmdSync 的失败哨兵，不能被当成状态字符
        assertEquals("", ProcessUtils.parseProcStatState("error"))
    }

    @Test
    fun safePackageName_rejectsPathAndDotsOnly() {
        assertFalse(ProcessUtils.isSafeShellPackageName("/system/bin/app_process"))
        assertFalse(ProcessUtils.isSafeShellPackageName("."))
        assertFalse(ProcessUtils.isSafeShellPackageName("com..app"))
        assertFalse(ProcessUtils.isSafeShellPackageName(""))
        assertFalse(ProcessUtils.isSafeShellPackageName("app.x;"))
    }
}