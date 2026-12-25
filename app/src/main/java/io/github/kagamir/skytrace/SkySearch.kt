package io.github.kagamir.skytrace

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.moonPhase
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

enum class TargetBody { SUN, MOON }

/** Latitude north, longitude east (degrees), height above sea level (metres). */
data class Site(val lat: Double, val lon: Double, val height: Double)

internal val ALTITUDE_RANGE = -90.0..90.0

/** Degrees clockwise from true north and signed degrees relative to the local horizontal. */
data class Aim(val az: Double, val alt: Double)

/**
 * One continuous visit to the target cone, clipped to the requested time span.
 * All times are Unix milliseconds. Lunar phase (0=new, 90=first quarter,
 * 180=full, 270=last quarter) and illuminated fraction [0,1] are evaluated
 * at closest approach, including for solar passages.
 */
data class Passage(
    val body: TargetBody,
    val timeMs: Long,
    val startMs: Long,
    val endMs: Long,
    val position: Aim,
    val errorDeg: Double,
    val phaseDeg: Double,
    val illumination: Double,
    val sunAlt: Double
)

object SkySearch {
    private const val RAD = PI / 180.0
    private const val HOUR = 3_600_000L

    // Conservative bound on angular speed across the sky, NOT azimuth speed
    // (which can be arbitrarily high near the zenith). Earth's rotation is
    // ~15.04°/h. Allow ample margin for lunar motion, parallax and refraction.
    private const val MAX_SPEED = 20.0 / HOUR

    private fun Site.observer() = Observer(lat, lon, height)

    fun position(body: TargetBody, site: Site, timeMs: Long): Aim =
        apparent(body, site.observer(), Time.fromMillisecondsSince1970(timeMs))

