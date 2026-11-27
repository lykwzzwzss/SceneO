package com.omarea.scene_mode

import android.content.ContentResolver
import android.provider.Settings

/**
 * 沉浸式策略设置
 */
class ImmersivePolicyControl(private var contentResolver: ContentResolver) {
    companion object {
        const val NAV = "immersive.navigation"
        const val STATUS = "immersive.status"
        const val FULL = "immersive.full"

        /** 取出 "immersive.xxx=" 之后的包名 token 列表（纯函数，便于单元测试） */
        @JvmStatic
        fun tokensOf(prop: String): List<String> {
            if (prop.isEmpty()) {
                return emptyList()
            }
            return prop.substringAfter('=', "").split(",").filter { it.isNotEmpty() }
        }

        /**
         * 判断 prop 描述的策略是否对 packageName 生效。
         *
         * 修复点：原实现用 `prop.contains(packageName)` 裸子串匹配，
         * com.foo 会误命中 com.foobar；且通配符判据硬编码成 STATUS，
         * 导致 isFullScreen() 对 immersive.full=apps 永远返回 false。
         */
        @JvmStatic
        fun isHide(prop: String, packageName: String, key: String): Boolean {
            if (prop.isEmpty()) {
                return false
            }
            val tokens = tokensOf(prop)
            return when {
                tokens.contains("-$packageName") -> false
                tokens.contains(packageName) -> true
                tokens.contains("*") -> true
                tokens.contains("apps") -> true
                else -> false
            }
        }

        /** 重建策略串，移除与 packageName 完全相等的 token（保留 immersive.xxx= 前缀） */
        @JvmStatic
        fun removeToken(prop: String, packageName: String, key: String): String {
            if (prop.isEmpty() || !prop.startsWith("$key=")) {
                return prop
            }
            val tokens = tokensOf(prop).filter { it != packageName }
            return if (tokens.isEmpty()) "" else "$key=" + tokens.joinToString(",")
        }

        /**
         * 把本类管理的三个 key 合并进系统当前值，**保留**其它来源写入的段落。
         *
         * @param current 系统当前的 policy_control 值
         * @param status / nav / full 本类持有的三段（空串表示本类不管这一段）
         */
        @JvmStatic
        fun mergePolicyControl(current: String, status: String, nav: String, full: String): String {
            val others = current.split(":").filter {
                it.isNotEmpty() && !it.startsWith(FULL) && !it.startsWith(NAV) && !it.startsWith(STATUS)
            }
            val managed = listOf(status, nav, full).filter { it.isNotEmpty() }
            return (others + managed).joinToString(":")
        }

        /** 从 policy_control 全串中解出三段，返回 Triple(status, nav, full) */
        @JvmStatic
        fun parsePolicyControl(value: String): Triple<String, String, String> {
            var status = ""
            var nav = ""
            var full = ""
            for (item in value.split(":")) {
                when {
                    item.startsWith(FULL) -> full = item
                    item.startsWith(NAV) -> nav = item
                    item.startsWith(STATUS) -> status = item
                }
            }
            return Triple(status, nav, full)
        }
    }

    var nav = ""
    var status = ""
    var full = ""

    init {
        val r = Settings.Global.getString(contentResolver, "policy_control")
        if (r != null) {
            val policyControl = r.split(":")
            for (item in policyControl) {
                if (item.startsWith("immersive.full")) {
                    full = item
                } else if (item.startsWith("immersive.navigation")) {
                    nav = item
                } else if (item.startsWith("immersive.status")) {
                    status = item
                }
            }
        }
    }

    fun isHideStatusOnly(packageName: String): Boolean {
        return isHide(status, packageName, STATUS)
    }

    fun isHideNavbarOnly(packageName: String): Boolean {
        return isHide(nav, packageName, NAV)
    }

    fun isFullScreen(packageName: String): Boolean {
        return isHide(full, packageName, FULL)
    }

