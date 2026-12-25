package io.github.kagamir.skytrace

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Roll in degrees, positive when the right edge of the device is raised. */
internal data class Pose(val aim: Aim, val roll: Double)

internal data class LiveSky(val sun: Aim, val moon: Aim) {
    companion object {
        fun at(site: Site, timeMs: Long) = LiveSky(
            SkySearch.position(TargetBody.SUN, site, timeMs),
            SkySearch.position(TargetBody.MOON, site, timeMs)
        )
    }
}

/** Rectilinear rear camera. Coordinates start at the reticle, positive right and down. */
internal class SkyProjection(
    pose: Pose, private val focal: Double, width: Double, height: Double, displayQuarterTurns: Int = 0
) {
    data class Point(val x: Float, val y: Float)
    data class Line(val start: Point, val end: Point)

    private val halfW = width / 2
    private val halfH = height / 2
    private val az = pose.aim.az
    private val pitch = Math.toRadians(pose.aim.alt)
    // Sensor axes stay in the device's natural orientation. Account for display rotation once.
    private val roll = Math.toRadians(pose.roll - 90.0 * displayQuarterTurns)
    private val cp = cos(pitch)
    private val sp = sin(pitch)
    private val cr = cos(roll)
    private val sr = sin(roll)

    private fun rotate(x: Double, y: Double) =
        Point((x * cr - y * sr).toFloat(), (x * sr + y * cr).toFloat())

    fun horizon(): Line? {
        if (cp < 1e-8) return null
        // All horizontal rays project to y = f tan(pitch) before roll.
        val y = focal * sp / cp
        if (abs(y) > halfW * abs(sr) + halfH * abs(cr)) return null
        val length = hypot(halfW, halfH)
        return Line(rotate(-length, y), rotate(length, y))
    }

    fun marker(body: Aim): Point? {
        if (body.alt !in ALTITUDE_RANGE || cp < 0.0) return null
        val delta = Math.toRadians(body.az - az)
        val alt = Math.toRadians(body.alt)
        val forward = cos(alt) * cos(delta)
        val depth = cp * forward + sp * sin(alt)
        if (depth <= 1e-8) return null
        val x = cos(alt) * sin(delta)
        val y = sp * forward - cp * sin(alt)
        val p = rotate(focal * x / depth, focal * y / depth)
        return p.takeIf { abs(it.x) <= halfW && abs(it.y) <= halfH }
    }
}
