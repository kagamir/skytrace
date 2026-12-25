package io.github.kagamir.skytrace

import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class SearchResultsTest {
    private val plan = Plan(Site(39.9, 116.4, 50.0), Aim(90.0, 8.0), 0.5, 0L, ZoneOffset.UTC)

    private fun hit(body: TargetBody, time: Long, phase: Double = 0.0) =
        Passage(body, time, time - 1, time + 1, plan.aim, 0.0, phase, 0.5, 8.0)

    @Test fun returningToAFilteredListKeepsLoadedPagesAndOriginalPassages() {
        val data = SearchResults(plan)
        val sun = hit(TargetBody.SUN, 10)
        val newMoon = hit(TargetBody.MOON, 20, 359.0)
        val fullMoon = hit(TargetBody.MOON, 30, 180.0)
        data.append(listOf(sun, newMoon, fullMoon))
        data.body = TargetBody.MOON
        data.phase = 0
        data.firstVisible = data.filtered().single()
        data.topOffset = -37
        data.filterScroll = 9
        data.append(emptyList())

        assertSame(newMoon, data.filtered().single())
        assertSame(newMoon, data.firstVisible)
        assertEquals(-37, data.topOffset)
        assertEquals(9, data.filterScroll)
        assertEquals(2, data.loadedYears)
        data.phase = -1
        assertEquals(listOf(newMoon, fullMoon), data.filtered())
        data.body = null
        assertEquals(listOf(sun, newMoon, fullMoon), data.filtered())
    }

    @Test fun pendingPageCanSortBeforeTheVisiblePassageWithoutMovingTheAnchor() {
        val data = SearchResults(plan)
        val boundary = plan.endOfYear(1)
        val crossing = hit(TargetBody.SUN, boundary + 10).copy(startMs = boundary - 5)
        data.append(listOf(crossing))
        data.firstVisible = crossing
        val next = hit(TargetBody.MOON, boundary + 2)
        data.append(listOf(next))

        assertEquals(listOf(next, crossing), data.filtered())
        assertEquals(1, data.filtered().indexOf(data.firstVisible))
        val fresh = SearchResults(plan.copy(start = boundary))
        assertTrue(fresh.all.isEmpty())
        assertEquals(0, fresh.loadedYears)
        assertNull(fresh.firstVisible)
    }
}
