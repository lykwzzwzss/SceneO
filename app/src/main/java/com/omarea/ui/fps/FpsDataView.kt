package com.omarea.ui.fps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.omarea.store.FpsWatchStore
import com.omarea.vtools.R

class FpsDataView : View {
    private lateinit var storage: FpsWatchStore
    enum class DIMENSION {
        TEMPERATURE, // 温度
        LOAD, // 负载
        CAPACITY, // 电量
        POWER, // 功耗(W)
        FREQ, // 频率(MHz)
    }

    constructor(context: Context) : super(context) {
        init(null, 0)
    }

    constructor(context: Context, attrs: AttributeSet) : super(context, attrs) {
        init(attrs, 0)
    }

    constructor(context: Context, attrs: AttributeSet, defStyle: Int) : super(
        context,
        attrs,
        defStyle
    ) {
        init(attrs, defStyle)
    }

    private fun init(attrs: AttributeSet?, defStyle: Int) {
        invalidateTextPaintAndMeasurements()
        storage = FpsWatchStore(this.context)
    }

    override fun onDetachedFromWindow() {
        storage.close()
        super.onDetachedFromWindow()
    }

    private fun invalidateTextPaintAndMeasurements() {}


    fun getColorAccent(): Int {
        /*
        val typedValue = TypedValue()
        this.activity.theme.resolveAttribute(R.attr.colorAccent, typedValue, true)
        return typedValue.data
        */
        return resources.getColor(R.color.colorAccent)
    }

    /**
     * dp转换成px
     */
    private fun dp2px(context: Context, dpValue: Float): Int {
        val scale = context.resources.displayMetrics.density
        return (dpValue * scale + 0.5f).toInt()
    }

    private fun minutes2Str(minutes: Double): String {
        if (minutes >= 1140) {
            return "" + (minutes / 1140) + "d" + ((minutes % 1140) / 60) + "h"
        } else if (minutes > 60) {
            return "" + (minutes / 60) + "h" + (minutes % 60) + "m"
        } else if (minutes == 0.0) {
            return "0"
        } else if (minutes >= 1) {
            return "" + (minutes).toInt() + "m" + (minutes % 1 * 60).toInt().toString() + "s"
        } else {
            return (minutes * 60).toInt().toString() + "s"
        }
    }

    private val paint = Paint()
    private val dashPathEffect = DashPathEffect(floatArrayOf(4f, 8f), 0f)
    private var rightDimension = DIMENSION.values().first()
    private var sessionId:Long = 0L

    private var cachedFps: List<Float> = emptyList()
    private var cachedTemp: List<Float> = emptyList()
    private var cachedCpuLoad: List<Float> = emptyList()
    private var cachedGpuLoad: List<Float> = emptyList()
    private var cachedPowerMw: List<Float> = emptyList()
    private var cachedCpuFreq: List<Float> = emptyList()
    private var cachedGpuFreq: List<Float> = emptyList()
    private var cachedJanks: List<Int> = emptyList()
    private var cachedIdleMask: BooleanArray = BooleanArray(0)
    private var cachedMaxY: Int = 60
    private var touchIndex: Int = -1

    public fun setSessionId(sessionId: Long) {
        if (this.sessionId != sessionId) {
            this.sessionId = sessionId
            this.touchIndex = -1
            reloadCache(sessionId)
            invalidate()
        }
    }

