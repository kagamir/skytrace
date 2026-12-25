package io.github.kagamir.skytrace

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

internal data class Reading(
    val pose: Pose?,
    val site: Site?,
    val accuracyM: Float?,
    val compassAccuracy: Int,
    val declination: Double?,
    val locationNote: String,
    val sensorNote: String,
    val searching: Boolean = false
) {
    // Without a site, pitch and roll are usable but heading is still magnetic.
    val aim: Aim? get() = if (declination != null) pose?.aim else null
}

/** Android's row-major rotation matrix maps device axes to magnetic east, north, up. */
internal class Sightline {
    private var east = 0.0
    private var north = 0.0
    private var up = 0.0
    private var rightEast = 0.0
    private var rightNorth = 0.0
    private var rightUp = 0.0
    private var previousNs: Long? = null

    fun reset() {
        previousNs = null
    }

    fun update(matrix: FloatArray, timeNs: Long) {
        // Back-camera optical axis is -Z. Rotating the screen around Z leaves it unchanged.
        val x = -matrix[2].toDouble()
        val y = -matrix[5].toDouble()
        val z = -matrix[8].toDouble()
        val rx = matrix[0].toDouble()
        val ry = matrix[3].toDouble()
        val rz = matrix[6].toDouble()
        if (x * x + y * y + z * z !in 0.9..1.1 || rx * rx + ry * ry + rz * rz !in 0.9..1.1) return

        // Blend both axes together to keep roll and aim in sync across true north.
        val dt = previousNs?.let { (timeNs - it) / 1e9 }
        if (dt != null && dt <= 0) return
        val alignment = minOf(x * east + y * north + z * up, rx * rightEast + ry * rightNorth + rz * rightUp)
        val alpha = if (dt == null || dt > 0.5 || alignment < 0.9) {
            1.0
        } else {
            // Keep 100 ms of smoothing at rest, approaching 20 ms during a pan or roll.
            val motion = (1.0 - alignment).coerceAtLeast(0.0) / ONE_DEGREE_GAP
            val timeConstant = 0.020 + 0.080 / (1.0 + motion)
            1.0 - exp(-dt / timeConstant)
        }
        east += alpha * (x - east)
        north += alpha * (y - north)
        up += alpha * (z - up)
        // Keep the device's right axis as well. The optical axis alone loses roll.
        rightEast += alpha * (rx - rightEast)
        rightNorth += alpha * (ry - rightNorth)
        rightUp += alpha * (rz - rightUp)
        previousNs = timeNs
    }

    fun aim(declination: Double, nowNs: Long): Aim? {
        val age = nowNs - (previousNs ?: return null)
        if (age > 2_000_000_000L) return null
        val horizontal = hypot(east, north)
        val bearing = Math.toDegrees(atan2(east, north)) + declination
        val azimuth = if (horizontal < 1e-8) 0.0 else (bearing + 360.0) % 360.0
        return Aim(azimuth, Math.toDegrees(atan2(up, horizontal)))
    }

    fun pose(declination: Double, nowNs: Long): Pose? {
        val aim = aim(declination, nowNs) ?: return null
        // Project device right onto the level right/up basis, even at the zenith.
        val a = Math.toRadians(aim.az - declination)
        val h = Math.toRadians(aim.alt)
        val right = rightEast * cos(a) - rightNorth * sin(a)
        val vertical = rightUp * cos(h) - (rightEast * sin(a) + rightNorth * cos(a)) * sin(h)
        return Pose(aim, Math.toDegrees(atan2(vertical, right)))
    }

    private companion object {
        val ONE_DEGREE_GAP = 1.0 - cos(Math.toRadians(1.0))
    }
}

