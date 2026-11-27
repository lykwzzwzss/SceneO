package com.omarea.library.shell

import com.omarea.common.shell.KeepShell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayerFpsCollectorParserTest {

    private val collector = LayerFpsCollector(KeepShell(false))

    @Test
    fun parsesAndroid16RequestedLayerStateFrom7e292441() {
        val raw = "RequestedLayerState{com.omarea.vtools/com.omarea.vtools.activities.ActivityFpsChart#150 parentId=149}"
        val parsed = collector.extractLayerName(raw)
        assertEquals("com.omarea.vtools/com.omarea.vtools.activities.ActivityFpsChart#150", parsed)
        assertFalse(collector.isIgnoredLayer(parsed!!))
    }

    @Test
    fun ignoresAndroid16ContainerAndInputSinkLayers() {
        val inputSink = collector.extractLayerName(
            "RequestedLayerState{be1f79d ActivityRecordInputSink com.omarea.vtools/.activities.ActivityFpsChart#154 parentId=148 z=-2147483648}"
        )!!
        val windowState = collector.extractLayerName(
            "RequestedLayerState{760dce8 com.omarea.vtools/com.omarea.vtools.activities.ActivityFpsChart#149 parentId=148}"
        )!!
        val activityRecord = collector.extractLayerName(
            "RequestedLayerState{ActivityRecord{152466450 u0 com.omarea.vtools/.activities.ActivityFpsChart#148 parentId=114 z=1}"
        )!!

        assertTrue(collector.isIgnoredLayer(inputSink))
        assertTrue(collector.isIgnoredLayer(windowState))
        assertTrue(collector.isIgnoredLayer(activityRecord))
    }

    @Test
    fun parsesAndroid12BlastAndMainLayersFromMzwcDevice() {
        val blast = collector.extractLayerName(
            "SurfaceView[com.omarea.vtools/com.omarea.vtools.activities.ActivityMain](BLAST)#0"
        )!!
        val bg = collector.extractLayerName(
            "Background for SurfaceView[com.omarea.vtools/com.omarea.vtools.activities.ActivityMain]#0"
        )!!
        val mainWin = collector.extractLayerName(
            "com.omarea.vtools/com.omarea.vtools.activities.ActivityMain#0"
        )!!

        assertFalse(collector.isIgnoredLayer(blast))
        assertTrue(collector.isIgnoredLayer(bg))
        assertFalse(collector.isIgnoredLayer(mainWin))
    }

    /**
     * sample() 在锁内做 1~2 次 root 往返（doCmdSync 没有读超时），
     * reset() 由 UI 线程调用。若 reset() 也去抢同一把锁，
     * 一次 su 卡顿就会把 UI 线程一起拖住 → ANR。
     * 这条用例钉住"reset() 绝不等待 sample() 的监视器"。
     */
    @Test
    fun resetDoesNotBlockWhileSampleHoldsMonitor() {
        val target = LayerFpsCollector(KeepShell(false))
        val locked = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val holder = Thread {
            synchronized(target) {
                locked.countDown()
                release.await()
            }
        }
        holder.isDaemon = true
        holder.start()
        assertTrue("持锁线程未能启动", locked.await(2, java.util.concurrent.TimeUnit.SECONDS))

        val startNs = System.nanoTime()
        target.reset()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        release.countDown()
        holder.join(2_000L)

        assertTrue(
            "reset() 在 sample() 持锁期间阻塞了 " + elapsedMs + "ms，UI 线程会被 su 往返拖到 ANR",
            elapsedMs < 200L
        )
    }
}
