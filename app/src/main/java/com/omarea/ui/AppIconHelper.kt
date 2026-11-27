package com.omarea.ui

import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView

/**
 * Normalizes app icon sizing, single-pass corner rounding, and placeholder states
 * across app lists/grids without double-clipping or recycle flicker.
 */
object AppIconHelper {
    private const val CORNER_DP = 10f

    private fun dp(v: View, value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, v.resources.displayMetrics)

    private class IconOutline(private val radius: Float) : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
    }

    fun styleIconView(iv: ImageView?) {
        if (iv == null) return
        if (iv.outlineProvider !is IconOutline) {
            iv.outlineProvider = IconOutline(dp(iv, CORNER_DP))
            iv.clipToOutline = true
        }
    }

    fun bindPlusIcon(iv: ImageView?, icon: Drawable?) {
        if (iv == null) return
        styleIconView(iv)
        val pad = Math.round(dp(iv, 12f))
        iv.setPadding(pad, pad, pad, pad)
        iv.scaleType = ImageView.ScaleType.CENTER_INSIDE
        val bg = GradientDrawable().apply {
            setColor(0x18888888)
            cornerRadius = dp(iv, CORNER_DP)
        }
        iv.background = bg
        iv.setImageDrawable(icon)
    }

    fun clearForLoad(iv: ImageView?) {
        if (iv == null) return
        styleIconView(iv)
        iv.setPadding(0, 0, 0, 0)
        iv.background = null
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val placeholder = GradientDrawable().apply {
            setColor(0x12888888)
            cornerRadius = dp(iv, CORNER_DP)
        }
        iv.setImageDrawable(placeholder)
    }

    fun setIconDrawable(iv: ImageView?, drawable: Drawable?) {
        if (iv == null) return
        styleIconView(iv)
        iv.setPadding(0, 0, 0, 0)
        iv.background = null
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val resolved = drawable ?: iv.context.getDrawable(android.R.drawable.sym_def_app_icon)
        iv.setImageDrawable(resolved)
    }
}
