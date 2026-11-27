package com.omarea.scene_mode

import android.accessibilityservice.AccessibilityService
import android.content.pm.ApplicationInfo
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

internal class AutoClickInstall : AutoClickBase() {
    private var windowId = -1
    private var installerPackage: String? = null
    private var clickedText: String? = null
    private val installerPackages = setOf(
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.miui.packageinstaller"
    )
    private val installerActivities = setOf(
        "com.android.packageinstaller.PackageInstallerActivity",
        "com.android.packageinstaller.InstallStart",
        "com.google.android.packageinstaller.PackageInstallerActivity",
        "com.miui.packageinstaller.PackageInstallerActivity"
    )

    fun reset() {
        windowId = -1
        installerPackage = null
        clickedText = null
    }

    fun handle(service: AccessibilityService, event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            val activity = event.className?.toString()
            val sameWindow = pkg == installerPackage && windowId == event.windowId
            if (!sameWindow) reset()
            if (pkg == null || pkg !in installerPackages ||
                activity == null || activity !in installerActivities) return
            val flags = try {
                service.packageManager.getApplicationInfo(pkg, 0).flags
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
                return
            }
            if (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) return
            windowId = event.windowId
            installerPackage = pkg
        } else if (event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED && event.windowId == windowId &&
                event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) reset()
            return
        }

        val pkg = installerPackage ?: return
        if (event.packageName?.toString() != pkg || event.windowId != windowId) return
        val root = service.rootInActiveWindow ?: return
        if (root.windowId != windowId || root.packageName?.toString() != pkg) return

        // The service cannot verify who initiated an external install. Leave confirmation to the user.
        val next = root.findAccessibilityNodeInfosByViewId("$pkg:id/ok_button")
            ?.firstOrNull { node ->
                node.isVisibleToUser && node.isEnabled &&
                    node.className?.toString() == "android.widget.Button" &&
                    node.text?.toString()?.trim()?.let(nextLabels::contains) == true
            } ?: return
        val label = next.text?.toString()?.trim() ?: return
        if (label != clickedText && clickNode(next)) clickedText = label
    }

    private val nextLabels = setOf("下一步", "Next")
}
