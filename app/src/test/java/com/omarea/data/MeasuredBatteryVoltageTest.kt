package com.omarea.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeasuredBatteryVoltageTest {
    @Test
    fun normalizesVoltsMillivoltsAndMicrovolts() {
        for (value in listOf("4.395", "4395\n", "4395000")) {
            assertEquals(4.395, GlobalStatus.parseMeasuredBatteryVoltage(value) ?: -1.0, 0.000001)
        }
    }

    @Test
    fun ignoresUnavailableOrImplausibleReadings() {
        for (value in listOf(null, "NA", "0", "439", "NaN")) {
            assertNull(GlobalStatus.parseMeasuredBatteryVoltage(value))
        }
    }
}
