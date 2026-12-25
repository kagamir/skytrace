package io.github.kagamir.skytrace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import androidx.core.graphics.withTranslation
import androidx.core.view.isVisible
import kotlin.math.abs
import kotlin.math.roundToInt

/** Move the scale below a stationary cursor, independently of the slower numeric readouts. */
internal class CompassView(context: Context) : View(context) {
    private val unit = resources.displayMetrics.density
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val directions = arrayOf("北", "东北", "东", "东南", "南", "西南", "西", "西北")
    private val labels = Array(24) { if (it % 3 == 0) directions[it / 3] else "${it * 15}°" }
    private var heading = 0.0
    private var tenths = -1
    private var magnetic = false
    private var cursor = ""

    init {
        background = context.box(0xa609121c.toInt(), 15, BORDER)
        isVisible = false
    }

    fun update(azimuth: Double?, magneticNorth: Boolean) {
        isVisible = azimuth != null
        if (azimuth == null) return
        if (heading == azimuth && magnetic == magneticNorth && tenths >= 0) return
        heading = azimuth
        val value = Math.floorMod((azimuth * 10).roundToInt(), 3600)
        if (value != tenths || magneticNorth != magnetic) {
            tenths = value
            magnetic = magneticNorth
            val direction = if (magnetic) "磁" else directions[((tenths + 225) / 450) % 8]
            cursor = "$direction ${tenths / 10}.${tenths % 10}°"
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) = canvas.withTranslation(width / 2f, 0f) {
        val half = this@CompassView.width / (2f * unit)
        scale(unit, unit)
        clipRect(-half + 7f, 0f, half - 7f, 48f)
        pen.textSize = 11f
        pen.strokeWidth = 1.3f
        val centre = (heading / 5).toInt()
        val span = (half / 22f).toInt() + 1
        for (tick in centre - span..centre + span) {
            val x = (tick * 5 - heading).toFloat() * 4.4f
            val angle = Math.floorMod(tick * 5, 360)
            val major = angle % 15 == 0
            pen.color = if (angle % 45 == 0) AMBER else WHITE
            drawLine(x, 39f, x, if (major) 29f else 34f, pen)
            if (major) {
                val label = labels[angle / 15]
                val edge = pen.measureText(label) / 2f
                if (abs(x) - edge > 42f && abs(x) + edge < half - 7f) {
                    drawText(label, x, 21f, pen)
                }
            }
        }
        pen.color = AMBER
        pen.strokeWidth = 2.5f
        drawLine(0f, 24f, 0f, 42f, pen)
        drawRoundRect(-39f, 4f, 39f, 26f, 8f, 8f, pen)
        pen.color = INK
        pen.textSize = 13f
        drawText(cursor, 0f, 15f - (pen.ascent() + pen.descent()) / 2, pen)
    }
}
