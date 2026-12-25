package io.github.kagamir.skytrace

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

/** A null selection follows the clock. The ruler always moves by elapsed minutes, even across DST. */
internal class Timeline(val previewMs: Long?, nowMs: Long, zone: ZoneId) {
    val timeMs = previewMs ?: nowMs
    private val center = Math.floorDiv(timeMs, MINUTE_MS)
    private val local = Instant.ofEpochMilli(center * MINUTE_MS).atZone(zone)
    val caption = (if (previewMs == null) "实时  " else "预览  ") + dateTime.format(local)

    // Measure from the start of the gesture so rounding never accumulates between motion events.
    fun shifted(minutes: Float) = (center + minutes.roundToLong()) * MINUTE_MS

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
    }
}
