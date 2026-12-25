package io.github.kagamir.skytrace

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.graphics.withTranslation
import kotlin.math.*

internal const val INK = 0xff09121c.toInt()
internal const val PANEL = 0xff142433.toInt()
internal const val SOFT = 0xffa7bdcd.toInt()
internal const val ICE = 0xffb2e1fc.toInt()
internal const val AMBER = 0xffffc573.toInt()
internal const val WHITE = 0xfff3f8fc.toInt()
internal const val GLASS = 0xe00c1823.toInt()
internal const val BORDER = 0x402f6585
internal const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
internal const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT

internal fun Context.dp(size: Int) = (resources.displayMetrics.density * size).roundToInt()
internal fun Context.box(color: Int, radius: Int = 16, edge: Int = Color.TRANSPARENT) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        setStroke(dp(1), edge)
    }
internal fun View.pad(x: Int, y: Int = x) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))
internal fun Context.label(value: String, sp: Int = 14, color: Int = WHITE, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL
    }
internal fun Context.control(value: String, action: () -> Unit) =
    Button(this).apply {
        isAllCaps = false
        text = value
        textSize = 14f
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(44)
        minimumHeight = dp(44)
        setTextColor(WHITE)
        backgroundTintList = null
        background = box(GLASS, 15, BORDER)
        foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x3385b3d7), null, box(WHITE, 15)
        )
        pad(12, 6)
        setOnClickListener { action() }
    }
internal fun Button.selectColor(selected: Boolean) {
    background = context.box(if (selected) AMBER else PANEL, 14)
    setTextColor(if (selected) INK else WHITE)
    typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
}
internal fun Context.stack() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
internal fun LinearLayout.put(view: View, width: Int = MATCH, height: Int = WRAP, weight: Float = 0f, top: Int = 0, left: Int = 0) {
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(left)
    })
}

