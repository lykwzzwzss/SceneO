package com.omarea.krscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmCommandGuardTest {
    @Test
    fun acceptsStartWithWhitelistedFlagsAndQuotesEveryToken() {
        val command = "am start -W -n com.miui.voiceassist/com.xiaomi.voiceassistant.AiSettings.AiShortcutActivity -a action.intent.action.VIEW"
        assertEquals(
                "'am' 'start' '-W' '-n' 'com.miui.voiceassist/com.xiaomi.voiceassistant.AiSettings.AiShortcutActivity' '-a' 'action.intent.action.VIEW'",
                AmCommandGuard.toSafeCommand(command)
        )
    }

    @Test
    fun acceptsStartActivityAndDataUriWithoutShellMetacharacters() {
        val command = "  am start-activity -W -d content://com.example.provider/items?id=1 -a android.intent.action.VIEW  "
        val safe = AmCommandGuard.toSafeCommand(command)
        assertTrue(safe != null)
        assertTrue(safe!!.startsWith("'am' 'start-activity' '-W' '-d' 'content://com.example.provider/items?id=1'"))
    }

    @Test
    fun rejectsOtherAmSubcommands() {
        assertNull(AmCommandGuard.toSafeCommand("am broadcast -a com.example.ACTION"))
        assertNull(AmCommandGuard.toSafeCommand("am instrument -w com.example/.TestRunner"))
        assertNull(AmCommandGuard.toSafeCommand("am force-stop com.example"))
        assertNull(AmCommandGuard.toSafeCommand("am monkey -p com.example 100"))
        assertNull(AmCommandGuard.toSafeCommand("am"))
        assertNull(AmCommandGuard.toSafeCommand("am start"))
    }

    @Test
    fun rejectsShellInjectionCharacters() {
        assertNull(AmCommandGuard.toSafeCommand("am start -n pkg/.X; rm -rf /data"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a x && reboot"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a x | sh"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a \$(id)"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a `id`"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a x > /data/local/tmp/x"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a x < /etc/passwd"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a x\nreboot"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a 'x y'"))
        assertNull(AmCommandGuard.toSafeCommand("am start -a \"x\""))
        assertNull(AmCommandGuard.toSafeCommand("am start -d content://x?a=1&b=2"))
        assertNull(AmCommandGuard.toSafeCommand(null))
    }

    @Test
    fun rejectsUnknownFlagsAndNonAmCommands() {
        assertNull(AmCommandGuard.toSafeCommand("sh -c id"))
        assertNull(AmCommandGuard.toSafeCommand("/system/bin/am start -n pkg/.X"))
        assertNull(AmCommandGuard.toSafeCommand("am start --start-profiler /data/local/tmp/profile"))
        assertNull(AmCommandGuard.toSafeCommand("am start -W -n pkg/.X && am broadcast -a x"))
    }
}
