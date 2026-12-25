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

/** The marker is an aiming aid, not a model of field of view. Its centre is always the optical axis. */
internal class SightView(context: Context) : View(context) {
    var pose: Pose? = null
    var focalPixels: Float? = null
        set(value) { field = value; invalidate() }
    var sky: LiveSky? = null
        set(value) { field = value; invalidate() }
    var bearing: Double? = null
        set(value) { field = value; invalidate() }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val dirs = listOf("北","东北","东","东南","南","西南","西","西北")
    private val arc = RectF()
    private val density = resources.displayMetrics.density
    private val dashes = DashPathEffect(floatArrayOf(14f, 5f), 0f)
    private val crescent = Path().apply {
        moveTo(0f, -10f)
        arcTo(-10f, -10f, 10f, 10f, -90f, -180f, false)
        cubicTo(-4f, 5f, -4f, -5f, 0f, -10f)
        close()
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
        val current = sky ?: return
        projection.marker(current.sun)?.let { drawBody(c, it, true) }
        projection.marker(current.moon)?.let { drawBody(c, it, false) }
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

    override fun onDraw(c: Canvas) {
        val w = width / density
        val h = height / density
        c.save()
        c.scale(density, density)
        c.translate(w / 2, h / 2)
        drawSky(c, w, h)
        pen.style = Paint.Style.STROKE
        arc.set(-27f,-27f,27f,27f)
        for (shadow in listOf(true, false)) {
            pen.strokeWidth = if (shadow) 3.6f else 1.6f
            pen.color = if (shadow) 0xaa071621.toInt() else WHITE
            for (i in 0..3) {
                c.drawArc(arc, 12f + 90f * i, 66f, false, pen)
                c.drawLine(14f,0f,35f,0f,pen)
                c.rotate(90f)
            }
            pen.color = if (shadow) 0x99000000.toInt() else AMBER
            c.drawCircle(0f,0f,3f,pen)
        }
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
                if (major) c.drawText(if (direction % 45 == 0) dirs[direction / 45] else "$direction°", x, -3f, pen)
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
