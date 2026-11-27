package com.omarea.scene_mode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ImmersivePolicyControl 的纯逻辑回归测试。
 *
 * 覆盖两个已修复的缺陷：
 * 1. 通配符判据被硬编码成 STATUS，导致 isFullScreen() 对 immersive.full=apps 永远为 false；
 * 2. 包名用裸子串匹配，com.foo 会误命中 com.foobar。
 */
class ImmersivePolicyControlTest {

    private val NAV = ImmersivePolicyControl.NAV
    private val STATUS = ImmersivePolicyControl.STATUS
    private val FULL = ImmersivePolicyControl.FULL

    @Test
    fun tokensOf_stripsKeyPrefixAndSplits() {
        assertEquals(listOf("com.a", "com.b"), ImmersivePolicyControl.tokensOf("$FULL=com.a,com.b"))
        assertEquals(emptyList<String>(), ImmersivePolicyControl.tokensOf(""))
    }

    @Test
    fun isHide_matchesExactPackageToken() {
        val prop = "$FULL=com.a,com.b"
        assertTrue(ImmersivePolicyControl.isHide(prop, "com.a", FULL))
        assertTrue(ImmersivePolicyControl.isHide(prop, "com.b", FULL))
        assertFalse(ImmersivePolicyControl.isHide(prop, "com.c", FULL))
    }

    @Test
    fun isHide_doesNotMatchPackagePrefix() {
        // com.foo 不能因为 com.foobar 在列表里就判定为生效
        val prop = "$FULL=com.foobar"
        assertFalse(ImmersivePolicyControl.isHide(prop, "com.foo", FULL))
        assertTrue(ImmersivePolicyControl.isHide(prop, "com.foobar", FULL))
    }

    @Test
    fun isHide_negativeTokenWins() {
        val prop = "$NAV=*,!PLACEHOLDER"
        assertTrue(ImmersivePolicyControl.isHide(prop, "com.a", NAV))

        val excluded = "$NAV=*,-com.a"
        assertFalse(ImmersivePolicyControl.isHide(excluded, "com.a", NAV))
        assertTrue(ImmersivePolicyControl.isHide(excluded, "com.b", NAV))
    }

    @Test
    fun isHide_appsWildcardAppliesToFullScreen() {
        // 回归：旧实现里 isFullScreen 用 STATUS 的判据去查 full，导致这里永远 false
        val prop = "$FULL=apps"
        assertTrue(ImmersivePolicyControl.isHide(prop, "com.anything", FULL))
    }

    @Test
    fun isHide_starWildcardAppliesToFullScreen() {
        assertTrue(ImmersivePolicyControl.isHide("$FULL=*", "com.anything", FULL))
    }

    @Test
    fun isHide_emptyPropIsNeverHidden() {
        assertFalse(ImmersivePolicyControl.isHide("", "com.a", FULL))
    }

    @Test
    fun removeToken_keepsPrefixAndOtherTokens() {
        assertEquals("$FULL=com.b", ImmersivePolicyControl.removeToken("$FULL=com.a,com.b", "com.a", FULL))
        assertEquals("", ImmersivePolicyControl.removeToken("$FULL=com.a", "com.a", FULL))
    }

    @Test
    fun removeToken_doesNotDropPrefixSharingPackage() {
        // 删除 com.foo 不能把 com.foobar 一起带走
        assertEquals(
            "$FULL=com.foobar",
            ImmersivePolicyControl.removeToken("$FULL=com.foo,com.foobar", "com.foo", FULL)
        )
    }

    @Test
    fun removeToken_ignoresMismatchedKey() {
        val prop = "$NAV=com.a"
        assertEquals(prop, ImmersivePolicyControl.removeToken(prop, "com.a", FULL))
    }
// ---- mergePolicyControl / parsePolicyControl：防止陈旧快照覆盖外部写入 ----

    @Test
    fun mergePolicyControl_preservesUnknownSegments() {
        // 外部（Immersive.kt 的 settings put）写入了本类不认识的段，写回时必须保留
        val merged = ImmersivePolicyControl.mergePolicyControl(
            "immersive.recents=com.a",
            "$STATUS=com.s",
            "$NAV=com.n",
            ""
        )
        assertTrue(merged.contains("immersive.recents=com.a"))
        assertTrue(merged.contains("$STATUS=com.s"))
        assertTrue(merged.contains("$NAV=com.n"))
        assertFalse(merged.contains(FULL))
    }

    @Test
    fun mergePolicyControl_replacesManagedSegments() {
        val merged = ImmersivePolicyControl.mergePolicyControl(
            "$FULL=com.old:$STATUS=com.old",
            "$STATUS=com.new",
            "",
            ""
        )
        // 空串表示本类不再管 full，因此旧的 full 段应被丢弃
        assertFalse(merged.contains("com.old"))
        assertEquals("$STATUS=com.new", merged)
    }

    @Test
    fun mergePolicyControl_emptyCurrentKeepsOnlyManaged() {
        assertEquals(
            "$STATUS=com.s:$NAV=com.n:$FULL=com.f",
            ImmersivePolicyControl.mergePolicyControl("", "$STATUS=com.s", "$NAV=com.n", "$FULL=com.f")
        )
    }

    @Test
    fun mergePolicyControl_allEmptyYieldsEmpty() {
        assertEquals("", ImmersivePolicyControl.mergePolicyControl("", "", "", ""))
    }

    @Test
    fun parsePolicyControl_roundTripsMergeResult() {
        val merged = ImmersivePolicyControl.mergePolicyControl(
            "immersive.recents=com.a",
            "$STATUS=com.s",
            "$NAV=com.n",
            "$FULL=com.f"
        )
        val (status, nav, full) = ImmersivePolicyControl.parsePolicyControl(merged)
        assertEquals("$STATUS=com.s", status)
        assertEquals("$NAV=com.n", nav)
        assertEquals("$FULL=com.f", full)
    }

    @Test
    fun parsePolicyControl_missingSegmentsAreEmpty() {
        val (status, nav, full) = ImmersivePolicyControl.parsePolicyControl("$NAV=com.n")
        assertEquals("", status)
        assertEquals("$NAV=com.n", nav)
        assertEquals("", full)
    }
}
