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
}
