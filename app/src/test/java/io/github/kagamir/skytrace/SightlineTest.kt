package io.github.kagamir.skytrace

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SightlineTest {
    private val north = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
    private val sight = Sightline()

    @Test fun backCameraAndRoll() {
        sight.update(north, 0L)
        assertEquals(Aim(0.0, 0.0), sight.aim(0.0, 0L))
        assertEquals(0.0, sight.pose(0.0, 0L)!!.roll, 1e-6)
        val landscape = floatArrayOf(0f, -1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f)
        sight.update(landscape, 10L)
        assertEquals(Aim(353.5, 0.0), sight.aim(-6.5, 10L))
        assertEquals(90.0, sight.pose(-6.5, 10L)!!.roll, 1e-6)
    }

    @Test fun elevationAndEastDeclination() {
        val east30 = floatArrayOf(0f, -.5f, -.8660254f, -1f, 0f, 0f, 0f, .8660254f, -.5f)
        sight.update(east30, 0L)
        val aim = requireNotNull(sight.aim(5.0, 0L))
        assertEquals(95.0, aim.az, 1e-6)
        assertEquals(30.0, aim.alt, 1e-5)
        assertEquals(0.0, sight.pose(5.0, 0L)!!.roll, 1e-6)
    }

    private fun level(az: Double): FloatArray {
        val s = sin(Math.toRadians(az)).toFloat()
        val c = cos(Math.toRadians(az)).toFloat()
        return floatArrayOf(c, 0f, -s, -s, 0f, -c, 0f, 1f, 0f)
    }

    @Test fun northCrossingDoesNotSwingThroughSouth() {
        sight.update(level(359.0), 0L)
        sight.update(level(1.0), 100_000_000L)
        val az = requireNotNull(sight.aim(0.0, 100_000_000L)).az
        assertTrue(az in 0.0..0.99)
    }

    @Test fun panAndRollStayWithinThreeDegreesAtNinetyDegreesPerSecond() {
        for (hz in listOf(60, 120)) {
            val rolling = Sightline()
            sight.reset()
            for (i in 0..hz / 2) {
                val t = i * 1_000_000_000L / hz
                val angle = i * 90.0 / hz
                sight.update(level(angle), t)
                val s = sin(Math.toRadians(angle)).toFloat()
                val c = cos(Math.toRadians(angle)).toFloat()
                rolling.update(floatArrayOf(c, -s, 0f, 0f, 0f, -1f, s, c, 0f), t)
                assertEquals(angle, sight.aim(0.0, t)!!.az, 3.0)
                assertEquals(angle, rolling.pose(0.0, t)!!.roll, 3.0)
            }
        }
    }

    @Test fun smallJitterIsStillFilteredAndLateSamplesCannotResetHeading() {
        sight.update(north, 0L)
        for (i in 1..120) {
            val t = i * 1_000_000_000L / 120
            sight.update(level(if (i % 2 == 0) 0.25 else -0.25), t)
            assertEquals(45.0, sight.aim(45.0, t)!!.az, 0.05)
        }
        sight.update(level(120.0), 900_000_000L)
        assertEquals(45.0, sight.aim(45.0, 1_000_000_000L)!!.az, 0.05)
    }

    @Test fun invalidAndExpiredReadings() {
        assertNull(sight.aim(0.0, 0L))
        sight.update(FloatArray(9) { Float.NaN }, 0L)
        assertNull(sight.aim(0.0, 0L))
        sight.update(north, 10L)
        assertNull(sight.aim(0.0, 3_000_000_000L))
        assertNull(sight.pose(0.0, 3_000_000_000L))
        sight.update(north, 3_000_000_010L)
        sight.reset()
        assertNull(sight.aim(0.0, 3_000_000_020L))
    }
}
