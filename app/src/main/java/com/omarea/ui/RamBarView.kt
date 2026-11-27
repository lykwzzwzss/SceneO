package com.omarea.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.omarea.vtools.R


class RamBarView : View {
    private var ratio = 0f
    private var secondaryRatio = 0f
    private var customPrimaryColor: Int? = null
    private var secondaryColor = 0xFF00BFA5.toInt()
    private val clipPath = Path()
    private val pillRect = RectF()

    //圆的直径
    private var mRadius = 300f

    //圆的粗细
    private var mStrokeWidth = 40f

    //文字大小
    private var textSize = 20

    //-------------画笔相关-------------
    //圆环的画笔
    private var cyclePaint: Paint? = null

    // private int[] mColor = new int[]{0xFFF06292, 0xFF9575CD, 0xFFE57373, 0xFF4FC3F7, 0xFFFFF176, 0xFF81C784};

    //-------------View相关-------------
    //View自身的宽和高
    private var mHeight: Int = 0
    private var mWidth: Int = 0
    private var accentColor = 0x22888888

    private fun getColorAccent() {
        val defaultColor = -0x1000000
        val attrsArray = intArrayOf(android.R.attr.colorAccent)
        val typedArray = context.obtainStyledAttributes(attrsArray)
        accentColor = typedArray.getColor(0, defaultColor)
        typedArray.recycle()
    }

    constructor(context: Context) : super(context) {
        getColorAccent()
    }

    constructor(context: Context, attrs: AttributeSet) : super(context, attrs) {
        @SuppressLint("CustomViewStyleable") val array = context.obtainStyledAttributes(attrs, R.styleable.RamInfo)
        val total = array.getInteger(R.styleable.RamInfo_total, 1)
        val fee = array.getInteger(R.styleable.RamInfo_free, 1)
        val feeRatio = (fee * 100f / total)
        ratio = 100f - feeRatio
        //strPercent = new int[]{100 - feeRatio, feeRatio};
        array.recycle()
        getColorAccent()
    }

    constructor(context: Context, attrs: AttributeSet, defStyleAttr: Int) : super(context, attrs, defStyleAttr) {
        @SuppressLint("CustomViewStyleable") val array = context.obtainStyledAttributes(attrs, R.styleable.RamInfo)
        val total = array.getInteger(R.styleable.RamInfo_total, 1)
        val fee = array.getInteger(R.styleable.RamInfo_free, 1)
        val feeRatio = (fee * 100f / total)
        ratio = feeRatio
        //strPercent = new int[]{100 - feeRatio, feeRatio};
        array.recycle()
        getColorAccent()
    }

    /**
     * dp转换成px
     */
    private fun dp2px(context: Context, dpValue: Float): Int {
        val scale = context.resources.displayMetrics.density
        return (dpValue * scale + 0.5f).toInt()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        mWidth = w
        mHeight = h
        val mStrokeWidth = dp2px(context, 8f)
        this.mStrokeWidth = mStrokeWidth.toFloat()
        this.textSize = dp2px(context, 18f)
        if (w > h) {
            this.mRadius = (h * 0.9 - mStrokeWidth).toInt().toFloat()
        } else {
            this.mRadius = (w * 0.9 - mStrokeWidth).toInt().toFloat()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        //移动画布到圆环的左上角
        canvas.translate(0f, 0f)
        //初始化画笔
        initPaint()
        //画横线
        drawLine(canvas)
    }

    fun setBarColor(color: Int) {
        customPrimaryColor = color
        invalidate()
    }

    fun setData(total: Float, fee: Float, secondaryUsed: Float = 0f, zramColor: Int = 0xFF00BFA5.toInt()) {
        secondaryColor = zramColor
        if (total <= 0f) {
            ratio = 0f
            secondaryRatio = 0f
        } else {
            val used = (total - fee).coerceIn(0f, total)
            ratio = (used * 100f / total).coerceIn(0f, 100f)
            val rawSecondaryRatio = (secondaryUsed.coerceIn(0f, used) * 100f / total)
            secondaryRatio = if (rawSecondaryRatio > 0f) {
                (rawSecondaryRatio * 1.8f).coerceAtLeast(6f).coerceAtMost(ratio)
            } else {
                0f
            }
        }
        invalidate()
    }

    /**
     * 初始化画笔
     */
    private fun initPaint() {
        cyclePaint = Paint().apply {
            isAntiAlias = true
            style = Paint.Style.FILL

            strokeWidth = mHeight.toFloat()
        }
    }

    private fun drawLine(canvas: Canvas) {
        val paint = cyclePaint ?: return
        val w = mWidth.toFloat()
        val h = mHeight.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h / 2f
        pillRect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(pillRect, radius, radius, Path.Direction.CW)

        canvas.save()
        canvas.clipPath(clipPath)

        paint.color = 0x22888888
        canvas.drawRect(0f, 0f, w, h, paint)

        val totalUsedW = w * (ratio / 100f)
        if (totalUsedW > 0f) {
            if (secondaryRatio > 0f) {
                paint.color = secondaryColor
                canvas.drawRoundRect(0f, 0f, totalUsedW, h, radius, radius, paint)
            }

            val primaryRatio = (ratio - secondaryRatio).coerceAtLeast(0f)
            val primaryW = w * (primaryRatio / 100f)
            if (primaryW > 0f) {
                paint.color = customPrimaryColor ?: when {
                    ratio > 89f -> resources.getColor(R.color.color_load_veryhight)
                    ratio > 80f -> resources.getColor(R.color.color_load_hight)
                    else -> accentColor
                }
                canvas.drawRoundRect(0f, 0f, primaryW, h, radius, radius, paint)
            }
        }
        canvas.restore()
    }
}