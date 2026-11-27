package com.omarea.common.ui

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.util.TypedValue
import android.view.RoundedCorner
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Shared UI helpers for status bar appearance sync and bottom rounded-corner inset adaptation.
 */
object UiHelper {
    @JvmStatic
    fun syncStatusBarAppearance(activity: Activity?) {
        val window = activity?.window ?: return
        val night = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !night
    }

    @JvmStatic
    @JvmOverloads
    fun applyBottomRoundedCornerPadding(
        view: View?,
        extraBreathDp: Int = 8,
        clipToPaddingFalse: Boolean = true
    ) {
        if (view == null) return
        if (clipToPaddingFalse && view is ViewGroup) {
            view.clipToPadding = false
        }
        val baseLeft = view.paddingLeft
        val baseTop = view.paddingTop
        val baseRight = view.paddingRight
        val baseBottom = view.paddingBottom
        val extraPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            extraBreathDp.toFloat(),
            view.resources.displayMetrics
        ).roundToInt()

        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            var cornerBottom = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val rootInsets = v.rootWindowInsets
                if (rootInsets != null) {
                    val bl = rootInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0
                    val br = rootInsets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0
                    cornerBottom = (max(bl, br) * 0.35f).roundToInt()
                }
            }
            val bottom = if (imeVisible) {
                baseBottom
            } else {
                baseBottom + max(navInsets.bottom, cornerBottom) + extraPx
            }
            v.setPadding(baseLeft, baseTop, baseRight, bottom)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }
}
