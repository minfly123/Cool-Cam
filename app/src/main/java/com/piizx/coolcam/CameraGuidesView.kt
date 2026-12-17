package com.piizx.coolcam

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

class CameraGuidesView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    var gridEnabled = false
        set(value) { field = value; invalidate() }
    var levelEnabled = false
        set(value) { field = value; invalidate() }
    var rollDegrees = 0f
        set(value) { field = value; invalidate() }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = resources.displayMetrics.density
        style = Paint.Style.STROKE
    }
    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFD54F.toInt()
        strokeWidth = 2f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (gridEnabled) {
            val thirdW = width / 3f
            val thirdH = height / 3f
            for (i in 1..2) {
                canvas.drawLine(thirdW * i, 0f, thirdW * i, height.toFloat(), linePaint)
                canvas.drawLine(0f, thirdH * i, width.toFloat(), thirdH * i, linePaint)
            }
        }
        if (levelEnabled) {
            val cx = width / 2f
            val cy = height / 2f
            val length = width * 0.32f
            val angle = Math.toRadians(rollDegrees.toDouble())
            val dx = (cos(angle) * length).toFloat()
            val dy = (sin(angle) * length).toFloat()
            canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, levelPaint)
            canvas.drawCircle(cx, cy, 5f * resources.displayMetrics.density, levelPaint)
        }
    }
}