    private fun reloadCache(sid: Long) {
        if (sid < 1) {
            cachedFps = emptyList()
            cachedIdleMask = BooleanArray(0)
            return
        }
        cachedFps = storage.sessionFpsData(sid)
        cachedTemp = storage.sessionTemperatureData(sid)
        cachedCpuLoad = storage.sessionCpuLoadData(sid)
        cachedGpuLoad = storage.sessionGpuLoadData(sid)
        cachedPowerMw = storage.sessionPowerData(sid)
        cachedCpuFreq = storage.sessionCpuFreqData(sid)
        cachedGpuFreq = storage.sessionGpuFreqData(sid)
        cachedJanks = storage.sessionJankData(sid)
        val storedIdle = storage.sessionIdleFlags(sid)
        cachedIdleMask = FpsIdleClassifier.classify(cachedFps, cachedCpuLoad, cachedGpuLoad, storedIdle)
        val maxVal = cachedFps.maxOrNull() ?: 60f
        val maxValInt = maxVal.toInt() + (if (maxVal % 1 == 0f) 1 else 0)
        cachedMaxY = when {
            maxValInt > 160 -> maxValInt
            maxValInt > 144 -> 160
            maxValInt > 120 -> 144
            maxValInt > 90 -> 120
            maxValInt > 60 -> 90
            else -> 60
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (cachedFps.isEmpty()) return super.onTouchEvent(event)
        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val usableWidth = (width - innerPadding * 2).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val fraction = ((event.x - innerPadding) / usableWidth).coerceIn(0f, 1f)
                val idx = (fraction * (cachedFps.size - 1)).toInt().coerceIn(0, cachedFps.size - 1)
                if (idx != touchIndex) {
                    touchIndex = idx
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (touchIndex != -1) {
                    touchIndex = -1
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    public fun getSessionId(): Long {
        return this.sessionId
    }

    public fun setRightDimension(rightDIMENSION: DIMENSION) {
        if (this.rightDimension != rightDIMENSION) {
            this.rightDimension = rightDIMENSION
            invalidate()
        }
    }

    public fun getRightDimension(): DIMENSION {
        return this.rightDimension
    }

    private fun drawLeft(canvas: Canvas) {
        val samples = if (cachedFps.isNotEmpty()) cachedFps else storage.sessionFpsData(this.sessionId)
        if (samples.isEmpty()) {
            return
        }

        paint.reset()
        val pointRadius = 4f
        paint.strokeWidth = 2f

        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f

        val minutes = samples.size / 60.0

        val maxValue = samples.maxOrNull()!!
        val maxValueInt = maxValue.toInt() + (if (maxValue % 1 == 0f) 1 else 0)
        val maxY = when {
            maxValueInt > 160 -> maxValueInt
            maxValueInt > 144 -> 160
            maxValueInt > 120 -> 144
            maxValueInt > 90 -> 120
            maxValueInt > 60 -> 90
            else -> 60
        }

        val ratioX = (this.width - innerPadding - innerPadding) * 1.0 / minutes // 横向比率
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / maxY).toFloat() // 纵向比率
        val startY = height - innerPadding

        val textSize = dpSize * 8.5f
        paint.textSize = textSize

        paint.textAlign = Paint.Align.CENTER

        val columns = 5
        val scaleX = (minutes / columns.toDouble())
        paint.strokeWidth = 1f
        paint.style = Paint.Style.FILL
        for (point in 0..columns) {
            val drawX = (point * scaleX * ratioX).toInt() + innerPadding
            paint.color = Color.parseColor("#888888")
            val text = minutes2Str(point * scaleX)
            canvas.drawText(
                    text,
                    drawX,
                    this.height - innerPadding + textSize + (dpSize * 2),
                    paint
            )
            paint.color = Color.parseColor("#40888888")
            canvas.drawLine(
                    drawX, paddingTop,
                    drawX, this.height - innerPadding, paint
            )
        }

        paint.strokeWidth = 2f
        paint.pathEffect = dashPathEffect
        paint.textAlign = Paint.Align.RIGHT
        val keyValue = when {
            maxValueInt > 160 -> arrayListOf(0, 30, 60, 90, 120, maxValueInt)
            maxValueInt > 144 -> arrayListOf(0, 30, 60, 90, 120, 160)
            maxValueInt > 120 -> arrayListOf(0, 30, 60, 90, 120, 144)
            maxValueInt > 90 -> arrayListOf(0, 30, 60, 90, 120)
            maxValueInt > 60 -> arrayListOf(0, 30, 60, 90)
            else -> arrayListOf(0, 20, 40, 60)
        }
        for (point in 0..maxY) {
            paint.color = Color.parseColor("#888888")
            if (keyValue.contains(point)) {
                if (point > 0) {
                    canvas.drawText(
                            point.toString(),
                            innerPadding - dpSize * 4,
                            paddingTop + ((maxY - point) * ratioY).toInt() + textSize / 2.2f,
                            paint
                    )
                }
                paint.strokeWidth = if (point == 0) pointRadius else 2f
                if (point == 0) {
                    paint.color = Color.parseColor("#888888")
                } else {
                    paint.color = Color.parseColor("#aa888888")
                }
                canvas.drawLine(
                        innerPadding,
                        paddingTop + ((maxY - point) * ratioY).toInt(),
                        (this.width - innerPadding),
                        paddingTop + ((maxY - point) * ratioY).toInt(),
                        paint
                )
            }
        }

        val idleMask = if (cachedIdleMask.size == samples.size) {
            cachedIdleMask
        } else {
            val cpuLoads = if (cachedCpuLoad.size == samples.size) cachedCpuLoad else storage.sessionCpuLoadData(this.sessionId)
            val gpuLoads = if (cachedGpuLoad.size == samples.size) cachedGpuLoad else storage.sessionGpuLoadData(this.sessionId)
            val storedIdleFlags = storage.sessionIdleFlags(this.sessionId)
            FpsIdleClassifier.classify(samples, cpuLoads, gpuLoads, storedIdleFlags)
        }

        // 静止时段背景浅灰底带
        paint.reset()
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#149E9E9E")
        var bandStart = -1
        for (i in samples.indices) {
            if (idleMask[i] && bandStart == -1) {
                bandStart = i
            } else if (!idleMask[i] && bandStart != -1) {
                val leftX = (bandStart / 60f * ratioX).toFloat() + innerPadding
                val rightX = (i / 60f * ratioX).toFloat() + innerPadding
                canvas.drawRect(leftX, paddingTop, rightX, startY, paint)
                bandStart = -1
            }
        }
        if (bandStart != -1) {
            val leftX = (bandStart / 60f * ratioX).toFloat() + innerPadding
            val rightX = ((samples.size / 60f) * ratioX).toFloat() + innerPadding
            canvas.drawRect(leftX, paddingTop, rightX, startY, paint)
        }

        paint.reset()
        val last = samples.last()
        val first = samples.first()
        val startX = innerPadding
        val endX = ((samples.size / 60f) * ratioX).toFloat() + innerPadding
        var lastX = startX
        var lastY = startY - (first * ratioY)

        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        val activeColor = getColorAccent()
        val idleColor = Color.parseColor("#789E9E9E")

        for (index in samples.indices) {
            val sample = samples[index]
            val currentX = (index / 60f * ratioX).toFloat() + innerPadding
            val currentY = startY - (sample * ratioY)
            val prevIdle = if (index > 0) idleMask[index - 1] else idleMask[0]
            val isIdleSeg = idleMask[index] || prevIdle

            if (isIdleSeg) {
                paint.color = idleColor
                paint.strokeWidth = 4f
                paint.pathEffect = dashPathEffect
            } else {
                paint.color = activeColor
                paint.strokeWidth = 6f
                paint.pathEffect = null
            }

            canvas.drawLine(
                    lastX,
                    lastY,
                    currentX,
                    currentY,
                    paint
            )
            lastX = currentX
            lastY = currentY
        }

        val lastIdle = idleMask.lastOrNull() == true
        paint.color = if (lastIdle) idleColor else activeColor
        paint.strokeWidth = if (lastIdle) 4f else 6f
        paint.pathEffect = if (lastIdle) dashPathEffect else null
        canvas.drawLine(
                lastX,
                lastY,
                endX,
                startY - (last * ratioY),
                paint
        )
    }

    private fun drawDimensionTemperature(canvas: Canvas) {
        val samples = storage.sessionTemperatureData(this.sessionId)
        if (samples.size < 1) {
            return
        }

        paint.reset()
        val pointRadius = 4f
        paint.strokeWidth = 2f

        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f

        val minutes = samples.size / 60.0

        val maxValue = samples.maxOrNull()!!
        val maxValueInt = maxValue.toInt() + (if (maxValue % 1 == 0f) 1 else 0)
        val maxY = when {
            maxValueInt > 60 -> maxValueInt
            maxValueInt > 50 -> 55
            maxValueInt > 45 -> 50
            else -> 45
        }

        val width = this.width
        val ratioX = (this.width - innerPadding - innerPadding) * 1.0 / minutes // 横向比率
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / maxY).toFloat() // 纵向比率
        val startY = height - innerPadding

        val textSize = dpSize * 8.5f
        paint.textSize = textSize

        paint.strokeWidth = 2f
        paint.pathEffect = dashPathEffect
        paint.textAlign = Paint.Align.LEFT
        val keyValue = arrayListOf(35, 40, 45, 50, 55, 60)
        paint.color = Color.parseColor("#4087d3ff")
        for (point in 0..maxY) {
            if (keyValue.contains(point)) {
                paint.color = Color.parseColor("#808080")
                if (point > 0) {
                    canvas.drawText(
                            if (point == maxY) { point.toString() } else point.toString(),
                            width - innerPadding + 8,
                            paddingTop + ((maxY - point) * ratioY).toInt() + textSize / 2.2f,
                            paint
                    )
                }
                if (point != maxY) {
                    paint.strokeWidth = if (point == 0) pointRadius else 2f
                    paint.color = Color.parseColor("#4087d3ff")
                    canvas.drawLine(
                            innerPadding,
                            paddingTop + ((maxY - point) * ratioY).toInt(),
                            (this.width - innerPadding),
                            paddingTop + ((maxY - point) * ratioY).toInt(),
                            paint
                    )
                }
            }
        }

        paint.reset()
        paint.color = getColorAccent()
        val last = samples.last()
        val first = samples.first()
        val startX = innerPadding
        val endX = ((samples.size / 60f) * ratioX).toFloat() + innerPadding
        var lastX = startX
        var lastY = startY - (first * ratioY)

        paint.isAntiAlias = true
        paint.strokeWidth = 8f
        paint.style = Paint.Style.FILL
        var index = 0

        paint.pathEffect = null
        paint.color = Color.parseColor("#8087d3ff")
        for (sample in samples) {
            val currentX = (index / 60f * ratioX).toFloat() + innerPadding
            val currentY = startY - (sample * ratioY)

            canvas.drawLine(
                    lastX,
                    lastY,
                    currentX,
                    currentY,
                    paint
            )
            lastX = currentX
            lastY = currentY
            index ++
        }

        canvas.drawLine(
                lastX,
                lastY,
                endX,
                startY - (last * ratioY),
                paint
        )
    }

    private fun drawDimensionLoad(canvas: Canvas) {
        val samplesCpu = storage.sessionCpuLoadData(this.sessionId)
        val samplesGpu = storage.sessionGpuLoadData(this.sessionId)
        if (samplesCpu.size < 1 || samplesGpu.size < 1) {
            return
        }

        paint.reset()
        val pointRadius = 4f
        paint.strokeWidth = 2f

        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f

        val minutes = samplesCpu.size / 60.0

        val maxY = 100

        val width = this.width
        val ratioX = (this.width - innerPadding - innerPadding) * 1.0 / minutes // 横向比率
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / maxY).toFloat() // 纵向比率
        val startY = height - innerPadding

        val textSize = dpSize * 8.5f
        paint.textSize = textSize

        paint.strokeWidth = 2f
        paint.pathEffect = dashPathEffect
        paint.textAlign = Paint.Align.LEFT
        val keyValue = arrayListOf(50, 75, 90, 100)
        paint.color = Color.parseColor("#4087d3ff")
        for (point in 0..maxY) {
            if (keyValue.contains(point)) {
                paint.color = Color.parseColor("#808080")
                if (point > 0) {
                    canvas.drawText(
                            if (point == maxY) { point.toString() } else point.toString(),
                            width - innerPadding + 8,
                            paddingTop + ((maxY - point) * ratioY).toInt() + textSize / 2.2f,
                            paint
                    )
                }
                if (point != maxY) {
                    paint.strokeWidth = if (point == 0) pointRadius else 2f
                    paint.color = Color.parseColor("#4087d3ff")
                    canvas.drawLine(
                            innerPadding,
                            paddingTop + ((maxY - point) * ratioY).toInt(),
                            (this.width - innerPadding),
                            paddingTop + ((maxY - point) * ratioY).toInt(),
                            paint
                    )
                }
            }
        }

        paint.reset()
        paint.color = getColorAccent()
        samplesCpu.run {
            val last = last()
            val first = first()
            val startX = innerPadding
            val endX = ((size / 60f) * ratioX).toFloat() + innerPadding
            var lastX = startX
            var lastY = startY - (first * ratioY)

            paint.isAntiAlias = true
            paint.strokeWidth = 8f
            paint.style = Paint.Style.FILL
            var index = 0

            paint.pathEffect = null
            paint.color = Color.parseColor("#80fc6bc5")
            for (sample in this) {
                val currentX = (index / 60f * ratioX).toFloat() + innerPadding
                val currentY = startY - (sample * ratioY)

                canvas.drawLine(
                        lastX,
                        lastY,
                        currentX,
                        currentY,
                        paint
                )
                lastX = currentX
                lastY = currentY
                index ++
            }

            canvas.drawLine(
                    lastX,
                    lastY,
                    endX,
                    startY - (last * ratioY),
                    paint
            )
        }
        samplesGpu.run {
            val last = last()
            val first = first()
            val startX = innerPadding
            val endX = ((size / 60f) * ratioX).toFloat() + innerPadding
            var lastX = startX
            var lastY = startY - (first * ratioY)

            paint.isAntiAlias = true
            paint.strokeWidth = 8f
            paint.style = Paint.Style.FILL
            var index = 0

            paint.pathEffect = null
            paint.color = Color.parseColor("#8087d3ff")
            for (sample in this) {
                val currentX = (index / 60f * ratioX).toFloat() + innerPadding
                val currentY = startY - (sample * ratioY)

                canvas.drawLine(
                        lastX,
                        lastY,
                        currentX,
                        currentY,
                        paint
                )
                lastX = currentX
                lastY = currentY
                index ++
            }

            canvas.drawLine(
                    lastX,
                    lastY,
                    endX,
                    startY - (last * ratioY),
                    paint
            )
        }
    }

    private fun drawDimensionCapacity(canvas: Canvas) {
        val samples = storage.sessionCapacityData(this.sessionId)
        if (samples.size < 1) {
            return
        }

        paint.reset()
        val pointRadius = 4f
        paint.strokeWidth = 2f

        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f

        val minutes = samples.size / 60.0

        val maxY = 100

        val width = this.width
        val ratioX = (this.width - innerPadding - innerPadding) * 1.0 / minutes // 横向比率
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / maxY).toFloat() // 纵向比率
        val startY = height - innerPadding

        val textSize = dpSize * 8.5f
        paint.textSize = textSize

        paint.strokeWidth = 2f
        paint.pathEffect = dashPathEffect
        paint.textAlign = Paint.Align.LEFT
        val keyValue = arrayListOf(50, 75, 90, 100)
        paint.color = Color.parseColor("#4087d3ff")
        for (point in 0..maxY) {
            if (keyValue.contains(point)) {
                paint.color = Color.parseColor("#808080")
                if (point > 0) {
                    canvas.drawText(
                            if (point == maxY) { point.toString() } else point.toString(),
                            width - innerPadding + 8,
                            paddingTop + ((maxY - point) * ratioY).toInt() + textSize / 2.2f,
                            paint
                    )
                }
                if (point != maxY) {
                    paint.strokeWidth = if (point == 0) pointRadius else 2f
                    paint.color = Color.parseColor("#4087d3ff")
                    canvas.drawLine(
                            innerPadding,
                            paddingTop + ((maxY - point) * ratioY).toInt(),
                            (this.width - innerPadding),
                            paddingTop + ((maxY - point) * ratioY).toInt(),
                            paint
                    )
                }
            }
        }

        paint.reset()
        paint.color = getColorAccent()
        samples.run {
            val last = last()
            val first = first()
            val startX = innerPadding
            val endX = ((size / 60f) * ratioX).toFloat() + innerPadding
            var lastX = startX
            var lastY = startY - (first * ratioY)

            paint.isAntiAlias = true
            paint.strokeWidth = 8f
            paint.style = Paint.Style.FILL
            var index = 0

            paint.pathEffect = null
            paint.color = Color.parseColor("#8087d3ff")
            for (sample in this) {
                val currentX = (index / 60f * ratioX).toFloat() + innerPadding
                val currentY = startY - (sample * ratioY)

                canvas.drawLine(
                        lastX,
                        lastY,
                        currentX,
                        currentY,
                        paint
                )
                lastX = currentX
                lastY = currentY
                index ++
            }

            canvas.drawLine(
                    lastX,
                    lastY,
                    endX,
                    startY - (last * ratioY),
                    paint
            )
        }
    }