    fun hideNavBar(packageName: String): Boolean {
        if (isHideNavbarOnly(packageName) || isFullScreen(packageName)) {
            return true
        } else {
            if (nav.isEmpty()) {
                nav = "$NAV=$packageName"
            } else {
                nav = "$nav,$packageName"
            }
            return saveChange()
        }
    }

    fun showNavBar(packageName: String): Boolean {
        if (!isHideNavbarOnly(packageName) && !isFullScreen(packageName)) {
            return true
        } else if (isFullScreen(packageName)) {
            showAll(packageName)
            hideStatusBar(packageName)
        }
        val navTokens = tokensOf(nav)
        if (navTokens.contains("*") || navTokens.contains("apps")) {
            nav = "$nav,-$packageName"
        } else {
            nav = removeToken(nav, packageName, NAV)
        }
        return saveChange()
    }

    fun hideStatusBar(packageName: String): Boolean {
        if (isHideStatusOnly(packageName) || isFullScreen(packageName)) {
            return true
        } else {
            if (status.isEmpty()) {
                status = "$STATUS=$packageName"
            } else {
                status = "$status,$packageName"
            }
            return saveChange()
        }
    }

    fun showStatusBar(packageName: String): Boolean {
        if (!isHideStatusOnly(packageName) && !isFullScreen(packageName)) {
            return true
        } else if (isFullScreen(packageName)) {
            showAll(packageName)
            hideNavBar(packageName)
        }
        val statusTokens = tokensOf(status)
        if (statusTokens.contains("*") || statusTokens.contains("apps")) {
            status = "$status,-$packageName"
        } else {
            status = removeToken(status, packageName, STATUS)
        }
        return saveChange()
    }

    fun hideAll(packageName: String): Boolean {
        if (isFullScreen(packageName)) {
            return true
        } else {
            showStatusBar(packageName)
            showNavBar(packageName)
        }
        if (full.isEmpty()) {
            full = "$FULL=$packageName"
        } else {
            full = "$full,$packageName"
        }
        return saveChange()
    }

    fun showAll(packageName: String): Boolean {
        if (!isFullScreen(packageName)) {
            return true
        }
        val fullTokens = tokensOf(full)
        if (fullTokens.contains("*") || fullTokens.contains("apps")) {
            full = "$full,-$packageName"
        } else {
            // 只移除精确的包名 token，避免误伤同前缀的其他包
            full = removeToken(full, packageName, FULL)
        }
        return saveChange()
    }

    /**
     * 与当前系统实际值合并后再写回。
     *
     * 修复点：原先 saveChange() 直接把自己 init 时读到的快照拼回去。
     * 而 Immersive.kt 会通过 `settings put global policy_control ...` 直接改写这个值，
     * 两边不同步时，这里的写回会用陈旧快照覆盖掉对方的修改，导致沉浸式设置被"吃掉"。
     * 现在先重新读取系统值，仅覆盖本类管理的三个 key，其余段原样保留。
     */
    private fun mergeWithCurrent(): String {
        val current = Settings.Global.getString(contentResolver, "policy_control") ?: ""
        return mergePolicyControl(current, status, nav, full)
    }

    fun saveChange(): Boolean {
        // 原先这里先用 StringBuilder 拼一遍，但拼接结果从未被使用
        //（真正的写回值来自 mergeWithCurrent()），整段已删除。
        val merged = mergeWithCurrent()
        // 写回成功后，用系统实际生效的值刷新本地快照，供后续判断使用
        if (Settings.Global.putString(contentResolver, "policy_control", merged)) {
            reloadFromSystem()
            return true
        }
        return false
    }

    /** 重新从系统读取三个受管 key，刷新本地快照 */
    private fun reloadFromSystem() {
        val parsed = parsePolicyControl(Settings.Global.getString(contentResolver, "policy_control") ?: "")
        status = parsed.first
        nav = parsed.second
        full = parsed.third
    }
}
