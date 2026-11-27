package com.omarea.library.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CpuLoadUtils.computeLoads 的纯逻辑回归测试。
 *
 * 覆盖 Batch 2 的两个缺陷：
 *  B2-02 读失败时不能返回空 map（调用方 loads[-1] 会因键缺失崩溃）——
 *        由 fail() 兜底，这里同时锁定 computeLoads 的"缺失即不出现"契约。
 *  B2-03 采不到数据的核不能被编造成 0%（0% 是合法真实值，会掩盖"没采到"）。
 *
 * /proc/stat 列序：cpu user nice system idle iowait irq softirq steal ...
 * idle 固定在下标 4，因此 fixture 必须按这个列序拼。
 */
class CpuLoadComputeTest {

    /** 按"总量 / 空闲量"拼一行；列序严格对齐内核的 /proc/stat */
    private fun line(prefix: String, total: Long, idle: Long): String {
        val busy = total - idle
        return prefix + " " + busy + " 0 0 " + idle + " 0 0 0 0"
    }

    private fun snapshot(total: Long, idle: Long): String = line("cpu", total, idle)

    private fun coreSnapshot(index: Int, total: Long, idle: Long): String =
        line("cpu" + index, total, idle)

    @Test
    fun computeLoads_returnsFiftyPercentForHalfIdle() {
        val prev = snapshot(1000, 400)
        val cur = snapshot(2000, 900)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        // total 增 1000，idle 增 500 -> 占用率 50%
        assertEquals(50.0, loads[-1]!!, 0.001)
    }

    @Test
    fun computeLoads_missingCoreIsAbsentNotZero() {
        // B2-03：上一份快照里没有 cpu1，本轮不能编造 cpu1=0%
        val prev = snapshot(1000, 400) + "\n" + coreSnapshot(0, 1000, 400)
        val cur = snapshot(2000, 900) + "\n" + coreSnapshot(0, 2000, 900) + "\n" + coreSnapshot(1, 5000, 100)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertTrue("cpu0 应被算出", loads.containsKey(0))
        assertFalse("cpu1 没有基线，必须缺席而不是 0%", loads.containsKey(1))
    }

    @Test
    fun computeLoads_zeroDeltaIsSkippedNotZero() {
        // B2-03：该核计时器没有推进（刚上线/离线），没有可信数据 -> 跳过
        val prev = coreSnapshot(2, 1000, 400)
        val cur = coreSnapshot(2, 1000, 400)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertFalse("无增量的核必须缺席", loads.containsKey(2))
    }

    @Test
    fun computeLoads_fullyBusyCoreIsHundred() {
        val prev = coreSnapshot(3, 1000, 400)
        val cur = coreSnapshot(3, 2000, 400)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertEquals(100.0, loads[3]!!, 0.001)
    }

    @Test
    fun computeLoads_fullyIdleCoreIsZeroOnlyWhenGenuinelyIdle() {
        // 真的全空闲时才返回 0；这与"没采到"必须区分得开
        val prev = coreSnapshot(0, 1000, 400)
        val cur = coreSnapshot(0, 2000, 1400)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertEquals(0.0, loads[0]!!, 0.001)
    }

    @Test
    fun computeLoads_negativeDeltaIsSkipped() {
        // 计数器回绕/快照错位：total 反而变小，不能把负分母带进除法
        // （原实现只判 ==0，负分母会算出 600% 这类越界值）
        val prev = coreSnapshot(0, 5000, 2000)
        val cur = coreSnapshot(0, 1000, 400)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertFalse("负增量必须缺席，而不是给出越界值", loads.containsKey(0))
    }

    @Test
    fun computeLoads_idleDeltaLargerThanTotalIsClamped() {
        // idle 增量大于总增量 -> 原始公式会给出负负载，必须钳到 0
        val prev = coreSnapshot(0, 1000, 400)
        val cur = coreSnapshot(0, 1100, 800)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        val v = loads[0]
        assertTrue("负载必须落在 0..100，实际 " + v, v != null && v >= 0.0 && v <= 100.0)
    }

    @Test
    fun computeLoads_handlesEmptySnapshots() {
        assertTrue(CpuLoadUtils.computeLoads("", "").isEmpty())
    }

    @Test
    fun computeLoads_ignoresMalformedLines() {
        // 表头被截断 / 非 cpu 开头的行必须被安全跳过，不能抛异常
        val prev = snapshot(1000, 400) + "\nintr 12345\ncpu0"
        val cur = snapshot(2000, 900) + "\nintr 99999\ncpu0 5"
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertEquals(50.0, loads[-1]!!, 0.001)
        assertNull("cpu0 行不足 5 列，必须被忽略", loads[0])
    }

    @Test
    fun computeLoads_aggregateNeverMixesWithPerCore() {
        // -1 是整体核，不能和 cpu0..N 混在一起
        val prev = snapshot(1000, 400) + "\n" + coreSnapshot(0, 1000, 400)
        val cur = snapshot(2000, 900) + "\n" + coreSnapshot(0, 2000, 400)
        val loads = CpuLoadUtils.computeLoads(prev, cur)
        assertEquals(50.0, loads[-1]!!, 0.001)
        assertEquals(100.0, loads[0]!!, 0.001)
    }

    @Test
    fun computeLoads_hotpluggedCoreAppearsOnceBaselineExists() {
        // 热插拔：第一次出现时缺席（没有基线），下一轮有了基线就能算出值
        val round1prev = snapshot(1000, 400)
        val round1cur = snapshot(2000, 900) + "\n" + coreSnapshot(1, 800, 200)
        val r1 = CpuLoadUtils.computeLoads(round1prev, round1cur)
        assertFalse("首轮 cpu1 无基线，必须缺席", r1.containsKey(1))

        val round2prev = round1cur
        val round2cur = snapshot(3000, 1400) + "\n" + coreSnapshot(1, 1800, 700)
        val r2 = CpuLoadUtils.computeLoads(round2prev, round2cur)
        assertTrue("次轮 cpu1 有基线，必须能算出值", r2.containsKey(1))
    }
}