    private fun drawDimensionPower(canvas: Canvas) {
        val rawSamples = storage.sessionPowerData(this.sessionId)
        val samples = rawSamples.map { if (it > 0f) it / 1000f else 0f }
        if (samples.isEmpty() || samples.all { it <= 0f }) return
        drawSimpleRightSeries(canvas, samples, maxYFloor = 6f, unitSuffix = "W", lineColor = Color.parseColor("#FF7E00"))
    }

    private fun drawDimensionFreq(canvas: Canvas) {
        val cpuFreqs = storage.sessionCpuFreqData(this.sessionId).map { if (it > 0f) it else 0f }
        val gpuFreqs = storage.sessionGpuFreqData(this.sessionId).map { if (it > 0f) it else 0f }
        val hasCpu = cpuFreqs.any { it > 0f }
        val hasGpu = gpuFreqs.any { it > 0f }
        if (!hasCpu && !hasGpu) return

        val maxFreq = maxOf(cpuFreqs.maxOrNull() ?: 0f, gpuFreqs.maxOrNull() ?: 0f, 1000f)
        val maxY = (((maxFreq / 500f).toInt() + 1) * 500).toFloat()
        drawRightGrid(canvas, maxY)
        if (hasCpu) {
            drawRightPolyline(canvas, cpuFreqs, maxY, Color.parseColor("#80fc6bc5"))
        }
        if (hasGpu) {
            drawRightPolyline(canvas, gpuFreqs, maxY, Color.parseColor("#8087d3ff"))
        }
    }