    private fun apparent(body: TargetBody, observer: Observer, t: Time): Aim {
        val planet = if (body == TargetBody.SUN) Body.Sun else Body.Moon
        val eq = equator(planet, t, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val sky = horizon(t, observer, eq.ra, eq.dec, Refraction.Normal)
        return Aim(sky.azimuth, sky.altitude)
    }

    // Great-circle separation avoids the 359°/0° seam and is stable for tiny offsets.
    internal fun separation(a: Aim, b: Aim): Double {
        val dx = sin((a.az - b.az) * RAD / 2)
        val dy = sin((a.alt - b.alt) * RAD / 2)
        val h = dy * dy + cos(a.alt * RAD) * cos(b.alt * RAD) * dx * dx
        return 2 * asin(sqrt(h.coerceIn(0.0, 1.0))) / RAD
    }

    /**
     * Finds every centre passage in [startMs, endMs], regardless of visibility.
     * Run on a worker thread. Thread interruption cancels the scan, and progress
     * is reported on the caller thread as increasing integer percentages.
     */
    fun search(
        site: Site,
        aim: Aim,
        tolerance: Double,
        startMs: Long,
        endMs: Long,
        progress: (Int) -> Unit = {}
    ): List<Passage> = searchPage(site, aim, tolerance, startMs..endMs, startMs..endMs, progress)

    /** A page owns each passage whose first in-range millisecond falls on it. */
    internal fun searchPage(
        site: Site,
        aim: Aim,
        tolerance: Double,
        page: LongRange,
        span: LongRange,
        progress: (Int) -> Unit = {}
    ): List<Passage> {
        require(site.lat in -90.0..90.0 && site.lon in -180.0..180.0 && site.height.isFinite())
        require(aim.az.isFinite() && aim.alt in ALTITUDE_RANGE)
        require(tolerance.isFinite() && tolerance > 0.0 && tolerance <= 90.0)
        require(page.first in span && page.last in span && page.last > page.first)

        // One extra sample distinguishes a continuation from entry exactly on the boundary.
        val startMs = if (page.first == span.first) page.first else page.first - 1
        val endMs = page.last

        val results = mutableListOf<Passage>()
        val observer = site.observer()
        var reported = 0
        progress(0)
        for (body in TargetBody.entries) {
            val track = Track(body, observer, aim, tolerance)
            var left = track.sample(startMs)
            while (left.ms < endMs) {
                val right = track.sample(minOf(left.ms + 6 * HOUR, endMs))
                track.scan(left, right)
                left = right
                val percent = 50 * body.ordinal + ((left.ms - startMs) * 50 / (endMs - startMs)).toInt()
                if (percent > reported && percent < 100) {
                    progress(percent)
                    reported = percent
                }
            }
            track.finish(results, page, span.last)
        }
        results.sortBy { it.timeMs }
        progress(100)
        return results
    }

    private data class Sample(val ms: Long, val pos: Aim, val error: Double)
    private data class Window(val first: Sample, var last: Sample)

    private class Track(
        val body: TargetBody,
        val observer: Observer,
        val aim: Aim,
        val radius: Double
    ) {
        private val windows = mutableListOf<Window>()

        fun sample(ms: Long): Sample {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            val pos = apparent(body, observer, Time.fromMillisecondsSince1970(ms))
            return Sample(ms, pos, separation(aim, pos))
        }

        /**
         * If d(t) is angular distance to the target, the triangle inequality
         * bounds 2*d(t) between d(a)+d(b) +/- speed*(b-a) for every t in [a,b].
         * Only angular distance determines membership, including across 0° altitude.
         * No fixed time step or lucky hit at a coarse sample is required.
         */
        fun scan(a: Sample, b: Sample) {
            val travel = (b.ms - a.ms) * MAX_SPEED
            val distances = a.error + b.error
            if (distances - travel > 2 * radius) return
            if (distances + travel <= 2 * radius) {
                append(a, b)
            } else if (b.ms - a.ms <= 1) {
                if (a.error <= radius) append(a, a)
                if (b.error <= radius) append(b, b)
            } else {
                val m = sample(a.ms + (b.ms - a.ms) / 2)
                scan(a, m)
                scan(m, b)
            }
        }

        private fun append(a: Sample, b: Sample) {
            val prev = windows.lastOrNull()
            if (prev != null && a.ms <= prev.last.ms + 1) {
                prev.last = b
            } else {
                windows.add(Window(a, b))
            }
        }

        // Golden-section minimization on the short, continuous passage.
        // Include both endpoints for passages clipped by the requested time range.
        private fun closest(window: Window): Sample {
            var lo = window.first.ms
            var hi = window.last.ms
            val ratio = 0.3819660112501051
            var step = ((hi - lo) * ratio).roundToLong()
            var p = sample(lo + step)
            var q = sample(hi - step)
            while (hi - lo > 8) {
                if (p.error <= q.error) {
                    hi = q.ms
                    q = p
                    step = ((hi - lo) * ratio).roundToLong()
                    p = sample(lo + step)
                } else {
                    lo = p.ms
                    p = q
                    step = ((hi - lo) * ratio).roundToLong()
                    q = sample(hi - step)
                }
            }
            var best = if (window.first.error < window.last.error) window.first else window.last
            for (ms in lo..hi) {
                val x = sample(ms)
                if (x.error < best.error) best = x
            }
            return best
        }

        fun finish(results: MutableList<Passage>, page: LongRange, limit: Long) {
            // Complete a passage crossing the page edge before reporting its closest time.
            // The extra scan may see another passage, which belongs to the following page.
            val tail = windows.lastOrNull() ?: return
            if (tail.first.ms in page && tail.last.ms == page.last) {
                var left = tail.last
                while (left.ms < limit) {
                    val right = sample(minOf(left.ms + 6 * HOUR, limit))
                    scan(left, right)
                    if (tail.last.ms < right.ms) break
                    left = right
                }
            }
            for (window in windows) {
                if (window.first.ms !in page) continue
                val best = closest(window)
                val t = Time.fromMillisecondsSince1970(best.ms)
                val sunlight = if (body == TargetBody.SUN) best.pos else apparent(TargetBody.SUN, observer, t)
                results.add(
                    Passage(
                        body, best.ms, window.first.ms, window.last.ms, best.pos, best.error,
                        moonPhase(t), illumination(Body.Moon, t).phaseFraction, sunlight.alt
                    )
                )
            }
        }
    }
}
