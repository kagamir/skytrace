package io.github.kagamir.skytrace

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TimelineTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = Instant.parse("2026-12-31T15:50:39.123Z").toEpochMilli()

    @Test fun dragAcrossMidnightAndBackInWholeMinutes() {
        val live = Timeline(null, now, zone)
        assertEquals("实时  2026-12-31 23:50", live.caption)
        val preview = Timeline(live.shifted(25.2f), now, zone)
        assertEquals("预览  2027-01-01 00:15", preview.caption)
        assertEquals(Instant.parse("2026-12-31T16:15:00Z").toEpochMilli(), preview.timeMs)
        assertEquals(live.shifted(0f), preview.shifted(-24.9f))
    }

    @Test fun previewStaysFixedUntilReturnToCurrentInstant() {
        val site = Site(25.0, 121.5, 50.0)
        val selected = Timeline(null, now, zone).shifted(-180f)
        val later = now + 73_456L
        val preview = Timeline(selected, later, zone)
        val live = Timeline(null, later, zone)
        assertEquals(selected, preview.timeMs)
        assertEquals(later, live.timeMs)
        val sky = LiveSky.at(site, preview.timeMs)
        val current = LiveSky.at(site, live.timeMs)
        assertNotEquals(sky.sun, current.sun)
        assertNotEquals(sky.moon, current.moon)
    }

    @Test fun resultPreviewKeepsClosestInstantWhenScrubbingAcrossMidnight() {
        val site = Site(25.0, 121.5, 50.0)
        val plan = Plan(site, SkySearch.position(TargetBody.MOON, site, now), 0.5, now - 600_000, zone)
        val hit = SkySearch.search(site, plan.aim, plan.radius, plan.start, now + 600_000)
            .single { it.body == TargetBody.MOON }
        val preview = Timeline(hit.timeMs, plan.start, plan.zone)
        assertEquals("预览  2026-12-31 23:50:39", preview.caption)
        assertEquals(now, preview.shifted(0f))
        assertEquals(39_123f / 60_000f, preview.minuteFraction, 1e-6f)
        val sky = LiveSky.at(site, preview.timeMs)
        assertEquals(hit.position, sky.moon)
        assertEquals(hit.sunAlt, sky.sun.alt, 0.0)
        val later = Timeline(preview.shifted(10f), plan.start, zone)
        assertEquals("预览  2027-01-01 00:00:39", later.caption)
        assertEquals(now, later.shifted(-10f))
    }

    @Test fun tickMarksAlignToLocalQuarterHours() {
        val ruler = Timeline(null, now, ZoneId.of("Asia/Kathmandu"))
        val ticks = mutableListOf<Triple<Int, Int, Int>>()
        ruler.forEachTick(26) { offset, hour, minute -> ticks.add(Triple(offset, hour, minute)) }
        assertEquals(listOf(Triple(-20, 21, 15), Triple(-5, 21, 30), Triple(10, 21, 45),
            Triple(25, 22, 0)), ticks)
    }

    @Test fun springForwardHasNoNonexistentLocalHour() {
        val ny = ZoneId.of("America/New_York")
        val before = Instant.parse("2026-03-08T06:45:00Z").toEpochMilli()
        val ruler = Timeline(null, before, ny)
        val hours = mutableListOf<Int>()
        ruler.forEachTick(60) { _, hour, minute -> if (minute == 0) hours.add(hour) }
        assertEquals(listOf(1, 3), hours)
        assertEquals("预览  2026-03-08 03:00", Timeline(ruler.shifted(15f), before, ny).caption)
    }
}
