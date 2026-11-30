package com.shilin.cuoci

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * 掌握度曲线：纵轴固定 0–100%，画折线 + 圆点，横轴每几个点标一个日期。
 * 点数很少时也不会画歪（单点/全 0 都能正常显示）。
 */
class LineChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var points: List<Pair<String, Long>> = emptyList()
    private var lineColor = 0xFF2F6BFF.toInt()
    private var labelColor = 0xFF9AA0A6.toInt()
    private var emptyText = "还没有数据"

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.2f)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.8f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(10f)
    }

    fun setColors(line: Int, label: Int) {
        lineColor = line
        labelColor = label
        invalidate()
    }

    fun setData(d: List<Pair<String, Long>>) {
        points = d
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val padLeft = dp(30f)
        val padRight = dp(6f)
        val padTop = dp(8f)
        val padBottom = dp(18f)
        val w = width - padLeft - padRight
        val h = height - padTop - padBottom
        if (w <= 0 || h <= 0) return

        gridPaint.color = labelColor
        gridPaint.alpha = 60
        for (i in 0..2) {
            val y = padTop + h * i / 2f
            canvas.drawLine(padLeft, y, padLeft + w, y, gridPaint)
        }

        textPaint.color = labelColor
        val small = dp(9f)
        textPaint.textSize = small
        canvas.drawText("100%", dp(1f), padTop + small, textPaint)
        canvas.drawText("50%", dp(5f), padTop + h / 2f + small / 2, textPaint)
        canvas.drawText("0", dp(20f), padTop + h, textPaint)

        if (points.isEmpty()) {
            textPaint.textSize = dp(11f)
            textPaint.color = labelColor
            canvas.drawText(emptyText, padLeft + dp(8f), padTop + h / 2f, textPaint)
            return
        }

        val n = points.size
        val stepX = if (n <= 1) w / 2f else w / (n - 1).toFloat()

        linePaint.color = lineColor
        dotPaint.color = lineColor

        val path = Path()
        for (i in 0 until n) {
            val x = padLeft + if (n <= 1) w / 2f else stepX * i
            val v = points[i].second.coerceIn(0L, 100L)
            val y = padTop + h - h * (v / 100f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, linePaint)

        for (i in 0 until n) {
            val x = padLeft + if (n <= 1) w / 2f else stepX * i
            val v = points[i].second.coerceIn(0L, 100L)
            val y = padTop + h - h * (v / 100f)
            canvas.drawCircle(x, y, dp(2.6f), dotPaint)
        }

        // 横轴日期：点数多时隔几个标一个，避免糊成一片
        textPaint.color = labelColor
        textPaint.textSize = dp(10f)
        val every = maxOf(1, n / 4)
        for (i in 0 until n) {
            val label = points[i].first
            if (label.isEmpty()) continue
            if (i != n - 1 && i % every != 0) continue
            val x = padLeft + if (n <= 1) w / 2f else stepX * i
            val tw = textPaint.measureText(label)
            val tx = (x - tw / 2).coerceIn(padLeft, padLeft + w - tw)
            canvas.drawText(label, tx, height - dp(4f), textPaint)
        }
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