/** The optical axis is the common centre of the search circle and the camera projection. */
internal class SightView(context: Context) : View(context) {
    var pose: Pose? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    var focalPixels: Float? = null
        set(value) { field = value; invalidate() }
    var tolerance = SearchRadius.DEFAULT
        set(value) { if (field != value) { field = value; invalidate() } }
    var sky: LiveSky? = null
        set(value) { field = value; invalidate() }
    var bearing: Double? = null
        set(value) { if (field != value) { field = value; invalidate() } }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val directions = arrayOf("北","东北","东","东南","南","西南","西","西北")
    private val ticks = Array(24) { if (it % 3 == 0) directions[it / 3] else "${it * 15}°" }
    private val density = resources.displayMetrics.density
    private val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11.5f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.8f
    }
    private val baseline = -(caption.ascent() + caption.descent()) / 2f
    private val horizonHalfWidth = caption.measureText("地平线") / 2f
    private var topInset = 0f
    private var bottomInset = 0f
    private var lensHalfHeight = 0f
    private var minY = 0f
    private var maxY = 0f
    // Centre, lens controls, two icons, three captions and two arcs of the search circle.
    private val reserved = Array(9) { RectF() }
    private var ringRadius = 0f
    private var used = 0
    private val dashes = DashPathEffect(floatArrayOf(14f, 5f), 0f)
    private val crescent = Path().apply {
        moveTo(0f, -10f)
        arcTo(-10f, -10f, 10f, 10f, -90f, -180f, false)
        cubicTo(-4f, 5f, -4f, -5f, 0f, -10f)
        close()
    }

    fun setGuideBounds(headerBottom: Int, dockTop: Int, lensHeight: Int) {
        topInset = headerBottom / density
        bottomInset = (height - dockTop) / density
        lensHalfHeight = lensHeight / (2f * density)
        invalidate()
    }

    private fun reserve(x: Float, y: Float, halfWidth: Float, halfHeight: Float) {
        reserved[used++].set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
    }

    private fun label(c: Canvas, text: String, color: Int, x: Float, preferredY: Float, halfWidth: Float) {
        // Keep text clear of the two arcs crossing this label's horizontal span.
        // Reserving the entire circle would push labels off large telephoto views.
        val previous = used
        val near = max(0f, abs(x) - halfWidth)
        if (near < ringRadius + 2f) {
            val far = abs(x) + halfWidth
            val outer = ringRadius + 2f
            val inner = max(0f, ringRadius - 2f)
            val high = sqrt(outer * outer - near * near)
            val low = sqrt(max(0f, inner * inner - far * far))
            val mid = (high + low) / 2
            val extent = (high - low) / 2
            reserve(x, -mid, halfWidth, extent)
            reserve(x, mid, halfWidth, extent)
        }
        val y = clearY(x, halfWidth, preferredY.coerceIn(minY, maxY))
        used = previous
        caption.style = Paint.Style.STROKE
        caption.color = 0x99071420.toInt()
        c.drawText(text, x, y + baseline, caption)
        caption.style = Paint.Style.FILL
        caption.color = color
        caption.alpha = 195
        c.drawText(text, x, y + baseline, caption)
        reserve(x, y, halfWidth, 8f)
    }

    private fun bodyLabel(c: Canvas, guide: SkyProjection.Guide, solar: Boolean, w: Float) {
        val text = when (guide.edge) {
            SkyProjection.Edge.LEFT -> if (solar) "←太阳" else "←月亮"
            SkyProjection.Edge.RIGHT -> if (solar) "太阳→" else "月亮→"
            SkyProjection.Edge.TOP -> if (solar) "↑太阳" else "↑月亮"
            SkyProjection.Edge.BOTTOM -> if (solar) "↓太阳" else "↓月亮"
            null -> if (solar) "太阳" else "月亮"
        }
        val half = caption.measureText(text) / 2f
        val limit = (w / 2 - half - 6f).coerceAtLeast(0f)
        val x = guide.point.x.coerceIn(-limit, limit)
        val y = when {
            guide.edge == null -> guide.point.y + if (solar) -28f else 22f
            // Keep nearly level arrows from flickering between the ends of the lens bar.
            guide.edge == SkyProjection.Edge.LEFT && lensHalfHeight > 0f &&
                abs(guide.point.y) <= lensHalfHeight + 11f ->
                if (solar) -lensHalfHeight - 11f else lensHalfHeight + 11f
            else -> guide.point.y
        }
        label(c, text, if (solar) AMBER else ICE, x, y, half)
    }

    private fun clearY(x: Float, half: Float, desired: Float): Float {
        // Slide along the same column to the closest clear position. Two bodies can
        // share a direction during an eclipse, or both point towards the same edge.
        var above = desired
        var below = desired
        for (pass in 0 until used) {
            val a = above
            val b = below
            for (i in 0 until used) {
                val rect = reserved[i]
                if (x + half < rect.left || x - half > rect.right) continue
                if (above > rect.top - 9 && above < rect.bottom + 9) above = rect.top - 9
                if (below > rect.top - 9 && below < rect.bottom + 9) below = rect.bottom + 9
            }
            if (above == a && below == b) break
        }
        return when {
            above >= minY && (below > maxY || desired - above <= below - desired) -> above
            below <= maxY -> below
            else -> desired
        }
    }

    private fun drawSky(c: Canvas, w: Float, h: Float) {
        val device = pose ?: return
        val focal = focalPixels ?: return
        if (focal <= 0f) return
        val projection = SkyProjection(
            device, focal.toDouble() / density, w.toDouble(), h.toDouble(), display?.rotation ?: 0
        )
        projection.horizon()?.let { (a, b) ->
            pen.style = Paint.Style.STROKE
            pen.pathEffect = dashes
            pen.color = 0x70071420
            pen.strokeWidth = 3.2f
            c.drawLine(a.x, a.y, b.x, b.y, pen)
            pen.color = 0xb3d3efff.toInt()
            pen.strokeWidth = 1.4f
            c.drawLine(a.x, a.y, b.x, b.y, pen)
            pen.pathEffect = null
        }
        // Only clamp text. The horizon and body centres retain the camera's full projection.
        minY = topInset - h / 2 + 13f
        if (bearing != null && h > 520) minY = max(minY, -h * 0.28f + 36f)
        maxY = h / 2 - bottomInset - 13f
        if (maxY < minY) return
        used = 0
        // Large circles can contain labels. Always keep the central sight clear.
        val centre = min(ringRadius + 14f, 37f)
        reserve(0f, 0f, centre, centre)
        if (lensHalfHeight > 0) reserve(-w / 2 + 24f, 0f, 20f, lensHalfHeight + 2f)
        val sun = sky?.let { projection.guide(it.sun) }
        val moon = sky?.let { projection.guide(it.moon) }
        if (sun != null && sun.edge == null) {
            drawBody(c, sun.point, true)
            reserve(sun.point.x, sun.point.y, 18f, 18f)
        }
        if (moon != null && moon.edge == null) {
            drawBody(c, moon.point, false)
            reserve(moon.point.x, moon.point.y, 12f, 12f)
        }
        val horizonX = w / 2 - 6f - horizonHalfWidth
        label(c, "地平线", ICE, horizonX, projection.horizonY(horizonX) - 11f, horizonHalfWidth)
        if (sun != null) bodyLabel(c, sun, true, w)
        if (moon != null) bodyLabel(c, moon, false, w)
    }

    private fun drawBody(c: Canvas, point: SkyProjection.Point, solar: Boolean) = c.withTranslation(point.x, point.y) {
        pen.style = Paint.Style.FILL
        pen.color = if (solar) 0x80ffc573.toInt() else 0x9924435c.toInt()
        drawCircle(0f, 0f, 10f, pen)
        pen.style = Paint.Style.STROKE
        repeat(2) { pass ->
            pen.strokeWidth = if (pass == 0) 4f else 2f
            pen.color = if (pass == 0) 0x88071420.toInt() else if (solar) AMBER else ICE
            if (pass == 1) pen.alpha = 218
            drawCircle(0f, 0f, 10f, pen)
            if (solar) {
                repeat(8) {
                    drawLine(0f, 14f, 0f, 17f, pen)
                    rotate(45f)
                }
            }
        }
        if (!solar) {
            pen.style = Paint.Style.FILL
            rotate(35f)
            drawPath(crescent, pen)
        }
    }

    private fun drawReticle(c: Canvas, radius: Float) {
        // Adapt the strokes, keeping the boundary at the true projected radius
        // even when the circle is tiny or extends beyond the screen.
        pen.style = Paint.Style.FILL
        pen.color = 0x12ffc573
        c.drawCircle(0f, 0f, radius, pen)
        pen.style = Paint.Style.STROKE
        repeat(2) { pass ->
            val shadow = pass == 0
            val stroke = if (shadow) 3.2f else 1.4f
            pen.strokeWidth = min(stroke, radius * if (shadow) 1.25f else .65f)
            pen.color = if (shadow) 0xaa071621.toInt() else WHITE
            c.drawCircle(0f, 0f, radius, pen)
            pen.strokeWidth = stroke
            val inner = radius + 3f
            val outer = inner + 9f
            c.drawLine(inner, 0f, outer, 0f, pen)
            c.drawLine(-inner, 0f, -outer, 0f, pen)
            c.drawLine(0f, inner, 0f, outer, pen)
            c.drawLine(0f, -inner, 0f, -outer, pen)
        }
        pen.style = Paint.Style.FILL
        pen.color = 0xbb071621.toInt()
        c.drawCircle(0f, 0f, min(3.2f, radius * .46f), pen)
        pen.color = AMBER
        c.drawCircle(0f, 0f, min(2f, radius * .28f), pen)
    }

    override fun onDraw(c: Canvas) {
        val w = width / density
        val h = height / density
        c.save()
        c.scale(density, density)
        c.translate(w / 2, h / 2)
        val focal = focalPixels ?: estimatedFocal(max(width, height))
        ringRadius = SearchRadius.projected(focal, tolerance) / density
        drawSky(c, w, h)
        drawReticle(c, ringRadius)
        val az = bearing
        if (az != null && h > 520) {
            c.translate(0f, -h * 0.28f)
            pen.style = Paint.Style.FILL
            pen.color = 0x9a071420.toInt()
            val half = min(196f, w / 2 - 16f)
            c.drawRoundRect(-half, -23f, half, 23f, 12f, 12f, pen)
            c.clipRect(-half + 6, -23f, half - 6, 23f)
            pen.textSize = 11f
            pen.strokeWidth = 1.2f
            for (tick in (az / 5).toInt() - 10 .. (az / 5).toInt() + 10) {
                val x = (tick * 5 - az).toFloat() * 4.4f
                val major = tick % 3 == 0
                val direction = (tick * 5 + 360) % 360
                pen.color = if (direction % 45 == 0) AMBER else WHITE
                c.drawLine(x, 15f, x, if (major) 5f else 10f, pen)
                if (major) c.drawText(ticks[direction / 15], x, -3f, pen)
            }
            pen.color = AMBER
            pen.strokeWidth = 3f
            c.drawLine(0f,12f,0f,21f,pen)
        }
        c.restore()
    }
}

