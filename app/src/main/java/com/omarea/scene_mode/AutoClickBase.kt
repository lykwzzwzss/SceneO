package com.omarea.scene_mode

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo

internal open class AutoClickBase {
    fun clickNode(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && node.isVisibleToUser &&
            node.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK) &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)

    fun tryTouchNodeRect(
        node: AccessibilityNodeInfo,
        service: AccessibilityService,
        width: Int,
        height: Int,
        completed: (Boolean) -> Unit
    ): Boolean {
        if (!node.isEnabled || !node.isVisibleToUser || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val window = service.windows.firstOrNull {
            it.id == node.windowId && it.isActive && it.isFocused && it.displayId == 0
        } ?: return false
        val bounds = Rect().also { window.getBoundsInScreen(it) }
        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (rect.isEmpty || !bounds.contains(rect) || !Rect(0, 0, width, height).contains(rect)) return false
        val path = Path().apply { moveTo(rect.exactCenterX(), rect.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 20))
            .build()
        return service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) = completed(true)
            override fun onCancelled(gestureDescription: GestureDescription) = completed(false)
        }, null)
    }
}
