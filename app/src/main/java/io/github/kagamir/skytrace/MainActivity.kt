package io.github.kagamir.skytrace

import android.Manifest.permission.*
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraInfo
import androidx.camera.view.PreviewView
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.time.ZoneId
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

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
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var task: Future<*>? = null
    private var liveSite: Site? = null
    private var liveTask: Future<*>? = null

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
        }, ::search)
        finder.preview.previewStreamState.observe(this) { finder.updateFocalLength() }
        if (state != null) {
            selectedLens = state.getString("lens")
            finder.tolerance = state.getDouble("radius",0.5)
            azOffset = state.getDouble("azOffset")
            altOffset = state.getDouble("altOffset")
            state.getDoubleArray("manualSite")?.let { manualSite = Site(it[0],it[1],it[2]) }
            state.getDoubleArray("fixed")?.let { fixed = Aim(it[0],it[1]) }
            field.setManualSite(manualSite)
        }
        root.addView(finder, MATCH, MATCH)
        onBackPressedDispatcher.addCallback(this) {
            if (activePlan != null) showFinder() else finish()
        }
        val savedPlan = state?.getDoubleArray("plan")
        if (savedPlan != null) {
            begin(Plan(Site(savedPlan[0],savedPlan[1],savedPlan[2]), Aim(savedPlan[3],savedPlan[4]),
                finder.tolerance, state.getLong("start"), ZoneId.of(state.getString("zone")!!)))
        } else if (state == null && (!allowed(CAMERA) || !allowed(ACCESS_FINE_LOCATION))) {
            permissions.launch(arrayOf(CAMERA, ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        val out = outState
        out.putString("lens", selectedLens)
        out.putDouble("radius",finder.tolerance)
        out.putDouble("azOffset",azOffset)
        out.putDouble("altOffset",altOffset)
        manualSite?.let { out.putDoubleArray("manualSite",doubleArrayOf(it.lat,it.lon,it.height)) }
        fixed?.let { out.putDoubleArray("fixed",doubleArrayOf(it.az,it.alt)) }
        activePlan?.let {
            out.putDoubleArray("plan",doubleArrayOf(it.site.lat,it.site.lon,it.site.height,it.aim.az,it.aim.alt))
            out.putLong("start",it.start)
            out.putString("zone",it.zone.id)
        }
        super.onSaveInstanceState(out)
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
        val choice = options.firstOrNull { it.key == selectedLens } ?: options.first { it.key == catalog.defaultKey }
        selectedLens = choice.key
        val isDefault = choice.key == catalog.defaultKey

        fun failed() {
            if (ticket != cameraRequest || isDestroyed) return
            if (isDefault) {
                stopCamera()
                finder.cameraIssue("后摄不可用 · 点击重试")
            } else {
                unavailableLenses.add(choice.key)
                selectedLens = null
                Toast.makeText(this, "该镜头不可用，正在切回主摄", Toast.LENGTH_SHORT).show()
                startCamera()
            }
        }

        finder.preview.visibility = android.view.View.VISIBLE
        finder.showLenses(options, choice) {
            selectedLens = it.key
            startCamera()
        }
        try {
            val preview = catalog.preview(choice.lens, finder.preview.surfaceProvider)
            val bound = service.bindToLifecycle(this, catalog.selector(choice.lens), preview)
            activeCamera = bound.cameraInfo
            val size = preview.resolutionInfo?.resolution
            if (choice.zoom == 1f && (bound.cameraInfo.zoomState.value?.zoomRatio ?: 1f) == 1f) {
                finder.setLens(choice, size)
            } else {
                val zoom = bound.cameraControl.setZoomRatio(choice.zoom)
                zoom.addListener({
                    if (ticket == cameraRequest && !isDestroyed) {
                        try {
                            zoom.get()
                            finder.setLens(choice, size)
                        } catch (_: Exception) {
                            failed()
                        }
                    }
                }, ContextCompat.getMainExecutor(this))
            }
            if (!isDefault) {
                // Some camera HALs advertise a physical output but reject the preview session.
                bound.cameraInfo.cameraState.observe(this) { state ->
                    if (state.error != null) finder.post { failed() }
                }
                finder.postDelayed({
                    if (finder.preview.previewStreamState.value != PreviewView.StreamState.STREAMING) failed()
                }, 8_000L)
            }
        } catch (_: Exception) {
            failed()
        }
    }

    private fun currentPose() = reading?.pose?.let { it.copy(aim = it.aim.corrected(azOffset, altOffset)) }

    private fun currentAim() = fixed ?: reading?.site?.let { currentPose()?.aim }

    private fun render() {
        watchSky(if (onScreen && fixed == null && activePlan == null) reading?.site else null)
        finder.paint(reading, currentPose(), fixed, azOffset != 0.0 || altOffset != 0.0)
    }

    // Reproject on every sensor reading, but calculate both ephemerides just once a second.
    private fun watchSky(site: Site?) {
        if (site == liveSite) return
        liveTask?.cancel(false)
        liveSite = site
        if (site == null) {
            finder.showSky(null)
            return
        }
        liveTask = worker.scheduleWithFixedDelay({
            val sky = try {
                LiveSky.at(site, System.currentTimeMillis())
            } catch (_: Exception) {
                // Clear stale markers and let the next scheduled update retry.
                null
            }
            runOnUiThread {
                if (liveSite === site && !isDestroyed) finder.showSky(sky)
            }
        }, 0, 1, TimeUnit.SECONDS)
    }

    private fun edit(plan: Plan? = null) {
        controls.manual(plan?.site ?: reading?.site, plan?.aim ?: fixed, {
            manualSite = null
            fixed = null
            field.setManualSite(null)
            showFinder()
            if (!allowed(ACCESS_FINE_LOCATION)) {
                permissions.launch(arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION))
            }
        }) { site, aim ->
            manualSite = site
            fixed = aim
            field.setManualSite(site)
            showFinder()
        }
    }

    private fun showFinder() {
        task?.cancel(true)
        task = null
        activePlan = null
        if (finder.parent == null) {
            root.removeAllViews()
            root.addView(finder, MATCH, MATCH)
        }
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
        activePlan = plan
        field.stop()
        watchSky(null)
        stopCamera()
        root.removeAllViews()
        val bar = ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal)
        val percent = label("0%", 30, AMBER, true)
        root.addView(stack().apply {
            gravity = Gravity.CENTER
            pad(32)
            put(percent, WRAP)
            put(label("正在离线计算未来一年的日月轨迹", 16), WRAP, top = 16)
            put(bar, top = 18)
            put(control("取消", ::showFinder), WRAP, top = 18)
        },MATCH,MATCH)
        task = worker.submit {
            try {
                val hits = SkySearch.search(plan.site,plan.aim,plan.radius,plan.start,plan.end) { progress ->
                    runOnUiThread {
                        if (activePlan === plan && !isDestroyed) {
                            bar.progress = progress
                            percent.text = "$progress%"
                        }
                    }
                }
                runOnUiThread {
                    if (activePlan === plan && !isDestroyed) {
                        root.removeAllViews()
                        root.addView(Results(this,plan,hits,::showFinder) { edit(plan) }, MATCH, MATCH)
                    }
                }
            } catch (_: CancellationException) {
                // Back or rotation discarded this request.
            } catch (e: Exception) {
                runOnUiThread {
                    if (activePlan === plan && !isDestroyed) {
                        showFinder()
                        Toast.makeText(this, "计算失败，请检查机位和角度", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}
