package io.github.kagamir.skytrace

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/** Approximate a 65° long-edge field of view when the camera lacks lens metadata. */
internal fun estimatedFocal(longEdge: Int, zoom: Float = 1f) =
    (longEdge * zoom / (2 * tan(Math.toRadians(32.5)))).toFloat()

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
    enum class Edge { LEFT, RIGHT, TOP, BOTTOM }
    data class Guide(val point: Point, val edge: Edge? = null)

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

    /** Intersect the level plane with a fixed display column, even when the line is off screen. */
    fun horizonY(x: Float): Float {
        val offset = focal * sp + x * cp * sr
        val slope = cp * cr
        if (abs(slope) < 1e-8) return when {
            abs(offset) < 1e-8 -> 0f
            offset < 0 -> -halfH.toFloat()
            else -> halfH.toFloat()
        }
        return (offset / slope).coerceIn(-halfH, halfH).toFloat()
    }

    fun marker(body: Aim): Point? = guide(body)?.takeIf { it.edge == null }?.point

    /** Keep the screen-space direction before dividing by depth, so rear targets never mirror. */
    fun guide(body: Aim): Guide? {
        if (body.alt !in ALTITUDE_RANGE || !body.az.isFinite() || cp < 0.0) return null
        val delta = Math.toRadians(body.az - az)
        val alt = Math.toRadians(body.alt)
        val forward = cos(alt) * cos(delta)
        val depth = cp * forward + sp * sin(alt)
        val right = cos(alt) * sin(delta)
        val down = sp * forward - cp * sin(alt)
        val x = right * cr - down * sr
        val y = right * sr + down * cr
        if (depth > 1e-8 && abs(x) * focal <= halfW * depth && abs(y) * focal <= halfH * depth) {
            return Guide(Point((focal * x / depth).toFloat(), (focal * y / depth).toFloat()))
        }
        // At the exact antipode both turns are equally short. Pick a deterministic side.
        if (abs(x) < 1e-8 && abs(y) < 1e-8) return Guide(Point(halfW.toFloat(), 0f), Edge.RIGHT)
        val horizontal = if (depth > 1e-8) abs(x) * focal > halfW * depth
            else abs(x) * halfH >= abs(y) * halfW
        return if (horizontal) {
            val edgeY = (y * halfW / abs(x)).coerceIn(-halfH, halfH)
            Guide(Point(Math.copySign(halfW, x).toFloat(), edgeY.toFloat()), if (x < 0) Edge.LEFT else Edge.RIGHT)
        } else {
            val edgeX = (x * halfH / abs(y)).coerceIn(-halfW, halfW)
            Guide(Point(edgeX.toFloat(), Math.copySign(halfH, y).toFloat()), if (y < 0) Edge.TOP else Edge.BOTTOM)
        }
    }
}
