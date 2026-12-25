package io.github.kagamir.skytrace

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class PlanTest {
    private val beijing = Site(39.9042,116.4074,50.0)
    private val aim = Aim(90.0,8.0)
    private fun plan(utc: String, zone: String) = Plan(
        beijing, aim, 0.5, Instant.parse(utc).toEpochMilli(), ZoneId.of(zone)
    )

    @Test fun endUsesCalendarYearAndDisplayUsesSnapshotZone() {
        val leap = plan("2023-03-01T00:00:00Z", "Asia/Shanghai")
        assertEquals("2024-03-01 08:00", leap.format(leap.end, "yyyy-MM-dd HH:mm"))
        assertEquals(366L * 86400000, leap.end - leap.start)
        val feb = plan("2024-02-29T05:17:00Z", "America/New_York")
        assertEquals("2025-02-28 00:17", feb.format(feb.end, "yyyy-MM-dd HH:mm"))
    }

    @Test fun trimWrapsNorthInEitherDirection() {
        assertEquals(Aim(359.0, 18.5), Aim(2.0, 19.0).corrected(-3.0, -0.5))
        assertEquals(Aim(1.0, 12.0), Aim(359.0, 10.0).corrected(2.0, 2.0))
        assertEquals(Aim(245.0, -1.0), Aim(245.0, 0.5).corrected(0.0, -1.5))
    }

    @Test fun moonLabelsFollowPhaseQuadrants() {
        assertEquals(
            listOf("新月","蛾眉月","上弦月","盈凸月","满月","亏凸月","下弦月","残月","新月"),
            (0..8).map { phaseLabel(it * 45.0) }
        )
        assertEquals("新月", phaseLabel(359.7))
    }

    @Test fun exampleFindsDayAndNightPassagesWithMatchingDetails() {
        val p = plan("2026-12-24T16:00:00Z", "Asia/Shanghai")
        val hits = SkySearch.search(p.site, p.aim, p.radius, p.start, p.end)
        assertEquals(6, hits.count { it.body == TargetBody.SUN })
        val moon = hits.filter { it.body == TargetBody.MOON }
        assertEquals(3, moon.size)
        assertTrue(moon.first().sunAlt > 0)
        assertEquals("夜间", moon[1].light())
        assertEquals("2027-05-31 02:18", p.format(moon[1].timeMs,"yyyy-MM-dd HH:mm"))
        assertTrue(moon[1].details(p).contains("残月  29.1%"))
    }
}
