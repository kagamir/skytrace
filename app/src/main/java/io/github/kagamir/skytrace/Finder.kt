package io.github.kagamir.skytrace

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.InsetDrawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.widget.*
import androidx.camera.view.PreviewView
import androidx.core.view.isVisible
import java.time.ZoneId

private const val LENS_ROW_DP = 26
private const val LENS_INSET_DP = 8
private const val READOUT_MS = 500L

/** The preview and reticle share one container so neither system bars nor HUD padding move the aim. */
internal class Finder(
    c: Context,
    private val manual: () -> Unit,
    private val calibrate: () -> Unit,
    help: () -> Unit,
    private val requestCamera: () -> Unit,
    private val clearAim: () -> Unit,
    returnToResults: () -> Unit,
    search: () -> Unit
) : FrameLayout(c) {
    val preview = PreviewView(c).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }
    private val target = SightView(c)
    private val header = c.stack()
    private val dock = c.stack()
    private val lensBar = ScrollView(c).apply {
        // Only the central 32 dp are painted. Keep a wider touch target on both sides.
        val inset = c.dp(LENS_INSET_DP)
        background = InsetDrawable(c.box(0x66071420, 16, 0x30ffffff), inset, 0, inset, 0)
        visibility = GONE
        isVerticalScrollBarEnabled = false
        pad(0, 2)
    }
    private var lens: LensChoice? = null
    private var sensorFocalPx: Float? = null
    private val site = c.control("等待定位", manual)
    private val resultsButton = c.control("返回搜索结果", returnToResults).apply {
        visibility = GONE
        textSize = 13f
        setTextColor(AMBER)
        background = c.box(PANEL, 14, 0x55ffc573)
    }
    var canReturnToResults: Boolean
        get() = resultsButton.isVisible
        set(value) { resultsButton.isVisible = value }
    private val note = c.label("", 12, ICE)
    private val az = c.label("—", 23, WHITE, true)
    private val alt = c.label("—", 23, WHITE, true)
    private var nextReadout = 0L
    private var hasReadout = false
    private var lastReading: Reading? = null
    private var lastManualAim: Aim? = null
    private var lastTrimmed = false
    private var lastReady: Boolean? = null
    private val ruler = TimeRuler(c)
    var onTimeChanged by ruler::select
    private val nowButton = c.control("回到现在") { onTimeChanged(null) }.apply {
        background = c.box(PANEL, 14, BORDER)
        textSize = 13f
        pad(8, 0)
        isEnabled = false
        alpha = .55f
    }
    private val timeRow = c.row().apply {
        visibility = GONE
        put(ruler, 0, c.dp(48), 1f)
        put(nowButton, WRAP, c.dp(44), left = 8)
    }
    private val sun = c.label("", 12, AMBER)
    private val moon = c.label("", 12, ICE)
    private val skyRow = c.row().apply {
        visibility = GONE
        put(sun, 0, WRAP, 1f)
        put(moon, 0, WRAP, 1f, left = 6)
    }
    private val run = c.control("锁定准星并搜索十年", search)
    private val resume = c.control("回到实景", clearAim)
    private val cameraButton = c.control("", requestCamera)
    private val hint = c.label("", 13, WHITE)
    private val radius = c.control("") { editRadius() }
    private val slider = SeekBar(c)
    private val radiusPanel = c.stack()
    var radiusBeforeEdit: Double? = null
        private set
    private val compact = c.resources.configuration.screenHeightDp < 680
    private val shortScreen = c.resources.configuration.screenHeightDp < 600
    var tolerance: Double
        get() = SearchRadius.degrees(slider.progress)
        set(value) { slider.progress = SearchRadius.progress(value) }

    init {
        setBackgroundColor(INK)
        preview.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateFocalLength() }
        addView(preview, MATCH, MATCH)
        addView(target, MATCH, MATCH)
        with(c) {
            header.apply {
                pad(16, 10)
                val bar = row().apply {
                    put(ImageView(c).apply { setImageResource(R.drawable.ic_orbit) }, dp(36), dp(36))
                    put(label("逐曜", 21, WHITE, true).apply {
                        setShadowLayer(5f,0f,2f,Color.BLACK)
                    }, 0, WRAP, 1f, left = 9)
                    put(control("校准", calibrate), WRAP)
                    put(control("说明", help), WRAP, left = 6)
                }
                put(bar)
                put(row().apply {
                    site.textSize = 13f
                    put(site, 0, WRAP, 1f)
                    put(resultsButton, WRAP, left = 8)
                    put(resume, WRAP, left = 8)
                }, top = 6)
            }
            addView(header, LayoutParams(MATCH, WRAP, Gravity.TOP))
            addView(cameraButton, LayoutParams(WRAP, WRAP, Gravity.CENTER).apply {
                bottomMargin = dp(64)
            })
            cameraButton.visibility = GONE
            hint.background = box(GLASS, 14)
            hint.gravity = Gravity.CENTER
            hint.pad(12, 6)
            addView(hint, LayoutParams(WRAP, WRAP, Gravity.CENTER).apply { topMargin = dp(62) })
            addView(lensBar, LayoutParams(dp(48), WRAP, Gravity.START or Gravity.CENTER_VERTICAL))

            dock.apply {
                background = box(GLASS, 23, BORDER)
                // Leave the centre reticle clear on short displays, including system bar insets.
                pad(14, when { shortScreen -> 6; compact -> 10; else -> 16 })
                put(timeRow)
                put(row().apply {
                    fun reading(title: String, display: TextView) = stack().apply {
                        put(label(title, 12, SOFT))
                        put(display, top = 3)
                    }
                    put(reading("方位 · 真北", az), 0, WRAP, 1f)
                    put(reading("仰角", alt), 0, WRAP, 1f)
                    radius.textSize = 13f
                    radius.pad(9, 0)
                    radius.background = box(PANEL,14,0x55ffc573)
                    radius.setTextColor(AMBER)
                    put(radius, WRAP)
                })
                val gap = when { shortScreen -> 2; compact -> 4; else -> 10 }
                put(skyRow, top = gap)
                put(note, top = gap)
                run.selectColor(true)
                run.textSize = 16f
                put(row().apply {
                    val enter = control("手动", manual)
                    enter.selectColor(false)
                    put(enter, WRAP, dp(50))
                    put(run, 0, dp(50), 1f, left = 8)
                }, top = gap + 4)
            }
            fun bottomPanel() = LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply {
                setMargins(dp(14),0,dp(14),dp(if (shortScreen) 6 else 12))
            }
            addView(dock, bottomPanel())
            setupRadiusPanel()
            addView(radiusPanel, bottomPanel())
            paint(null, null, null, false)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (hint.isVisible && hint.bottom > dock.top) {
            hint.offsetTopAndBottom(header.bottom + context.dp(4) - hint.top)
        }
        val panel = if (radiusPanel.isVisible) radiusPanel else dock
        target.setGuideBounds(header.bottom, panel.top, if (lensBar.isVisible) lensBar.height else 0)
    }

    fun showLenses(options: List<LensChoice>, selected: LensChoice, choose: (LensChoice) -> Unit) {
        hideLenses()
        if (options.size < 2) return
        val buttons = context.stack()
        for (option in options) {
            val active = option == selected
            val button = context.control(option.label) { if (!active) choose(option) }.apply {
                isSelected = active
                contentDescription = if (option.zoom == 1f) "后置镜头 ${option.label}" else option.label
                val inset = context.dp(LENS_INSET_DP + 2)
                background = InsetDrawable(context.box(if (active) 0xbfffc573.toInt() else Color.TRANSPARENT, 14),
                    inset, 0, inset, 0)
                foreground = InsetDrawable(foreground, inset, 0, inset, 0)
                stateListAnimator = null
                elevation = 0f
                minHeight = 0
                minimumHeight = 0
                pad(LENS_INSET_DP + 2, 0)
                includeFontPadding = false
                letterSpacing = 0f
                maxLines = 2
                setAutoSizeTextTypeUniformWithConfiguration(7, if (option.zoom == 1f) 11 else 10, 1,
                    TypedValue.COMPLEX_UNIT_DIP)
                setTextColor(if (active) INK else 0xeef3f8fc.toInt())
                if (!active) setShadowLayer(2f, 0f, 1f, Color.BLACK)
                if (active) typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            buttons.put(button, MATCH, context.dp(LENS_ROW_DP))
        }
        lensBar.addView(buttons, MATCH, WRAP)
        val rows = if (compact) 3 else 4
        lensBar.layoutParams.height = context.dp(4) + context.dp(LENS_ROW_DP) * minOf(options.size, rows)
        lensBar.visibility = VISIBLE
        lensBar.post { lensBar.scrollTo(0, context.dp(LENS_ROW_DP) * (options.indexOf(selected) - rows / 2)) }
    }

    fun hideLenses() {
        lensBar.visibility = GONE
        lensBar.removeAllViews()
    }

    fun setLens(choice: LensChoice?, size: android.util.Size? = null) {
        lens = choice
        sensorFocalPx = choice?.sensorFocalPx(size?.width ?: 0, size?.height ?: 0)
        updateFocalLength()
    }

    fun updateFocalLength() {
        val camera = lens
        if (camera == null || preview.previewStreamState.value != PreviewView.StreamState.STREAMING) {
            target.focalPixels = null
            return
        }
        // CameraX maps sensor pixels through the stream crop, display rotation and FILL_CENTER.
        val focal = runCatching {
            val sensor = sensorFocalPx ?: return@runCatching null
            preview.sensorToViewTransform?.mapRadius(sensor)
        }.getOrNull()
        target.focalPixels = focal?.takeIf { it.isFinite() && it > 0f }
            ?: estimatedFocal(maxOf(preview.width, preview.height), camera.ratio)
    }

    fun showTime(previewMs: Long?, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()) {
        ruler.show(previewMs, nowMs, zone)
        val previewing = previewMs != null
        if (nowButton.isEnabled == previewing) return
        nowButton.isEnabled = previewing
        nowButton.alpha = if (previewing) 1f else .55f
        nowButton.setTextColor(if (previewing) AMBER else WHITE)
    }

    fun showSky(sky: LiveSky?) {
        target.sky = sky
        skyRow.visibility = if (sky == null) GONE else VISIBLE
        if (sky == null) return
        fun Aim.angles() = "${az.dec(1)}° / ${if (alt > 0) "+" else ""}${alt.dec(1)}°"
        val solar = "太阳  ${sky.sun.angles()}"
        val lunar = "月亮  ${sky.moon.angles()}"
        if (sun.text != solar) sun.text = solar
        if (moon.text != lunar) moon.text = lunar
    }

    fun cameraIssue(issue: String?) {
        cameraButton.text = issue
        cameraButton.isVisible = issue != null && !radiusPanel.isVisible
    }

    private fun setupRadiusPanel() = with(context) {
        val value = label("", 16, AMBER, true).apply { gravity = Gravity.CENTER }
        val rangeText = getString(R.string.radius_range, SearchRadius.degrees(0).toString(),
            SearchRadius.degrees(SearchRadius.LAST_PROGRESS).toString())
        val range = label(rangeText, 12, SOFT).apply { gravity = Gravity.CENTER }
        fun step(symbol: String, delta: Int) = control(symbol) { slider.incrementProgressBy(delta) }.apply {
            contentDescription = if (delta < 0) "减小中心偏差" else "增大中心偏差"
            textSize = 20f
            pad(0)
        }
        val minus = step("−", -1)
        val plus = step("+", 1)
        slider.apply {
            max = SearchRadius.LAST_PROGRESS
            keyProgressIncrement = 1
            thumbTintList = ColorStateList.valueOf(AMBER)
            progressTintList = ColorStateList.valueOf(AMBER)
            progressBackgroundTintList = ColorStateList.valueOf(0x665f8199)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    val degrees = SearchRadius.degrees(progress)
                    target.tolerance = degrees
                    val angle = degrees.toString()
                    radius.text = getString(R.string.radius_button, angle)
                    value.text = getString(R.string.radius_value, angle)
                    bar.contentDescription = value.text
                    minus.isEnabled = progress > 0
                    plus.isEnabled = progress < bar.max
                }

                override fun onStartTrackingTouch(bar: SeekBar) { radiusPanel.alpha = .5f }
                override fun onStopTrackingTouch(bar: SeekBar) { radiusPanel.alpha = 1f }
            })
        }
        tolerance = SearchRadius.DEFAULT
        radiusPanel.apply {
            visibility = GONE
            background = box(GLASS, 23, BORDER)
            pad(12, 10)
            put(row().apply {
                put(control("取消") { closeRadius() }, WRAP)
                put(stack().apply { put(value); put(range, top = 2) }, 0, WRAP, 1f)
                put(control("完成") { closeRadius(cancel = false) }.apply { selectColor(true) }, WRAP)
            })
            put(row().apply {
                put(minus, dp(44), dp(44))
                put(slider, 0, dp(48), 1f)
                put(plus, dp(44), dp(44))
            }, top = 4)
        }
    }

    fun editRadius(original: Double = tolerance) {
        radiusBeforeEdit = original
        dock.visibility = GONE
        radiusPanel.visibility = VISIBLE
        updateOverlays()
    }

    fun closeRadius(cancel: Boolean = true): Boolean {
        val original = radiusBeforeEdit ?: return false
        if (cancel) tolerance = original
        radiusBeforeEdit = null
        radiusPanel.alpha = 1f
        radiusPanel.visibility = GONE
        dock.visibility = VISIBLE
        updateOverlays()
        return true
    }

    private fun updateOverlays() {
        val editing = radiusPanel.isVisible
        target.visibility = if (lastManualAim == null || editing) VISIBLE else INVISIBLE
        hint.isVisible = !editing && hint.text.isNotEmpty()
        cameraButton.isVisible = !editing && cameraButton.text.isNotEmpty()
    }

    fun paint(data: Reading?, pose: Pose?, manualAim: Aim?, trimmed: Boolean) {
        val location = data?.site
        val fixed = manualAim != null
        val direction = manualAim ?: location?.let { pose?.aim }
        val ready = direction != null && direction.alt in ALTITUDE_RANGE && location != null
        target.pose = if (fixed) null else pose
        target.bearing = if (fixed) null else direction?.az

        // The HUD and search use the latest pose. Only sample the two numeric readouts at 2 Hz.
        val now = SystemClock.uptimeMillis()
        val previous = lastReading
        val modeChanged = lastManualAim != manualAim || trimmed != lastTrimmed || hasReadout != (direction != null)
        if (modeChanged || (!fixed && direction != null && now >= nextReadout)) {
            hasReadout = direction != null
            nextReadout = now + READOUT_MS
            val bearing = direction?.az?.deg() ?: "—"
            val elevation = direction?.alt?.deg() ?: "—"
            if (az.text != bearing) az.text = bearing
            if (alt.text != elevation) alt.text = elevation
        }
        if (!modeChanged && lastReady == ready && previous?.locationNote == data?.locationNote &&
            previous?.accuracyM == data?.accuracyM && previous?.site == location &&
            previous?.sensorNote == data?.sensorNote) return
        lastReading = data
        lastManualAim = manualAim
        lastReady = ready
        lastTrimmed = trimmed
        val via = data?.locationNote ?: "等待机位"
        val accuracy = data?.accuracyM?.let { "  ±${it.roundToIntSafe()} m" } ?: ""
        val status = if (location == null) via else "$via$accuracy"
        if (site.text != status) site.text = status
        resume.visibility = if (fixed) VISIBLE else GONE
        timeRow.visibility = if (!fixed && location != null) VISIBLE else GONE
        // Keep the middle of the live image clear for low-altitude markers.
        val info = when {
            fixed -> "手动角度 · 实景瞄准已暂停"
            direction != null && direction.alt !in ALTITUDE_RANGE -> "仰角超出范围，请检查修正量"
            location == null -> "等待定位，或点「手动」输入机位"
            !ready -> "对准目标，或点「手动」输入"
            else -> null
        }
        if (hint.text != info.orEmpty()) hint.text = info
        updateOverlays()
        val coords = location?.let { "${it.lat.dec(4)}, ${it.lon.dec(4)}" }
        val state = if (fixed) "指定角度" else data?.sensorNote ?: "准备中"
        val message = listOfNotNull(coords, state, if (trimmed && !fixed) "已修正" else null).joinToString("  ·  ")
        if (note.text != message) note.text = message
        run.isEnabled = ready
        run.alpha = if (ready) 1f else .55f
        val action = when {
            location == null -> "缺少定位数据"
            fixed -> "搜索未来十年"
            else -> "锁定准星并搜索十年"
        }
        if (run.text != action) run.text = action
    }

    private fun Float.roundToIntSafe() = if (isFinite()) Math.round(this) else 0
}
