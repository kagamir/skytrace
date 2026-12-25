package io.github.kagamir.skytrace

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/** A null selection follows the clock. The ruler always moves by elapsed minutes, even across DST. */
internal class Timeline(val previewMs: Long?, nowMs: Long, zone: ZoneId) {
    val timeMs = previewMs ?: nowMs
    // Start live gestures on a whole minute, but never round a search result to the minute.
    private val center = previewMs ?: Math.floorDiv(nowMs, MINUTE_MS) * MINUTE_MS
    private val local = Instant.ofEpochMilli(center).atZone(zone)
    val minuteFraction = Math.floorMod(center, MINUTE_MS).toFloat() / MINUTE_MS
    val caption = when {
        previewMs == null -> "实时  " + dateTime.format(local)
        minuteFraction == 0f -> "预览  " + dateTime.format(local)
        else -> "预览  " + preciseTime.format(local)
    }

    // Measure from the start of the gesture so rounding never accumulates between motion events.
    fun shifted(minutes: Float) = center + minutes.roundToLong() * MINUTE_MS

    fun forEachTick(radiusMinutes: Int, draw: (offset: Int, hour: Int, minute: Int) -> Unit) {
        val first = -radiusMinutes + Math.floorMod(radiusMinutes - local.minute, 15)
        for (offset in first..radiusMinutes step 15) {
            val tick = local.plusMinutes(offset.toLong())
            draw(offset, tick.hour, tick.minute)
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        val dateTime: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)
        val preciseTime: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
    }
}
