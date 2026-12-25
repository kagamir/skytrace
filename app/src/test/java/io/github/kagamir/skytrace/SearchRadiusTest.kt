package io.github.kagamir.skytrace

import java.time.Instant
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRadiusTest {
    @Test fun sliderIsLinearAndAllStopsRoundTrip() {
        assertEquals(0.1, SearchRadius.degrees(0), 0.0)
        assertEquals(20.0, SearchRadius.degrees(SearchRadius.LAST_PROGRESS), 0.0)
        assertEquals(20.0, SearchRadius.degrees(SearchRadius.LAST_PROGRESS + 1), 0.0)
        assertEquals(SearchRadius.LAST_PROGRESS, SearchRadius.progress(20.05))
        for (step in 0..SearchRadius.LAST_PROGRESS) {
            val degrees = SearchRadius.degrees(step)
            assertEquals(0.1 + step * 0.05, degrees, 1e-12)
            assertEquals(step, SearchRadius.progress(degrees))
        }
        for (old in listOf(0.1, 0.25, 0.5, 1.0, 2.0, 3.0, 10.0)) {
            assertEquals(old, SearchRadius.degrees(SearchRadius.progress(old)), 0.0)
        }
    }

    @Test fun searchBoundaryProjectsToTheRingAtAnyRollOrElevation() {
        // Cross north and include a downward aim and a near-zenith aim.
        val cases = listOf(
            Aim(359.8, 0.0) to Aim(0.3, 0.0),
            Aim(15.0, -10.0) to Aim(15.0, 0.0),
            Aim(15.0, -15.0) to Aim(15.0, 5.0),
            Aim(180.0, -40.0) to Aim(187.0, -45.0),
            Aim(110.0, 89.8) to Aim(290.0, 89.7)
        )
        for ((aim, body) in cases) {
            val distance = SkySearch.separation(aim, body)
            for (roll in listOf(0.0, 24.0, 90.0)) {
                val projection = SkyProjection(Pose(aim, roll), 800.0, 1080.0, 1920.0)
                val point = requireNotNull(projection.marker(body))
                assertEquals(hypot(point.x, point.y), SearchRadius.projected(800f, distance), 1e-4f)
            }
        }
    }

    @Test fun zoomScalesEvenVerySmallOrOffscreenRings() {
        val main = estimatedFocal(1600)
        val tele = estimatedFocal(1600, 3f)
        assertEquals(800f, SearchRadius.projected(main, 32.5), 1e-3f)
        for (angle in listOf(0.1, SearchRadius.DEFAULT, 3.0, 10.0, 20.0)) {
            assertEquals(3 * SearchRadius.projected(main, angle), SearchRadius.projected(tele, angle), 1e-3f)
        }
        assertTrue(SearchRadius.projected(250f, 0.1) < 1f)
        assertTrue(SearchRadius.projected(tele, 10.0) > 540f)
    }

    @Test fun lastSliderStepFindsTheSunJustInsideTwentyDegrees() {
        val site = Site(25.0, 121.5, 0.0)
        val time = Instant.parse("2026-12-25T04:00:00Z").toEpochMilli()
        val sun = SkySearch.position(TargetBody.SUN, site, time)
        fun includesSun(offset: Double, progress: Int): Boolean {
            val aim = sun.copy(alt = sun.alt - offset)
            val radius = SearchRadius.degrees(progress)
            return SkySearch.search(site, aim, radius, time, time + 1000).any { it.body == TargetBody.SUN }
        }
        val last = SearchRadius.LAST_PROGRESS
        assertTrue(!includesSun(19.975, last - 1))
        assertTrue(includesSun(19.975, last))
        assertTrue(!includesSun(20.025, last))
    }
}