    private fun drawSimpleRightSeries(canvas: Canvas, samples: List<Float>, maxYFloor: Float, unitSuffix: String, lineColor: Int) {
        val maxVal = maxOf(samples.maxOrNull() ?: 0f, maxYFloor)
        val maxY = kotlin.math.ceil(maxVal.toDouble()).toFloat()
        drawRightGrid(canvas, maxY)
        drawRightPolyline(canvas, samples, maxY, lineColor)
    }

    private fun drawRightGrid(canvas: Canvas, maxY: Float) {
        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / maxY).toFloat()
        val textSize = dpSize * 8.5f

        paint.reset()
        paint.textSize = textSize
        paint.strokeWidth = 2f
        paint.pathEffect = dashPathEffect
        paint.textAlign = Paint.Align.LEFT

        for (step in 1..4) {
            val value = maxY * step / 4f
            val y = paddingTop + ((maxY - value) * ratioY)
            paint.color = Color.parseColor("#808080")
            val label = if (maxY >= 100f) value.toInt().toString() else String.format("%.1f", value)
            canvas.drawText(label, this.width - innerPadding + 8, y + textSize / 2.2f, paint)
            if (step < 4) {
                paint.color = Color.parseColor("#4087d3ff")
                canvas.drawLine(innerPadding, y, (this.width - innerPadding), y, paint)
            }
        }
    }

    private fun drawRightPolyline(canvas: Canvas, samples: List<Float>, maxY: Float, lineColor: Int) {
        if (samples.isEmpty()) return
        val dpSize = dp2px(this.context, 1f)
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f
        val minutes = samples.size / 60.0
        val ratioX = (this.width - innerPadding - innerPadding) * 1.0 / minutes
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / maxY).toFloat()
        val startY = this.height - innerPadding

        paint.reset()
        paint.isAntiAlias = true
        paint.strokeWidth = 8f
        paint.style = Paint.Style.FILL
        paint.pathEffect = null
        paint.color = lineColor

        val startX = innerPadding
        val endX = ((samples.size / 60f) * ratioX).toFloat() + innerPadding
        var lastX = startX
        var lastY = startY - (samples.first() * ratioY)
        for ((index, sample) in samples.withIndex()) {
            val currentX = (index / 60f * ratioX).toFloat() + innerPadding
            val currentY = startY - (sample * ratioY)
            canvas.drawLine(lastX, lastY, currentX, currentY, paint)
            lastX = currentX
            lastY = currentY
        }
        canvas.drawLine(lastX, lastY, endX, startY - (samples.last() * ratioY), paint)
    }

    private fun drawRight(canvas: Canvas) {
        when (rightDimension) {
            DIMENSION.TEMPERATURE -> drawDimensionTemperature(canvas)
            DIMENSION.CAPACITY -> drawDimensionCapacity(canvas)
            DIMENSION.LOAD -> drawDimensionLoad(canvas)
            DIMENSION.POWER -> drawDimensionPower(canvas)
            DIMENSION.FREQ -> drawDimensionFreq(canvas)
        }
    }

    private fun drawCrosshair(canvas: Canvas) {
        if (touchIndex < 0 || touchIndex >= cachedFps.size) return
        val dpSize = dp2px(this.context, 1f).toFloat()
        val innerPadding = dpSize * 18f
        val paddingTop = dpSize * 4f
        val minutes = cachedFps.size / 60.0
        if (minutes <= 0.0) return
        val ratioX = (this.width - innerPadding - innerPadding) * 1.0 / minutes
        val ratioY = ((this.height - innerPadding - paddingTop) * 1.0 / cachedMaxY).toFloat()
        val startY = this.height - innerPadding

        val x = (touchIndex / 60f * ratioX).toFloat() + innerPadding
        val fps = cachedFps[touchIndex]
        val y = (startY - fps * ratioY).coerceIn(paddingTop, startY)

        // 垂直参考线
        paint.reset()
        paint.isAntiAlias = true
        paint.color = Color.parseColor("#991474E4")
        paint.strokeWidth = dpSize * 1.2f
        canvas.drawLine(x, paddingTop, x, startY, paint)

        // 焦点圆点
        paint.style = Paint.Style.FILL
        paint.color = getColorAccent()
        canvas.drawCircle(x, y, dpSize * 4f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, dpSize * 2f, paint)

        // 浮层明细文本
        val timeMin = touchIndex / 60
        val timeSec = touchIndex % 60
        val timeLabel = String.format("%02d:%02d", timeMin, timeSec)
        val isIdle = cachedIdleMask.getOrNull(touchIndex) == true
        val jank = cachedJanks.getOrNull(touchIndex) ?: 0
        val stateTag = when {
            isIdle -> " (静止)"
            jank > 0 -> " (卡顿${jank}次)"
            else -> ""
        }
        val line1 = "$timeLabel · ${String.format("%.1f", fps)} FPS$stateTag"

        val temp = cachedTemp.getOrNull(touchIndex) ?: 0f
        val powerMw = cachedPowerMw.getOrNull(touchIndex) ?: -1f
        val line2Parts = ArrayList<String>()
        if (temp > 0f) line2Parts.add("温度 ${String.format("%.1f°C", temp)}")
        if (powerMw > 0f) line2Parts.add("功耗 ${String.format("%.2fW", powerMw / 1000f)}")
        val line2 = line2Parts.joinToString(" · ")

        val cpuLoad = cachedCpuLoad.getOrNull(touchIndex) ?: -1f
        val gpuLoad = cachedGpuLoad.getOrNull(touchIndex) ?: -1f
        val cpuFreq = cachedCpuFreq.getOrNull(touchIndex) ?: -1f
        val gpuFreq = cachedGpuFreq.getOrNull(touchIndex) ?: -1f
        val line3Parts = ArrayList<String>()
        if (cpuLoad >= 0f) {
            val freqPart = if (cpuFreq > 0f) " ${cpuFreq.toInt()}MHz" else ""
            line3Parts.add("CPU ${cpuLoad.toInt()}%$freqPart")
        }
        if (gpuLoad >= 0f) {
            val freqPart = if (gpuFreq > 0f) " ${gpuFreq.toInt()}MHz" else ""
            line3Parts.add("GPU ${gpuLoad.toInt()}%$freqPart")
        }
        val line3 = line3Parts.joinToString(" · ")

        val lines = listOf(line1, line2, line3).filter { it.isNotEmpty() }
        paint.reset()
        paint.isAntiAlias = true
        paint.textSize = dpSize * 10.5f
        val padH = dpSize * 8f
        val padV = dpSize * 6f
        val lineH = dpSize * 14f
        val maxTextW = lines.maxOfOrNull { paint.measureText(it) } ?: 0f
        val boxW = maxTextW + padH * 2
        val boxH = lines.size * lineH + padV * 2

        val boxLeft = if (x + dpSize * 8f + boxW <= width - innerPadding) {
            x + dpSize * 8f
        } else {
            (x - dpSize * 8f - boxW).coerceAtLeast(innerPadding)
        }
        val boxTop = paddingTop + dpSize * 4f
        val rect = RectF(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH)

        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#E61C1D22")
        canvas.drawRoundRect(rect, dpSize * 6f, dpSize * 6f, paint)

        paint.color = Color.WHITE
        for ((idx, text) in lines.withIndex()) {
            paint.color = if (idx == 0) Color.WHITE else Color.parseColor("#D0FFFFFF")
            canvas.drawText(text, boxLeft + padH, boxTop + padV + lineH * (idx + 0.78f), paint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (this.sessionId < 1) {
            return
        }
        drawLeft(canvas)
        drawRight(canvas)
        drawCrosshair(canvas)
    }
}