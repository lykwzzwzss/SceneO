package com.omarea.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.AbsListView
import android.widget.ListView

class HomeProcessListView(context: Context, attrs: AttributeSet) : ListView(context, attrs) {
    private val density = resources.displayMetrics.density
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GRAY }
    private var touchInProgress = false
    private var scrollState = OnScrollListener.SCROLL_STATE_IDLE
    private var flingUntil = 0L
    private var lastOffset = 0
    private var fadeAt = 0L
    private val startFade = Runnable { invalidate() }

    init {
        setOnScrollListener(object : OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, scrollState: Int) {
                this@HomeProcessListView.scrollState = scrollState
                if (scrollState == OnScrollListener.SCROLL_STATE_IDLE) flingUntil = 0
            }

            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                val offset = computeVerticalScrollOffset()
                if (offset != lastOffset) {
                    lastOffset = offset
                    val userScrolling = touchInProgress && scrollState == OnScrollListener.SCROLL_STATE_TOUCH_SCROLL
                    val userFling = scrollState == OnScrollListener.SCROLL_STATE_FLING &&
                        SystemClock.uptimeMillis() < flingUntil
                    if (userScrolling || userFling) showThumb()
                }
            }
        })
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchInProgress = true
                flingUntil = 0
            }
            MotionEvent.ACTION_UP -> {
                if (touchInProgress && scrollState == OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) {
                    flingUntil = SystemClock.uptimeMillis() + 2_000
                }
                touchInProgress = false
            }
            MotionEvent.ACTION_CANCEL -> {
                touchInProgress = false
                flingUntil = 0
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun showThumb() {
        fadeAt = SystemClock.uptimeMillis() + 450
        removeCallbacks(startFade)
        postDelayed(startFade, 450)
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(startFade)
        fadeAt = 0
        flingUntil = 0
        touchInProgress = false
        scrollState = OnScrollListener.SCROLL_STATE_IDLE
        super.onDetachedFromWindow()
    }

    override fun onDrawForeground(canvas: Canvas) {
        super.onDrawForeground(canvas)
        if (fadeAt == 0L) return
        val now = SystemClock.uptimeMillis()
        val fadeElapsed = (now - fadeAt).coerceAtLeast(0)
        if (fadeElapsed >= 180) {
            fadeAt = 0
            return
        }
        val extent = computeVerticalScrollExtent()
        val range = computeVerticalScrollRange()
        val inset = 3 * density
        val track = height - paddingTop - paddingBottom - 2 * inset
        if (extent <= 0 || range <= extent || track <= 0) return
        val thumbHeight = (track * extent / range).coerceIn(minOf(track, 24 * density), track)
        val fraction = (computeVerticalScrollOffset().toFloat() / (range - extent)).coerceIn(0f, 1f)
        val top = paddingTop + inset + (track - thumbHeight) * fraction
        val thumbWidth = 3 * density
        val left = if (layoutDirection == LAYOUT_DIRECTION_RTL) {
            paddingLeft + inset
        } else {
            width - paddingRight - inset - thumbWidth
        }
        thumbPaint.alpha = (150 * (1f - fadeElapsed / 180f)).toInt()
        val radius = thumbWidth / 2
        canvas.drawRoundRect(left, top, left + thumbWidth, top + thumbHeight, radius, radius, thumbPaint)
        if (now >= fadeAt) postInvalidateOnAnimation()
    }
}
