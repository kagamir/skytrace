package io.github.kagamir.skytrace

import java.time.Instant
import java.util.concurrent.CancellationException
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SkySearchTest {
    private val fortWorth = Site(32.725, -97.321, 100.0)
    private val eclipse = ms("2024-04-08T18:41:37Z")
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun publishedSolarPosition() {
        // NREL/TP-560-34302, Appendix A. Allow for the differing atmospheric model.
        val sun = SkySearch.position(
            TargetBody.SUN, Site(39.742476, -105.1786, 1830.14), ms("2003-10-17T19:30:30Z")
        )
        assertEquals(194.34024, sun.az, 0.02)
        assertEquals(90 - 50.11162, sun.alt, 0.02)
    }

    @Test fun skyfieldDe421ReferencePositionsAndLunarPhotometry() {
        // JPL DE421 via Skyfield. WGS84 topocentric apparent altaz at 10°C and
        // 1010 mbar, geocentric almanac.moon_phase and fraction_illuminated.
        data class Reference(
            val utc: String, val site: Site, val sun: Aim, val moon: Aim,
            val phase: Double, val fraction: Double
        )
        val samples = listOf(
            Reference(
                "2026-03-23T07:00:00Z", Site(39.9042, 116.4074, 50.0),
                Aim(233.165524, 36.995878), Aim(138.543513, 70.945948), 56.551786, 0.2263450
            ),
            Reference(
                "2026-09-06T01:00:00Z", Site(31.2304, 121.4737, 4.0),
                Aim(112.325562, 42.738443), Aim(266.456122, 67.939763), 292.774471, 0.3080641
            ),
            Reference(
                "2027-01-15T05:30:00Z", Site(-33.8688, 151.2093, 58.0),
                Aim(271.923533, 43.191353), Aim(33.619060, 38.233308), 82.378588, 0.4351182
            ),
            Reference(
                "2027-05-28T13:20:00Z", Site(43.6532, -79.3832, 76.0),
                Aim(94.945330, 37.071707), Aim(214.638099, 32.116296), 269.707235, 0.5039206
            ),
            Reference(
                "2027-10-29T18:30:00Z", Site(19.4326, -99.1332, 2240.0),
                Aim(184.350146, 56.933658), Aim(182.423679, 50.806189), 2.601255, 0.0024264
            ),
            Reference(
                "2027-06-06T11:00:00Z", Site(78.2232, 15.6469, 29.0),
                Aim(181.098918, 34.450017), Aim(152.975305, 35.930913), 22.730870, 0.0395905
            ),
            Reference(
                "2027-03-03T03:20:00Z", Site(29.652, 91.172, 3650.0),
                Aim(125.425472, 35.682452), Aim(197.241155, 31.701780), 301.837678, 0.2376661
            ),
        )
        for (ref in samples) {
            val t = ms(ref.utc)
            val sun = SkySearch.position(TargetBody.SUN, ref.site, t)
            val moon = SkySearch.position(TargetBody.MOON, ref.site, t)
            assertTrue("Sun at ${ref.utc}", SkySearch.separation(sun, ref.sun) < 0.01)
            assertTrue("Moon at ${ref.utc}", SkySearch.separation(moon, ref.moon) < 0.01)
            val hit = SkySearch.search(ref.site, moon, 0.1, t - 1000, t + 1000).single()
            assertEquals(t, hit.timeMs)
            assertEquals(ref.utc, ref.phase, hit.phaseDeg, 0.02)
            assertEquals(ref.utc, ref.fraction, hit.illumination, 0.0001)
        }
    }

    @Test fun totalEclipseRequiresTopocentricMoonAndIncludesDaylightPasses() {
        // US Naval Observatory, Fort Worth TX, 2024-04-08, maximum at 18:41:36.7 UT1.
        val target = Aim(186.2, 64.7)
        val hits = SkySearch.search(fortWorth, target, 0.1, eclipse - 300_000, eclipse + 300_000)
        assertEquals(TargetBody.entries.toSet(), hits.map { it.body }.toSet())
        assertEquals(2, hits.size)
        for (hit in hits) {
            assertTrue(eclipse in hit.startMs..hit.endMs)
            assertEquals(64.7, hit.sunAlt, 0.1)
            assertTrue(hit.illumination < 0.001)
            assertTrue(hit.phaseDeg < 1 || hit.phaseDeg > 359)
        }
    }

    @Test fun pageSplitsAtEntryPeakOrExitMatchOneContinuousScanForBothBodies() {
        val target = Aim(186.2, 64.7)
        val span = eclipse - 300_000..eclipse + 300_000
        val expected = SkySearch.search(fortWorth, target, 0.1, span.first, span.last)
        assertEquals(2, expected.size)
        fun page(range: LongRange) = SkySearch.searchPage(fortWorth, target, 0.1, range, span)
        for (hit in expected) {
            for (split in listOf(hit.startMs, hit.startMs + 1, hit.timeMs, hit.endMs, hit.endMs + 1)) {
                val first = page(span.first until split)
                val second = page(split..span.last)
                assertEquals(expected.filter { it.startMs < split }, first)
                assertEquals(expected.filter { it.startMs >= split }, second)
            }
        }
    }

    @Test fun phaseConventionAndIlluminatedFraction() {
        // USNO primary phase times for December 2024. Pick longitudes with the Moon up.
        for ((date, lon, phase) in listOf(
            Triple("2024-12-08T15:26:00Z", 0.0, 90.0),
            Triple("2024-12-15T09:02:00Z", -90.0, 180.0),
            Triple("2024-12-22T22:18:00Z", 150.0, 270.0)
        )) {
            val t = ms(date)
            val site = Site(0.0, lon, 0.0)
            val aim = SkySearch.position(TargetBody.MOON, site, t)
            val hit = SkySearch.search(site, aim, 0.3, t - 600_000, t + 600_000).single()
            assertEquals(t, hit.timeMs)
            assertEquals(phase, hit.phaseDeg, 0.05)
            assertEquals(if (phase == 180.0) 1.0 else 0.5, hit.illumination, 0.01)
        }
    }

    @Test fun sphericalDistanceAtTheSeamAndZenith() {
        assertEquals(0.2, SkySearch.separation(Aim(359.9, 0.0), Aim(0.1, 0.0)), 1e-10)
        assertEquals(0.0, SkySearch.separation(Aim(37.0, 90.0), Aim(301.0, 90.0)), 1e-10)
        assertEquals(2.0, SkySearch.separation(Aim(0.0, 89.0), Aim(180.0, 89.0)), 1e-10)
    }

    @Test fun subSecondPassBetweenCoarseSamplesAndClippingAtBothEdges() {
        val time = eclipse + 2_645_317L
        val aim = SkySearch.position(TargetBody.MOON, fortWorth, time)
        val hit = SkySearch.search(fortWorth, aim, 0.001, time - 21_654_321, time + 4_321_987).single()
        assertEquals(time, hit.timeMs)
        assertTrue(hit.endMs - hit.startMs in 1L..999L)
        val clipped = SkySearch.search(fortWorth, aim, 0.001, time - 50, time + 20).single()
        assertEquals(time - 50, clipped.startMs)
        assertEquals(time + 20, clipped.endMs)
        assertEquals(time, clipped.timeMs)
        val partial = SkySearch.search(fortWorth, aim, 0.001, time + 20, time + 2000).single()
        assertEquals(time + 20, partial.timeMs)
        assertEquals(hit.endMs, partial.endMs)
    }

    @Test fun summitTargetsRetainEntirelyNegativeSunAndMoonPassages() {
        val summit = Site(25.0, 121.5, 1000.0)
        for ((body, t) in listOf(
            TargetBody.SUN to ms("2026-12-25T09:15:29Z"),
            TargetBody.MOON to ms("2026-12-25T10:30:00Z")
        )) {
            val aim = SkySearch.position(body, summit, t)
            assertTrue(aim.alt in -1.1..-0.9)
            val hit = SkySearch.search(summit, aim, 0.5, t - 900_000, t + 900_000).single()
            assertEquals(body, hit.body)
            assertEquals(t, hit.timeMs)
            assertEquals(aim, hit.position)
            assertTrue(hit.startMs < t && t < hit.endMs)
        }
    }

    @Test fun annualWindowsAreCompleteOrderedAndContinuousAcrossZeroAltitude() {
        val from = ms("2024-01-01T00:00:00Z")
        val until = ms("2025-01-01T00:00:00Z")
        val target = Aim(90.0, 0.0)
        val tolerance = 1.5
        val progress = mutableListOf<Int>()
        val hits = SkySearch.search(fortWorth, target, tolerance, from, until) { progress.add(it) }
        assertEquals(0, progress.first())
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
        assertTrue(hits.zipWithNext().all { (a, b) -> a.timeMs <= b.timeMs })

        // Independent cone membership test: dot with the due-east unit vector.
        val limit = cos(Math.toRadians(tolerance))
        fun inside(body: TargetBody, t: Long): Boolean {
            val p = SkySearch.position(body, fortWorth, t)
            return cos(Math.toRadians(p.alt)) * sin(Math.toRadians(p.az)) >= limit
        }
        for (body in TargetBody.entries) {
            val events = hits.filter { it.body == body }
            assertTrue(events.any {
                SkySearch.position(body, fortWorth, it.startMs).alt < 0 &&
                    SkySearch.position(body, fortWorth, it.endMs).alt > 0
            })
            assertTrue(events.zipWithNext().all { (a, b) -> a.endMs < b.startMs })
            for (hit in events) {
                assertTrue(hit.timeMs in hit.startMs..hit.endMs)
                assertTrue(inside(body, hit.startMs) && inside(body, hit.endMs))
                assertTrue(!inside(body, hit.startMs - 1) && !inside(body, hit.endMs + 1))
                assertTrue(hit.errorDeg <= tolerance)
            }
            // Check each five-minute sample of a leap year against the returned windows.
            for (t in from..until step 300_000L) {
                assertEquals(inside(body, t), events.any { t in it.startMs..it.endMs })
            }
        }
    }

    @Test fun zenithAndNadirAreAcceptedEvenWhenUnreachable() {
        for (alt in listOf(-90.0, 90.0)) {
            val hits = SkySearch.search(
                Site(85.0, 0.0, 0.0), Aim(0.0, alt), 0.5, eclipse, eclipse + 86_400_000L
            )
            assertTrue(hits.isEmpty())
        }
    }

    @Test fun interruptionStopsSearchAndPreservesInterruptFlag() {
        try {
            assertThrows(CancellationException::class.java) {
                SkySearch.search(fortWorth, Aim(90.0, 0.0), 1.0, eclipse, eclipse + 86_400_000L) {
                    if (it > 0) Thread.currentThread().interrupt()
                }
            }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun rejectsInvalidMeasurements() {
        for (radius in listOf(-1.0, 0.0, Double.NaN)) {
            assertThrows(IllegalArgumentException::class.java) {
                SkySearch.search(fortWorth, Aim(0.0, 0.0), radius, eclipse, eclipse + 1000)
            }
        }
        for (alt in listOf(-90.1, 90.1, Double.NaN)) {
            assertThrows(IllegalArgumentException::class.java) {
                SkySearch.search(fortWorth, Aim(0.0, alt), 0.5, eclipse, eclipse + 1000)
            }
        }
    }
}
