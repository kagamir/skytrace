package io.github.kagamir.skytrace

import java.time.Instant
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyProjectionTest {
    private fun view(az: Double = 0.0, alt: Double = 0.0, roll: Double = 0.0) =
        SkyProjection(Pose(Aim(az, alt), roll), 500.0, 400.0, 800.0)

    private fun offset(degrees: Double) = 500 * tan(Math.toRadians(degrees))

    @Test fun reticleAndNorthCrossing() {
        val p = view(359.0, 0.0)
        val centre = requireNotNull(p.marker(Aim(359.0, 0.0)))
        assertEquals(0f, centre.x, 1e-4f)
        assertEquals(0f, centre.y, 1e-4f)
        assertEquals(offset(2.0), p.marker(Aim(1.0, 0.0))!!.x.toDouble(), 1e-4)
        assertEquals(-offset(5.0), p.marker(Aim(359.0, 5.0))!!.y.toDouble(), 1e-4)
    }

    @Test fun pitchAndRollTransformTheHorizonAndBodiesTogether() {
        val up = view(alt = 10.0)
        assertEquals(offset(10.0), up.horizon()!!.start.y.toDouble(), 1e-4)
        assertEquals(-offset(10.0), view(alt = -10.0).horizon()!!.end.y.toDouble(), 1e-4)
        val rolled = view(alt = 10.0, roll = 90.0)
        val line = requireNotNull(rolled.horizon())
        assertEquals(-offset(10.0), line.start.x.toDouble(), 1e-4)
        assertEquals(line.start.x, line.end.x, 1e-4f)
        val body = requireNotNull(rolled.marker(Aim(5.0, 0.0)))
        assertEquals(line.start.x, body.x, 1e-4f)
        assertTrue(body.y > 0)
        assertTrue(rolled.marker(Aim(0.0, 18.0))!!.x > 0)
    }

    @Test fun markersBelowZeroFollowTheReticleAndRoll() {
        val low = Aim(245.0, -1.0)
        val level = view(az = low.az)
        assertEquals(offset(1.0), level.marker(low)!!.y.toDouble(), 1e-4)
        val downhill = view(az = low.az, alt = low.alt)
        assertEquals(0f, downhill.marker(low)!!.y, 1e-4f)
        assertTrue(downhill.horizon()!!.start.y < 0)
        val rolled = view(az = low.az, roll = 90.0)
        assertEquals(-offset(1.0), rolled.marker(low)!!.x.toDouble(), 1e-4)
        val nadir = view(alt = -90.0)
        assertNull(nadir.horizon())
        assertEquals(0f, nadir.marker(Aim(170.0, -90.0))!!.y, 1e-4f)
    }

    @Test fun clipInvalidAnglesBehindCameraAndOutsideCroppedPreview() {
        val p = view()
        assertNull(view(alt = -90.0).marker(Aim(0.0, -90.01)))
        assertNull(view(alt = -95.0).marker(Aim(0.0, -89.0)))
        assertNull(p.marker(Aim(0.0, -39.0)))
        assertNull(p.marker(Aim(180.0, -1.0)))
        assertNull(p.marker(Aim(180.0, 0.0)))
        assertNull(p.marker(Aim(90.0, 0.0)))
        assertNull(p.marker(Aim(22.0, 0.0)))
        assertNull(p.marker(Aim(0.0, 39.0)))
        assertNull(view(alt = 25.0, roll = 90.0).horizon())
        assertNull(view(alt = 90.0).horizon())
        assertNull(view(alt = 95.0).marker(Aim(0.0, 89.0)))
    }

    @Test fun zenithKeepsTheDeviceRightAxis() {
        val sensor = Sightline()
        sensor.update(floatArrayOf(0f, -1f, 0f, -1f, 0f, 0f, 0f, 0f, -1f), 0)
        val pose = requireNotNull(sensor.pose(7.0, 0))
        val p = SkyProjection(pose, 500.0, 400.0, 800.0)
        val right = requireNotNull(p.marker(Aim(187.0, 80.0)))
        assertEquals(offset(10.0), right.x.toDouble(), 1e-4)
        assertEquals(0f, right.y, 1e-4f)
    }

    @Test fun displayRotationCompensatesForDeviceRotation() {
        for (turn in 0..3) {
            val pose = Pose(Aim(0.0, 5.0), turn * 90.0)
            val p = SkyProjection(pose, 500.0, 400.0, 800.0, turn)
            assertEquals(offset(5.0), p.horizon()!!.start.y.toDouble(), 1e-4)
            val marker = requireNotNull(p.marker(Aim(2.0, 10.0)))
            assertTrue(marker.x > 0 && marker.y < 0)
        }
    }

    @Test fun simultaneousPositionsAtARealEclipse() {
        val site = Site(32.725, -97.321, 100.0)
        val sky = LiveSky.at(site, Instant.parse("2024-04-08T18:41:37Z").toEpochMilli())
        val p = view(sky.sun.az, sky.sun.alt)
        val moon = requireNotNull(p.marker(sky.moon))
        assertEquals(0f, moon.x, 0.5f)
        assertEquals(0f, moon.y, 0.5f)
        assertNull(p.horizon())
    }
}
