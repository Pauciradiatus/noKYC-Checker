package de.nokyc.checker.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import de.nokyc.checker.core.Market
import de.nokyc.checker.core.Painter
import de.nokyc.checker.core.PremiumChart
import kotlin.math.abs

/** Zeigt [PremiumChart]; Antippen oder seitliches Wischen blendet die Werte einer Stelle ein. */
class ChartView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * d }
    private val strong = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var selected: Long? = null
    private var downX = 0f
    private var downY = 0f

    var chart: PremiumChart? = null
        set(v) { field = v; invalidate() }

    fun clearSelection() { selected = null; invalidate() }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), Math.round(260 * d))

    override fun onDraw(canvas: Canvas) {
        chart?.draw(CanvasPainter(canvas), width / d, height / d, selected)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - downX) > abs(e.y - downY)) parent.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_CANCEL -> return true
        }
        selected = chart?.nearest(e.x / d, width / d)
        invalidate()
        return true
    }

    private inner class CanvasPainter(private val c: Canvas) : Painter {
        private fun path(points: List<Pair<Float, Float>>) = Path().apply {
            for ((i, p) in points.withIndex()) if (i == 0) moveTo(p.first * d, p.second * d) else lineTo(p.first * d, p.second * d)
        }

        override fun line(points: List<Pair<Float, Float>>, color: Int, width: Float) {
            stroke.color = color
            stroke.strokeWidth = width * d
            c.drawPath(path(points), stroke)
        }

        override fun mark(x: Float, y: Float, market: Market, color: Int) {
            val o = PremiumChart.outline(market)
            val shape = if (o.isEmpty()) Path().apply { addCircle(x * d, y * d, 4.5f * d, Path.Direction.CW) }
                else path(o.map { x + it.first to y + it.second }).apply { close() }
            stroke.color = Colors.CARD
            stroke.strokeWidth = 4 * d
            c.drawPath(shape, stroke)
            fill.color = color
            c.drawPath(shape, fill)
        }

        override fun box(l: Float, t: Float, r: Float, b: Float, fill: Int, stroke: Int) {
            val self = this@ChartView
            self.fill.color = fill
            c.drawRoundRect(l * d, t * d, r * d, b * d, 8 * d, 8 * d, self.fill)
            self.stroke.color = stroke
            self.stroke.strokeWidth = d
            c.drawRoundRect(l * d, t * d, r * d, b * d, 8 * d, 8 * d, self.stroke)
        }

        override fun text(s: String, x: Float, y: Float, color: Int, align: Int, bold: Boolean) {
            label.color = color
            label.typeface = if (bold) strong else Typeface.DEFAULT
            label.textAlign = if (align < 0) Paint.Align.LEFT else if (align == 0) Paint.Align.CENTER else Paint.Align.RIGHT
            c.drawText(s, x * d, y * d, label)
        }

        override fun width(s: String, bold: Boolean): Float {
            label.typeface = if (bold) strong else Typeface.DEFAULT
            return label.measureText(s) / d
        }
    }
}
