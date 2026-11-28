package com.omarea.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Discrete tick slider with smooth thumb animation and haptic feedback per tick.
 */
class TickSlider @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface OnSelectListener {
        fun onSelect(index: Int)
    }

    private var options: List<String> = emptyList()
    private var selectedIndex = 0
    private var thumbPos = 0f
    private var animator: ValueAnimator? = null
    private var listener: OnSelectListener? = null
    var showLabels: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }
    var onPreviewListener: ((Int) -> Unit)? = null
    private var accentColor: Int = 0xFF0091D5.toInt()
    private var textColorPrimary: Int = 0xFF333333.toInt()
    private var textColorSecondary: Int = 0xFF888888.toInt()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    init {
        val tv = TypedValue()
        if (context.theme.resolveAttribute(android.R.attr.colorAccent, tv, true)) {
            accentColor = tv.data
        }
        if (context.theme.resolveAttribute(android.R.attr.textColorPrimary, tv, true)) {
            textColorPrimary = tv.data
        }
        if (context.theme.resolveAttribute(android.R.attr.textColorSecondary, tv, true)) {
            textColorSecondary = tv.data
        }
        labelPaint.textSize = dp(11f)
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    fun setOptions(items: List<String>) {
        options = items
        if (selectedIndex >= options.size) {
            selectedIndex = (options.size - 1).coerceAtLeast(0)
        }
        thumbPos = selectedIndex.toFloat()
        invalidate()
    }

    fun setSelectedIndex(index: Int, animate: Boolean = false) {
        if (options.isEmpty()) return
        val clamped = index.coerceIn(0, options.size - 1)
        selectedIndex = clamped
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            animator?.cancel()
            thumbPos = clamped.toFloat()
            invalidate()
        } else {
            animateThumbTo(clamped.toFloat())
        }
    }

    fun setOnSelectListener(l: OnSelectListener?) {
        listener = l
    }

    private fun animateThumbTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(thumbPos, target).apply {
            duration = 130L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                thumbPos = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = dp(if (showLabels) 46f else 28f).roundToInt()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = options.size
        if (count == 0) return

        val outerPad = dp(10f)
        val thumbR = dp(8f)
        val trackH = dp(8f)
        val trackLeft = outerPad
        val trackRight = width - outerPad
        val tickLeft = trackLeft + thumbR
        val tickRight = trackRight - thumbR
        val tickSpan = (tickRight - tickLeft).coerceAtLeast(1f)
        val trackY = if (showLabels) dp(14f) else height / 2f

        trackPaint.color = 0x22888888
        canvas.drawRoundRect(
            trackLeft, trackY - trackH / 2f,
            trackRight, trackY + trackH / 2f,
            trackH / 2f, trackH / 2f,
            trackPaint
        )

        val step = if (count > 1) tickSpan / (count - 1) else 0f
        val thumbX = if (count > 1) tickLeft + thumbPos * step else (tickLeft + tickRight) / 2f
        val activeRight = (thumbX + thumbR).coerceIn(trackLeft + trackH, trackRight)
        activePaint.color = accentColor
        canvas.drawRoundRect(
            trackLeft, trackY - trackH / 2f,
            activeRight, trackY + trackH / 2f,
            trackH / 2f, trackH / 2f,
            activePaint
        )

        for (i in 0 until count) {
            val cx = if (count > 1) tickLeft + i * step else (tickLeft + tickRight) / 2f
            tickPaint.color = if (i <= thumbPos + 0.1f) 0xFFFFFFFF.toInt() else 0x66888888
            canvas.drawCircle(cx, trackY, dp(2f), tickPaint)

            if (showLabels) {
                labelPaint.color = if (i == selectedIndex) accentColor else textColorSecondary
                labelPaint.isFakeBoldText = (i == selectedIndex)
                canvas.drawText(options[i], cx, dp(38f), labelPaint)
            }
        }

        thumbPaint.color = accentColor
        canvas.drawCircle(thumbX, trackY, thumbR, thumbPaint)
        thumbPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(thumbX, trackY, dp(3.5f), thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val count = options.size
        if (count <= 0) return false
        val tickPad = dp(18f)
        val trackWidth = (width - tickPad * 2f).coerceAtLeast(1f)
        val ratio = ((event.x - tickPad) / trackWidth).coerceIn(0f, 1f)
        val snapped = if (count > 1) (ratio * (count - 1)).roundToInt() else 0

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                if (snapped != selectedIndex) {
                    selectedIndex = snapped
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onPreviewListener?.invoke(snapped)
                    animateThumbTo(snapped.toFloat())
                } else if (abs(thumbPos - snapped) > 0.01f) {
                    animateThumbTo(snapped.toFloat())
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (snapped != selectedIndex) {
                    selectedIndex = snapped
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onPreviewListener?.invoke(snapped)
                    animateThumbTo(snapped.toFloat())
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    listener?.onSelect(selectedIndex)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
