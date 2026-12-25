package io.github.kagamir.skytrace

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.widget.ImageButton
import androidx.core.graphics.withTranslation

/** The icon is compact, but the entire button remains a touch target for manual input. */
internal class LocationButton(c: Context) : ImageButton(c) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2f
    }
    private val unit = resources.displayMetrics.density
    private var located = false
    private var searching = false

    init {
        background = RippleDrawable(ColorStateList.valueOf(0x3385b3d7), c.box(PANEL, 15, BORDER), null)
    }

    fun update(data: Reading?) {
        located = data?.site != null
        searching = data?.searching == true && !located
        val status = data?.locationNote ?: "等待定位"
        val accuracy = data?.accuracyM?.let { " ±${Math.round(it)} m" }.orEmpty()
        contentDescription = "手动输入机位与角度，$status$accuracy"
        tooltipText = "$status$accuracy · 手动输入机位与角度"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.withTranslation(width / 2f, height / 2f) {
            scale(unit, unit)
            drawIcon(this)
        }
    }

    private fun drawIcon(canvas: Canvas) {
        ink.style = Paint.Style.STROKE
        ink.color = when {
            searching -> AMBER
            located -> ICE
            else -> SOFT
        }
        repeat(4) {
            canvas.drawLine(0f, -12f, 0f, -8.5f, ink)
            canvas.rotate(90f)
        }
        if (searching) {
            ink.alpha = 85
            canvas.drawCircle(0f, 0f, 8.5f, ink)
            ink.alpha = 255
            val animate = isShown && windowVisibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()
            val phase = if (animate) (SystemClock.uptimeMillis() % 1400L) / 1400f else 0f
            canvas.drawArc(-8.5f, -8.5f, 8.5f, 8.5f, phase * 360f, 105f, false, ink)
            if (animate) postInvalidateOnAnimation()
        } else {
            canvas.drawCircle(0f, 0f, 8.5f, ink)
            if (located) {
                ink.style = Paint.Style.FILL
                canvas.drawCircle(0f, 0f, 4f, ink)
            } else {
                canvas.drawLine(-8f, -8f, 8f, 8f, ink)
            }
        }
    }
}
