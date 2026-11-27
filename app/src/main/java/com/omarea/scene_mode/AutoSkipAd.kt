package com.omarea.scene_mode

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.omarea.Scene
import com.omarea.store.AutoSkipConfigStore
import com.omarea.store.SpfConfig

internal class AutoSkipAd(private val service: AccessibilityService) : AutoClickBase() {
    private class Target(val pkg: String, val windowId: Int, val activity: String, val openedAt: Long) {
        var clicked = false
        var gesturePending = false
    }

    private val prefs = service.getSharedPreferences(SpfConfig.GLOBAL_SPF, Context.MODE_PRIVATE)
    private val blacklist = service.getSharedPreferences(SpfConfig.AUTO_SKIP_BLACKLIST, Context.MODE_PRIVATE)
    private val excludedPackages = setOf(
        "android", "com.android.systemui", "com.miui.home", "com.tencent.mobileqq",
        "com.tencent.mm", "com.omarea.vtools", "com.omarea.gesture", "com.android.settings"
    )
    private val handler = Handler(Looper.getMainLooper())
    private var target: Target? = null
    private var width = 0
    private var height = 0
    private var scheduled = false
    private val scan = Runnable {
        scheduled = false
        target?.let { scanWindow(it) }
    }
    private val skipLabel = Regex("^(?:[0-9]+\\s*[sS秒]?\\s*)?(?:点击)?跳过(?:广告)?(?:\\s*[0-9]+\\s*[sS秒]?)?$")

    fun reset() {
        handler.removeCallbacks(scan)
        scheduled = false
        target = null
    }

    fun onEvent(event: AccessibilityEvent, displayWidth: Int, displayHeight: Int, ignored: Boolean) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (target?.windowId == event.windowId &&
                event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) reset()
            return
        }

        val pkg = event.packageName?.toString()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val activity = event.className?.toString()
            val previous = target
            if (previous == null || previous.pkg != pkg || previous.windowId != event.windowId ||
                (activity != null && activity != previous.activity && belongsToActivity(pkg, activity))) {
                reset()
                if (ignored || pkg == null || activity == null || event.windowId < 0 ||
                    !belongsToActivity(pkg, activity) || isExcluded(pkg)) return
                target = Target(pkg, event.windowId, activity, event.eventTime)
            }
        } else if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            return
        }
        val current = target ?: return
        if (ignored || current.pkg != pkg || current.windowId != event.windowId ||
            current.clicked || current.gesturePending || scheduled ||
            SystemClock.uptimeMillis() - current.openedAt > 3000) return
        width = displayWidth
        height = displayHeight
        scheduled = handler.postDelayed(scan, 80)
    }

    private fun belongsToActivity(pkg: String?, activity: String): Boolean =
        pkg != null && activity.startsWith("$pkg.")

    private fun isExcluded(pkg: String): Boolean =
        pkg in excludedPackages || blacklist.getBoolean(pkg, false)

    private fun scanWindow(current: Target) {
        if (!prefs.getBoolean(SpfConfig.GLOBAL_SPF_SKIP_AD, false) || isExcluded(current.pkg) ||
            current.clicked || current.gesturePending ||
            SystemClock.uptimeMillis() - current.openedAt > 3000) return
        val root = service.rootInActiveWindow ?: return
        if (root.windowId != current.windowId || root.packageName?.toString() != current.pkg) return
        try {
            if (prefs.getBoolean(SpfConfig.GLOBAL_SPF_SKIP_AD_PRECISE, false)) {
                val id = AutoSkipConfigStore.getCachedViewId(current.activity)
                if (id != null && id.startsWith("${current.pkg}:id/")) {
                    val node = root.findAccessibilityNodeInfosByViewId(id)?.singleOrNull()
                    if (node != null && clickCandidate(current, node, allowGesture = false)) return
                }
            }
            val matches = root.findAccessibilityNodeInfosByText("跳过") ?: return
            for (node in matches) {
                val label = node.text?.toString()?.trim() ?: continue
                if (!skipLabel.matches(label) || !validNode(current, node) || !isInCorner(node)) continue
                val className = node.className?.toString().orEmpty()
                if (className != "android.widget.TextView" && !className.endsWith("Button")) continue
                if (clickCandidate(current, node, allowGesture = false)) return
                val parent = node.parent
                if (parent != null && isInCorner(parent) &&
                    clickCandidate(current, parent, allowGesture = false)) return
                if (clickCandidate(current, node, allowGesture = true)) return
            }
        } catch (ex: RuntimeException) {
            android.util.Log.w("SceneAutoSkip", "Unable to inspect the current window", ex)
        }
    }

    private fun validNode(current: Target, node: AccessibilityNodeInfo): Boolean =
        node.windowId == current.windowId && node.packageName?.toString() == current.pkg &&
            node.isEnabled && node.isVisibleToUser && !node.isEditable

    private fun isInCorner(node: AccessibilityNodeInfo): Boolean {
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty || !Rect(0, 0, width, height).contains(r)) return false
        val side = minOf(width, height)
        return minOf(r.top, height - r.bottom) <= side * 0.28f &&
            minOf(r.left, width - r.right) <= side * 0.30f &&
            r.width() <= side * 0.40f && r.height() <= side * 0.20f
    }

    private fun clickCandidate(current: Target, node: AccessibilityNodeInfo, allowGesture: Boolean): Boolean {
        if (!validNode(current, node)) return false
        if (!allowGesture) {
            if (!clickNode(node)) return false
            markClicked(current)
            return true
        }
        current.gesturePending = true
        val sent = try {
            tryTouchNodeRect(node, service, width, height) { success ->
                current.gesturePending = false
                if (success && target === current) markClicked(current)
            }
        } catch (ex: RuntimeException) {
            current.gesturePending = false
            throw ex
        }
        if (!sent) current.gesturePending = false
        return sent
    }

    private fun markClicked(current: Target) {
        current.clicked = true
        Scene.toast("Scene 已点击跳过", Toast.LENGTH_SHORT)
    }
}
