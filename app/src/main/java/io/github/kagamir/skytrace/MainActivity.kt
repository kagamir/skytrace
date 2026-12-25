package io.github.kagamir.skytrace

import android.Manifest.permission.*
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraState
import androidx.camera.view.PreviewView
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModel
import java.time.ZoneId
import java.util.concurrent.CancellationException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

private const val CAMERA_TIMEOUT_MS = 8_000L

// Retain the data across configuration changes without putting ten years of passages in a Bundle.
internal class SearchStore : ViewModel() {
    var current: SearchResults? = null
}

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var finder: Finder
    private lateinit var field: FieldSensors
    private val controls = Controls(this)
    private var reading: Reading? = null
    private var manualSite: Site? = null
    private var fixed: Aim? = null
    private var azOffset = 0.0
    private var altOffset = 0.0
    private var camera: ProcessCameraProvider? = null
    private var cameraRequest = 0
    private var activeCamera: CameraInfo? = null
    private var selectedLens: String? = null
    private val unavailableLenses = mutableSetOf<String>()
    private var onScreen = false
    private var activePlan: Plan? = null
    private val searches by viewModels<SearchStore>()
    private var results: Results? = null
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private var task: Future<*>? = null
    private var liveSite: Site? = null
    private var liveTask: Future<*>? = null
    private var previewMs: Long? = null
    private var previewPlan: Plan? = null
    private var skyRequest = 0

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (activePlan == null && onScreen) {
            field.refresh()
            startCamera()
        }
    }

    private fun allowed(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val state = savedInstanceState
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = FrameLayout(this).apply { setBackgroundColor(INK) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        field = FieldSensors(this) { data ->
            reading = data
            render()
        }
        finder = Finder(this, { edit() }, {
            controls.calibrate(reading?.aim, azOffset, altOffset) { a, h ->
                azOffset = a
                altOffset = h
                render()
            }
        }, { controls.help() }, {
            if (allowed(CAMERA)) startCamera() else permissions.launch(arrayOf(CAMERA))
        }, {
            fixed = null
            startCamera()
            render()
        }, ::returnToResults, ::search)
        finder.onTimeChanged = { time ->
            if (time == null && previewPlan != null) {
                watchSky(null, null)
                useSite()
            } else watchSky(liveSite, time)
        }
        finder.preview.previewStreamState.observe(this) { finder.updateFocalLength() }
        if (state != null) {
            if (state.containsKey("previewMs")) previewMs = state.getLong("previewMs")
            selectedLens = state.getString("lens")
            finder.tolerance = state.getDouble("radius", SearchRadius.DEFAULT)
            if (state.containsKey("radiusBeforeEdit")) finder.editRadius(state.getDouble("radiusBeforeEdit"))
            azOffset = state.getDouble("azOffset")
            altOffset = state.getDouble("altOffset")
            state.getDoubleArray("manualSite")?.let { manualSite = Site(it[0],it[1],it[2]) }
            state.getDoubleArray("fixed")?.let { fixed = Aim(it[0],it[1]) }
            useSite(state.getBundle("previewPlan")?.readPlan())
        }
        root.addView(finder, MATCH, MATCH)
        onBackPressedDispatcher.addCallback(this) {
            when {
                activePlan != null -> showFinder()
                finder.closeRadius() -> Unit
                results != null -> returnToResults()
                else -> finish()
            }
        }
        val savedPlan = state?.readPlan()
        val retained = searches.current
        if (retained != null) {
            val page = attachResults(retained)
            if (savedPlan != null) {
                displayResults(page)
            } else {
                page.isVisible = false
                finder.canReturnToResults = true
            }
        } else if (savedPlan != null) {
            begin(savedPlan)
        } else if (state == null && (!allowed(CAMERA) || !allowed(ACCESS_FINE_LOCATION))) {
            permissions.launch(arrayOf(CAMERA, ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        results?.rememberPosition()
        val out = outState
        out.putString("lens", selectedLens)
        previewMs?.let { out.putLong("previewMs", it) }
        out.putDouble("radius",finder.tolerance)
        finder.radiusBeforeEdit?.let { out.putDouble("radiusBeforeEdit", it) }
        out.putDouble("azOffset",azOffset)
        out.putDouble("altOffset",altOffset)
        manualSite?.let { out.putDoubleArray("manualSite",doubleArrayOf(it.lat,it.lon,it.height)) }
        fixed?.let { out.putDoubleArray("fixed",doubleArrayOf(it.az,it.alt)) }
        activePlan?.let { out.savePlan(it) }
        previewPlan?.let { out.putBundle("previewPlan", Bundle().apply { savePlan(it) }) }
        super.onSaveInstanceState(out)
    }

    private fun Bundle.savePlan(plan: Plan) {
        putDoubleArray("plan", doubleArrayOf(plan.site.lat, plan.site.lon, plan.site.height, plan.aim.az, plan.aim.alt))
        putLong("start", plan.start)
        putString("zone", plan.zone.id)
    }

    private fun Bundle.readPlan(): Plan? = getDoubleArray("plan")?.let {
        Plan(Site(it[0], it[1], it[2]), Aim(it[3], it[4]), finder.tolerance, getLong("start"), ZoneId.of(getString("zone")!!))
    }

    override fun onStart() {
        super.onStart()
        onScreen = true
        if (activePlan == null) {
            field.start()
            startCamera()
        }
    }

    override fun onStop() {
        onScreen = false
        field.stop()
        watchSky(null)
        stopCamera()
        super.onStop()
    }

    override fun onDestroy() {
        task?.cancel(true)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun stopCamera() {
        cameraRequest++
        activeCamera?.cameraState?.removeObservers(this)
        activeCamera = null
        finder.setLens(null)
        finder.hideLenses()
        camera?.unbindAll()
        camera = null
        finder.preview.visibility = android.view.View.INVISIBLE
    }

    private fun startCamera() {
        stopCamera()
        finder.cameraIssue(null)
        if (!onScreen || fixed != null || activePlan != null) return
        if (!allowed(CAMERA)) {
            finder.cameraIssue("允许相机 · 或查看说明")
            return
        }
        val ticket = cameraRequest
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            if (ticket == cameraRequest && !isDestroyed) {
                try {
                    val service = provider.get()
                    camera = service
                    bindLens(service, ticket)
                } catch (_: Exception) {
                    stopCamera()
                    finder.cameraIssue("后摄不可用 · 点击重试")
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindLens(service: ProcessCameraProvider, ticket: Int) {
        val catalog = RearLenses(service, unavailableLenses)
        val options = catalog.choices
        val initial = options.firstOrNull { it.key == selectedLens } ?: options.first { it.key == catalog.defaultKey }
        var zoomRequest = 0
        fun current() = ticket == cameraRequest && !isDestroyed

        fun failed(choice: LensChoice) {
            if (!current()) return
            if (choice.key == catalog.defaultKey && zoomRequest > 1) {
                // Rebinding resets zoom to 1×. Only retry a user reset, never an initial bind.
                startCamera()
            } else if (choice.key == catalog.defaultKey) {
                stopCamera()
                finder.cameraIssue("后摄不可用 · 点击重试")
            } else {
                unavailableLenses.add(choice.key)
                selectedLens = choice.fallbackKey
                if (selectedLens == null) {
                    Toast.makeText(this, "该镜头不可用，正在切回主摄", Toast.LENGTH_SHORT).show()
                }
                startCamera()
            }
        }

        finder.preview.visibility = android.view.View.VISIBLE
        try {
            val preview = catalog.preview(initial.lens, finder.preview.surfaceProvider)
            val bound = service.bindToLifecycle(this, catalog.selector(initial.lens), preview)
            activeCamera = bound.cameraInfo
            val size = preview.resolutionInfo?.resolution

            fun select(choice: LensChoice) {
                if (!current()) return
                selectedLens = choice.key
                if (choice.lens != initial.lens) {
                    startCamera()
                    return
                }
                finder.showLenses(options, choice, ::select)
                // CameraX cancels a previous zoom when a new request arrives. Invalidate
                // its callback before setZoomRatio, even when switching back to 1×.
                val request = ++zoomRequest
                if (request == 1 && choice.zoom == 1f && (bound.cameraInfo.zoomState.value?.zoomRatio ?: 1f) == 1f) {
                    finder.setLens(choice, size)
                    return
                }
                try {
                    val zoom = bound.cameraControl.setZoomRatio(choice.zoom)
                    val timeout = Runnable {
                        if (current() && request == zoomRequest && !zoom.isDone) failed(choice)
                    }
                    finder.postDelayed(timeout, CAMERA_TIMEOUT_MS)
                    zoom.addListener({
                        finder.removeCallbacks(timeout)
                        if (current() && request == zoomRequest) {
                            if (runCatching { zoom.get() }.isSuccess) finder.setLens(choice, size)
                            else failed(choice)
                        }
                    }, ContextCompat.getMainExecutor(this))
                } catch (_: Exception) {
                    failed(choice)
                }
            }

            select(initial)
            if (current() && initial.lens.id != catalog.defaultKey) {
                // Some camera HALs advertise a physical output but reject the preview session.
                bound.cameraInfo.cameraState.observe(this) { state ->
                    if (state.error?.type == CameraState.ErrorType.CRITICAL) finder.post { failed(initial) }
                }
                finder.postDelayed({
                    if (current() && finder.preview.previewStreamState.value != PreviewView.StreamState.STREAMING) {
                        failed(initial)
                    }
                }, CAMERA_TIMEOUT_MS)
            }
        } catch (_: Exception) {
            failed(initial)
        }
    }

    private fun currentPose() = reading?.pose?.let { it.copy(aim = it.aim.corrected(azOffset, altOffset)) }

    private fun currentAim() = fixed ?: reading?.site?.let { currentPose()?.aim }

    private fun render() {
        watchSky(if (onScreen && fixed == null && activePlan == null) reading?.site else null)
        finder.paint(reading, currentPose(), fixed, azOffset != 0.0 || altOffset != 0.0)
    }

    // Keep sensor projection independent of the clock. Only live mode needs a periodic job.
    private fun watchSky(site: Site?, selection: Long? = previewMs) {
        if (site == liveSite && selection == previewMs) return
        val request = ++skyRequest
        liveTask?.cancel(false)
        liveSite = site
        previewMs = selection
        if (site == null) {
            finder.showSky(null)
            return
        }
        finder.showTime(selection, zone = previewPlan?.zone ?: ZoneId.systemDefault())
        val update = Runnable {
            val time = selection ?: System.currentTimeMillis()
            val sky = try {
                LiveSky.at(site, time)
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                // A previous calculation can finish after another drag or a return to live mode.
                if (request == skyRequest && !isDestroyed) {
                    if (selection == null) finder.showTime(null, time)
                    finder.showSky(sky)
                }
            }
        }
        liveTask = if (selection == null) worker.scheduleWithFixedDelay(update, 0, 1, TimeUnit.SECONDS)
            else worker.submit(update)
    }

    // Keep the search location and time zone while scrubbing, without changing the user's GPS/manual choice.
    private fun useSite(plan: Plan? = null) {
        previewPlan = plan
        field.setFixedSite(plan?.site ?: manualSite, fromSearch = plan != null)
    }

    private fun previewResult(plan: Plan, item: Passage) {
        val page = results ?: return
        if (activePlan !== plan || isDestroyed) return
        page.rememberPosition()
        page.isVisible = false
        fixed = null
        previewMs = item.timeMs
        useSite(plan)
        resumeFinder()
    }

    private fun returnToResults() {
        val page = results ?: return
        if (activePlan != null) return
        finder.closeRadius()
        displayResults(page)
        if (previewPlan != null) {
            previewMs = null
            useSite()
        }
    }

    private fun edit(plan: Plan? = null) {
        controls.manual(plan?.site ?: reading?.site, plan?.aim ?: fixed, {
            manualSite = null
            fixed = null
            useSite()
            showFinder()
            if (!allowed(ACCESS_FINE_LOCATION)) {
                permissions.launch(arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
            }
        }) { site, aim ->
            manualSite = site
            fixed = aim
            useSite()
            showFinder()
        }
    }

    private fun discardResults() {
        task?.cancel(true)
        task = null
        results?.let { root.removeView(it) }
        results = null
        searches.current = null
    }

    private fun showFinder() {
        discardResults()
        resumeFinder()
    }

    private fun resumeFinder() {
        activePlan = null
        finder.canReturnToResults = results != null
        if (finder.parent == null) root.addView(finder, MATCH, MATCH)
        if (onScreen) {
            field.start()
            startCamera()
        }
        render()
    }

    private fun search() {
        val site = reading?.site ?: return
        val aim = currentAim() ?: return
        if (aim.alt !in ALTITUDE_RANGE) return
        val plan = Plan(site, aim, finder.tolerance, System.currentTimeMillis(), ZoneId.systemDefault())
        if (fixed == null && (reading?.compassAccuracy ?: 0) <= 1) {
            AlertDialog.Builder(this).setTitle("方向精度较低")
                .setMessage("已经记下当前方向。附近的磁场可能影响方位角，建议先校准或改用手动角度。")
                .setNegativeButton("返回校准",null)
                .setPositiveButton("按此方向搜索") { _, _ -> begin(plan) }.show()
        } else begin(plan)
    }

    private fun begin(plan: Plan) {
        discardResults()
        val page = attachResults(SearchResults(plan))
        displayResults(page)
    }

    private fun attachResults(data: SearchResults): Results {
        val plan = data.plan
        val page = Results(this, data, ::showFinder,
            preview = { previewResult(plan, it) }, adjust = { edit(plan) },
            loadYear = { view, year -> loadYear(plan, view, year) })
        searches.current = data
        results = page
        root.addView(page, MATCH, MATCH)
        return page
    }

    private fun displayResults(page: Results) {
        activePlan = page.plan
        field.stop()
        watchSky(null)
        stopCamera()
        root.removeView(finder)
        page.restorePosition()
    }

    private fun loadYear(plan: Plan, results: Results, year: Int) {
        // Finish an in-flight page during preview, but never deliver it to a replacement search.
        fun current() = this.results === results && !isDestroyed
        if (!current()) return
        task = worker.submit {
            try {
                val hits = plan.searchYear(year) { progress ->
                    if (progress % 5 == 0) runOnUiThread {
                        if (current()) results.progress(progress)
                    }
                }
                runOnUiThread { if (current()) results.appendPage(hits) }
            } catch (_: CancellationException) {
                // Back or rotation discarded this request.
            } catch (_: Exception) {
                runOnUiThread { if (current()) results.loadFailed() }
            }
        }
    }
}