/** Schematic lunar disk. Waxing is shown on the right, waning on the left. */
internal class DiskView(context: Context) : View(context) {
    var event: Passage? = null
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    override fun onDraw(c: Canvas) {
        val p = event ?: return
        val r = min(width, height) / 2f
        c.save()
        c.translate(width / 2f, height / 2f)
        paint.style = Paint.Style.FILL
        if (p.body == TargetBody.SUN) {
            paint.color = AMBER
            c.drawCircle(0f,0f,r * .61f,paint)
            paint.strokeWidth = r * .10f
            paint.strokeCap = Paint.Cap.ROUND
            repeat(12) { c.drawLine(0f,r * .79f,0f,r * .94f,paint); c.rotate(30f) }
        } else {
            paint.color = 0xff344f66.toInt()
            c.drawCircle(0f,0f,r,paint)
            if (p.phaseDeg >= 180) c.scale(-1f,1f)
            paint.color = ICE
            path.reset()
            path.moveTo(0f,-r)
            path.arcTo(-r,-r,r,r,-90f,180f,false)
            val k = (1 - 2 * p.illumination).toFloat()
            for (i in 1..80) {
                val a = PI * i / 80
                path.lineTo(r * k * sin(a).toFloat(), r * cos(a).toFloat())
            }
            path.close()
            c.drawPath(path,paint)
        }
        c.restore()
    }
}
