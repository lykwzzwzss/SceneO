package com.omarea.ui.fps

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FpsIdleClassifierTest {

    @Test
    fun layerConfirmedIdleWithLowLoadIsIdle() {
        val mask = FpsIdleClassifier.classify(
            fpsList = listOf(0f, 0f, 0f),
            cpuLoadList = listOf(8f, 10f, 6f),
            gpuLoadList = listOf(2f, 0f, 1f),
            layerIdleFlags = listOf(1, 1, 1)
        )
        assertArrayEquals(booleanArrayOf(true, true, true), mask)
    }

    @Test
    fun heavyLoadDropIsNeverMisclassifiedAsIdle() {
        val mask = FpsIdleClassifier.classify(
            fpsList = listOf(60f, 2f, 3f, 60f),
            cpuLoadList = listOf(40f, 85f, 30f, 42f),
            gpuLoadList = listOf(50f, 20f, 70f, 48f),
            layerIdleFlags = listOf(0, 1, -1, 0)
        )
        assertArrayEquals(booleanArrayOf(false, false, false, false), mask)
    }

    @Test
    fun fallbackLowFpsAndLowLoadIsIdle() {
        val mask = FpsIdleClassifier.classify(
            fpsList = listOf(12f, 10f, 14f),
            cpuLoadList = listOf(12f, 15f, 10f),
            gpuLoadList = listOf(4f, 3f, 5f),
            layerIdleFlags = listOf(-1, -1, -1)
        )
        assertArrayEquals(booleanArrayOf(true, true, true), mask)
    }

    @Test
    fun isolatedOneSecondDipDuringActiveRenderingIsProtectedAsActive() {
        val mask = FpsIdleClassifier.classify(
            fpsList = listOf(60f, 60f, 2f, 60f, 60f),
            cpuLoadList = listOf(30f, 32f, 25f, 31f, 30f),
            gpuLoadList = listOf(25f, 28f, 15f, 26f, 25f),
            layerIdleFlags = listOf(-1, -1, -1, -1, -1)
        )
        assertFalse(mask[2])
        assertTrue(mask.none { it })
    }
}
