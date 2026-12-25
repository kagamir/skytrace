package io.github.kagamir.skytrace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.time.ZoneId
import kotlin.math.abs

/** Slide the hour marks under a fixed cursor. One dp represents one minute. */
internal class TimeRuler(context: Context) : View(context) {
    var select: (Long?) -> Unit = {}
    private val unit = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        strokeCap = Paint.Cap.ROUND
    }
    private val hours = Array(24) { it.toString().padStart(2, '0') + ":00" }
    private var timeline = Timeline(null, System.currentTimeMillis(), ZoneId.systemDefault())
    private var anchor: Timeline? = null
    private var tapTime: Long? = null
    private var downX = 0f
    private var dragging = false

    init {
        isFocusable = true
        isClickable = true
        contentDescription = "日月时间轴，${timeline.caption}"
    }

    fun show(previewMs: Long?, nowMs: Long, zone: ZoneId) {
        val next = Timeline(previewMs, nowMs, zone)
        if (next.caption == timeline.caption && next.previewMs == timeline.previewMs) return
        timeline = next
        contentDescription = "日月时间轴，${next.caption}"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val mid = width / 2f
        val accent = if (timeline.previewMs == null) ICE else AMBER
        ink.color = accent
        ink.textSize = 13f * unit
        ink.typeface = Typeface.DEFAULT_BOLD
        val captionWidth = ink.measureText(timeline.caption)
        if (captionWidth > width) ink.textSize *= width / captionWidth
        canvas.drawText(timeline.caption, mid, 13f * unit, ink)
        ink.typeface = Typeface.DEFAULT
        ink.textSize = 10f * unit
        ink.strokeWidth = unit
        val halfLabel = ink.measureText(hours[0]) / 2
        timeline.forEachTick((mid / unit).toInt()) { offset, hour, minute ->
            val x = mid + (offset - timeline.minuteFraction) * unit
            ink.color = if (minute == 0) ICE else SOFT
            val length = when (minute) { 0 -> 10f; 30 -> 7f; else -> 4f }
            canvas.drawLine(x, (30f - length) * unit, x, 30f * unit, ink)
            if (minute == 0 && x >= halfLabel && x <= width - halfLabel) {
                canvas.drawText(hours[hour], x, 43f * unit, ink)
            }
        }
        ink.strokeWidth = 2.5f * unit
        ink.color = accent
        canvas.drawLine(mid, 18f * unit, mid, 31f * unit, ink)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                anchor = timeline
                downX = event.x
                dragging = false
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val start = anchor ?: return true
                val delta = downX - event.x
                // The usual scroll threshold would turn a small adjustment into a tap far away.
                if (abs(delta) >= 2f * unit) dragging = true
                if (dragging) select(start.shifted(delta / unit))
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    anchor = null
                    if (!dragging) {
                        tapTime = start.shifted((downX - width / 2f) / unit)
                        performClick()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == 0) anchor = null
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) anchor?.let { select(it.previewMs) }
                anchor = null
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        select(tapTime ?: timeline.shifted(0f))
        tapTime = null
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> select(timeline.shifted(-1f))
            KeyEvent.KEYCODE_DPAD_RIGHT -> select(timeline.shifted(1f))
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> select(timeline.shifted(15f))
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> select(timeline.shifted(-15f))
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }
}
