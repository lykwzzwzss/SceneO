package com.omarea.ui

import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.LinearLayout
import android.widget.ScrollView
import com.omarea.vtools.R
import kotlin.math.roundToInt

/** Fits the overview by reducing vertical whitespace before relying on scrolling. */
internal class OverviewSpacing(private val scroll: ScrollView) {
    private class Gap(
        val normal: Int,
        val comfortable: Int,
        val minimum: Int,
        val repetitions: () -> Int,
        val apply: (Int) -> Unit
    ) {
        var current = normal
    }

    private val content = scroll.findViewById<LinearLayout>(R.id.home_mainview)
    private val resourceCards = content.findViewById<LinearLayout>(R.id.home_resource_cards)
    private val memory = content.findViewById<View>(R.id.home_memory)
    private val gpu = content.findViewById<View>(R.id.home_gpu_card)
    private val cpu = content.findViewById<View>(R.id.home_cpu_section)
    private val cpuSummary = content.findViewById<View>(R.id.home_cpu_summary)
    private val cpuDivider = content.findViewById<View>(R.id.home_cpu_divider)
    private val cores = content.findViewById<View>(R.id.cpu_core_list)
    private val footer = content.findViewById<View>(R.id.home_footer)
    private val density = content.resources.displayMetrics.density
    private val gaps = listOf(
        gap(4, 3, 2, { (resourceRows() + 2) * 2 }) { inset ->
            setVerticalMargins(memory, inset, inset)
            setVerticalMargins(gpu, inset, inset)
            setVerticalMargins(cpu, inset, inset)
            setVerticalPadding(footer, inset)
        },
        gap(10, 8, 6, { resourceRows() * 2 }) { inset ->
            setVerticalPadding(memory, inset)
            setVerticalPadding(gpu, inset)
        },
        gap(10, 7, 5, { 2 }) { setVerticalPadding(cpuSummary, it) },
        gap(8, 5, 3, { 1 }) { setVerticalMargins(cpuDivider, 0, it) },
        gap(4, 3, 2, { 2 }) { setVerticalMargins(cores, it, it) },
        gap(4, 3, 2, { 2 }) { setVerticalPadding(cpu, it) }
    )
    private val update = Runnable { fit() }

    init {
        val onSizeChanged = View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                scroll.removeCallbacks(update)
                scroll.post(update)
            }
        }
        scroll.addOnLayoutChangeListener(onSizeChanged)
        content.addOnLayoutChangeListener(onSizeChanged)
    }

    private fun fit() {
        val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
        if (!scroll.isAttachedToWindow || viewport <= 0 || content.height <= 0) return
        // Add back the pixels we removed on the last layout pass to get the natural height.
        val naturalHeight = content.height + gaps.sumOf { (it.normal - it.current) * it.repetitions() }
        val comfortableBudget = gaps.sumOf { (it.normal - it.comfortable) * it.repetitions() }
        val additionalBudget = gaps.sumOf { (it.comfortable - it.minimum) * it.repetitions() }
        val shortage = (naturalHeight - viewport).coerceIn(0, comfortableBudget + additionalBudget)
        val comfortableRatio = (shortage.toDouble() / comfortableBudget).coerceIn(0.0, 1.0)
        val additionalRatio = ((shortage - comfortableBudget).toDouble() / additionalBudget).coerceIn(0.0, 1.0)
        val ideal = gaps.map {
            (it.normal - it.comfortable) * comfortableRatio +
                (it.comfortable - it.minimum) * additionalRatio
        }
        val reductions = IntArray(gaps.size) { ideal[it].toInt() }
        var remainder = shortage - gaps.indices.sumOf { reductions[it] * gaps[it].repetitions() }
        // Hand indivisible pixels to the gaps closest to being rounded up.
        for (index in gaps.indices.sortedByDescending { ideal[it] - reductions[it] }) {
            if (remainder <= 0) break
            if (ideal[index] <= reductions[index]) continue
            reductions[index]++
            remainder -= gaps[index].repetitions()
        }

        for ((index, gap) in gaps.withIndex()) {
            val target = gap.normal - reductions[index]
            if (gap.current != target) {
                gap.current = target
                gap.apply(target)
            }
        }
    }

    private fun resourceRows() = if (resourceCards.orientation == LinearLayout.HORIZONTAL) 1 else 2

    private fun gap(normal: Int, comfortable: Int, minimum: Int, repetitions: () -> Int, apply: (Int) -> Unit) =
        Gap(dp(normal), dp(comfortable), dp(minimum), repetitions, apply)

    private fun dp(value: Int) = (value * density).roundToInt()

    private fun setVerticalPadding(view: View, inset: Int) {
        if (view.paddingTop != inset || view.paddingBottom != inset) {
            view.setPaddingRelative(view.paddingStart, inset, view.paddingEnd, inset)
        }
    }

    private fun setVerticalMargins(view: View, top: Int, bottom: Int) {
        val params = view.layoutParams as MarginLayoutParams
        if (params.topMargin != top || params.bottomMargin != bottom) {
            params.topMargin = top
            params.bottomMargin = bottom
            view.layoutParams = params
        }
    }
}
