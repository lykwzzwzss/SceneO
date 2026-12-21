package com.omarea.common.shell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelPathValidatorTest {
    @Test
    fun acceptsNormalSysAndProcPaths() {
        assertTrue(KernelPathValidator.isValidReadPath("/sys/class/power_supply/battery/capacity"))
        assertTrue(KernelPathValidator.isValidReadPath("/proc/swaps"))
        assertTrue(KernelPathValidator.isValidReadPath("/sys/block/zram0/comp_algorithm"))
    }

    @Test
    fun rejectsOtherDirectoriesAndTraversal() {
        assertFalse(KernelPathValidator.isValidReadPath(""))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/"))
        assertFalse(KernelPathValidator.isValidReadPath("/data/local/tmp/x"))
        assertFalse(KernelPathValidator.isValidReadPath("/dev/cpuset/foreground/cpus"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/class/../proc/swaps"))
        assertFalse(KernelPathValidator.isValidReadPath("/proc/self/../../etc/passwd"))
    }

    @Test
    fun rejectsLineProtocolAndWhitespaceCharacters() {
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a\nKGET /proc/1/environ"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a\r/../../x"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a|b"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a b"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a\tb"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a\u0000b"))
        assertFalse(KernelPathValidator.isValidReadPath("/sys/a\u007fb"))
    }
}
