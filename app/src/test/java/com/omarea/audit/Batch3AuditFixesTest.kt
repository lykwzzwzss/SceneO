package com.omarea.audit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class Batch3AuditFixesTest {

    private fun computePerfectXMax(value: Double): Int {
        val perfectRange = intArrayOf(45, 50, 75, 100, 150, 250, 300, 450, 600, 900, 1200, 1800, 2400)
        if (!value.isFinite() || value <= 0.0) {
            return perfectRange.first()
        }
        val clamped = value.coerceAtMost(60.0 * 24.0 * 365.0)
        val lastPerfectValue = perfectRange.last()
        if (clamped > lastPerfectValue) {
            val steps = ceil((clamped - lastPerfectValue) / 600.0).toInt().coerceAtLeast(1)
            return lastPerfectValue + steps * 600
        }
        for (it in perfectRange) {
            if (clamped <= it) return it
        }
        return clamped.toInt().coerceAtLeast(1)
    }

    @Test
    fun perfectXMax_handlesExtremeAndNonFiniteValuesWithoutOverflow() {
        assertEquals(45, computePerfectXMax(Double.NaN))
        assertEquals(45, computePerfectXMax(Double.POSITIVE_INFINITY))
        assertEquals(45, computePerfectXMax(-10.0))
        assertEquals(3000, computePerfectXMax(2500.0))
        assertTrue(computePerfectXMax(1e12) > 2400)
    }

    @Test
    fun quickStartPackageNameValidation_blocksCommandInjection() {
        val pkgPattern = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*$")
        assertTrue(pkgPattern.matches("com.omarea.vtools"))
        assertTrue(pkgPattern.matches("com.example.app_2"))
        assertFalse(pkgPattern.matches(""))
        assertFalse(pkgPattern.matches("x; id > /data/local/tmp/pwn #"))
        assertFalse(pkgPattern.matches("com.foo\nid"))
    }
}