/** Called by the activity on the main thread. Only requests foreground GNSS updates. */
internal class FieldSensors(context: Context, private val onReading: (Reading) -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val locations = app.getSystemService(LocationManager::class.java)
    private val sightline = Sightline()
    private val rotation = FloatArray(9)
    private val acceleration = FloatArray(3)
    private val magnetic = FloatArray(3)
    private var running = false
    private var hasSensor = false
    private var fallback = false
    private var lastAccelNs = 0L
    private var lastMagNs = 0L
    private var quality = SensorManager.SENSOR_STATUS_UNRELIABLE
    private val frames = Choreographer.getInstance()
    private var framePending = false
    private val poseFrame = Choreographer.FrameCallback {
        framePending = false
        emit()
    }

    private var fixedSite: Site? = null
    private var fromSearch = false
    private var fix: Location? = null
    private var site: Site? = null
    private var declination: Double? = null
    private var precise = false
    private var gpsEnabled = false
    private var gpsNote = "等待定位"

    private val listener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
            if (sensor.type != Sensor.TYPE_ACCELEROMETER) quality = accuracy
        }

        override fun onSensorChanged(event: SensorEvent) {
            if (!running) return
            if (!fallback) {
                if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
                SensorManager.getRotationMatrixFromVector(rotation, event.values)
                quality = event.accuracy
                // Report poor estimated heading accuracy even if the vendor claims calibration.
                val uncertainty = event.values.getOrNull(4) ?: -1f
                if (uncertainty > Math.toRadians(10.0)) {
                    quality = minOf(quality, SensorManager.SENSOR_STATUS_ACCURACY_LOW)
                }
            } else {
                when (event.sensor.type) {
                    Sensor.TYPE_ACCELEROMETER -> {
                        event.values.copyInto(acceleration, endIndex = 3)
                        lastAccelNs = event.timestamp
                    }
                    Sensor.TYPE_MAGNETIC_FIELD -> {
                        event.values.copyInto(magnetic, endIndex = 3)
                        quality = event.accuracy
                        lastMagNs = event.timestamp
                    }
                    else -> return
                }
                if (minOf(lastAccelNs, lastMagNs) == 0L ||
                    event.timestamp - minOf(lastAccelNs, lastMagNs) > 500_000_000L ||
                    !SensorManager.getRotationMatrix(rotation, null, acceleration, magnetic)
                ) return
            }
            sightline.update(rotation, event.timestamp)
            // Filter at the sensor rate, then publish the latest pose once per display frame.
            if (!framePending) {
                framePending = true
                frames.postFrameCallback(poseFrame)
            }
        }
    }

    private fun register(type: Int): Boolean {
        val manager = sensors ?: return false
        val sensor = manager.getDefaultSensor(type) ?: return false
        return manager.registerListener(listener, sensor, maxOf(sensor.minDelay, SAMPLE_PERIOD_US), main)
    }

    private fun startSensors() {
        sensors?.unregisterListener(listener)
        sightline.reset()
        quality = SensorManager.SENSOR_STATUS_UNRELIABLE
        lastAccelNs = 0L
        lastMagNs = 0L
        fallback = !register(Sensor.TYPE_ROTATION_VECTOR)
        hasSensor = !fallback || (register(Sensor.TYPE_ACCELEROMETER) && register(Sensor.TYPE_MAGNETIC_FIELD))
        if (!hasSensor) sensors?.unregisterListener(listener)
    }

    private val gps = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!running || fixedSite != null || location.latitude !in -90.0..90.0 ||
                location.longitude !in -180.0..180.0 || ageMs(location) > MAX_FIX_AGE_MS
            ) return
            if ((fix?.elapsedRealtimeNanos ?: 0L) > location.elapsedRealtimeNanos) return
            fix = location
            val height = if (location.hasAltitude() && location.altitude.isFinite()) location.altitude else 0.0
            setSite(Site(location.latitude, location.longitude, height))
            emit()
        }

        override fun onProviderEnabled(provider: String) {
            if (!running || fixedSite != null) return
            gpsEnabled = true
            gpsNote = "搜星中，请移至室外"
            emit()
        }

        override fun onProviderDisabled(provider: String) {
            if (!running || fixedSite != null) return
            gpsEnabled = false
            gpsNote = "请开启系统定位"
            fix = null
            setSite(null)
            emit()
        }

        @Deprecated("Required before Android 11")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private fun ageMs(location: Location) =
        (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L

    private fun setSite(value: Site?) {
        site = value
        declination = value?.let {
            GeomagneticField(
                it.lat.toFloat(), it.lon.toFloat(), it.height.toFloat(), System.currentTimeMillis()
            ).declination.toDouble()
        }
    }

    private fun stopGps() {
        gpsEnabled = false
        try {
            locations?.removeUpdates(gps)
        } catch (_: SecurityException) {
            // A one-time location grant can be revoked while the activity is paused.
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        stopGps()
        fix = null
        setSite(fixedSite)
        if (fixedSite != null) return
        precise = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!precise && app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            gpsNote = "请授权定位或手动输入"
            return
        }
        val manager = locations
        val provider = LocationManager.GPS_PROVIDER
        gpsNote = "无 GPS，请手动输入"
        if (manager == null) return
        try {
            if (provider !in manager.allProviders) return
            val enabled = manager.isProviderEnabled(provider)
            gpsNote = when {
                !enabled -> "请开启系统定位"
                !precise -> "仅有大致位置权限"
                else -> "搜星中，请移至室外"
            }
            manager.requestLocationUpdates(provider, 2_000L, 0f, gps, main.looper)
            gpsEnabled = enabled
            if (enabled) manager.getLastKnownLocation(provider)?.let(gps::onLocationChanged)
        } catch (_: SecurityException) {
            gpsEnabled = false
            gpsNote = "请授权精确位置"
        } catch (_: IllegalArgumentException) {
            gpsEnabled = false
            gpsNote = "GPS 不可用"
        }
    }

    private fun emit() {
        if (!running) return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val age = fix?.let(::ageMs) ?: 0L
        if (age > MAX_FIX_AGE_MS) {
            fix = null
            setSite(null)
        }
        val accuracy = fix?.takeIf { it.hasAccuracy() }?.accuracy
        val locationNote = when {
            fixedSite != null -> if (fromSearch) "搜索机位" else "手动机位"
            fix == null -> gpsNote
            age >= 120_000L -> "旧定位 · ${age / 60_000} 分钟前"
            !precise || accuracy == null || accuracy > 50f -> "大致位置"
            else -> "GPS 已定位"
        }
        val pose = sightline.pose(declination ?: 0.0, nowNs)
        val sensorNote = when {
            !hasSensor -> "无方向传感器，请手动输入"
            site == null -> "等待机位"
            pose == null -> "等待方向数据"
            quality <= SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "精度低，请绕 8 字校准"
            fallback -> "磁力计 · 真北"
            else -> "真北"
        }
        onReading(Reading(pose, site, accuracy, quality, declination, locationNote, sensorNote,
            searching = gpsEnabled && site == null))
    }

    // Expire old data even when the phone stops reporting sensor or location events.
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running) return
            emit()
            if (running) main.postDelayed(this, 2_000L)
        }
    }

    fun start() {
        if (running) return
        running = true
        startSensors()
        startGps()
        watchdog.run()
    }

    fun stop() {
        running = false
        main.removeCallbacks(watchdog)
        frames.removeFrameCallback(poseFrame)
        framePending = false
        sensors?.unregisterListener(listener)
        stopGps()
    }

    fun refresh() {
        if (!running) return
        startGps()
        emit()
    }

    fun setFixedSite(site: Site?, fromSearch: Boolean) {
        fixedSite = site
        this.fromSearch = fromSearch
        refresh()
    }

    private companion object {
        const val SAMPLE_PERIOD_US = 1_000_000 / 120
        const val MAX_FIX_AGE_MS = 900_000L
    }
}
