package io.github.kagamir.skytrace

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Capture location, time zone and direction in one immutable snapshot. */
data class Plan(
    val site: Site,
    val aim: Aim,
    val radius: Double,
    val start: Long,
    val zone: ZoneId
) {
    companion object {
        const val YEARS = 10
    }

    val end: Long = endOfYear(YEARS)

    // Calculate every anniversary from the original date so February 29 returns in leap years.
    fun endOfYear(year: Int): Long {
        require(year in 0..YEARS)
        return Instant.ofEpochMilli(start).atZone(zone).plusYears(year.toLong()).toInstant().toEpochMilli()
    }

    fun searchYear(year: Int, progress: (Int) -> Unit = {}): List<Passage> {
        require(year in 1..YEARS)
        val first = endOfYear(year - 1)
        val last = if (year == YEARS) end else endOfYear(year) - 1
        return SkySearch.searchPage(site, aim, radius, first..last, start..end, progress)
    }

    fun format(ms: Long, pattern: String): String =
        DateTimeFormatter.ofPattern(pattern, Locale.CHINA).withZone(zone).format(Instant.ofEpochMilli(ms))
}

fun Double.dec(n: Int) = String.format(Locale.US, "%.${n}f", this)
fun Double.deg() = dec(2) + "°"
fun Aim.corrected(azOffset: Double, altOffset: Double) =
    Aim(((az + azOffset) % 360.0 + 360.0) % 360.0, alt + altOffset)

fun phaseLabel(angle: Double): String = when (((angle + 22.5) / 45).toInt() % 8) {
    0 -> "新月"
    1 -> "蛾眉月"
    2 -> "上弦月"
    3 -> "盈凸月"
    4 -> "满月"
    5 -> "亏凸月"
    6 -> "下弦月"
    else -> "残月"
}

fun Passage.light(): String = when {
    sunAlt >= 0 -> "日间"
    sunAlt >= -6 -> "民用曙暮光"
    sunAlt >= -12 -> "航海曙暮光"
    sunAlt >= -18 -> "天文曙暮光"
    else -> "夜间"
}

val Passage.bodyName get() = if (body == TargetBody.SUN) "太阳" else "月亮"
val Passage.moonInfo get() = "${phaseLabel(phaseDeg)}  ${(illumination * 100).dec(1)}%"

fun Passage.details(plan: Plan): String = buildString {
    fun stamp(ms: Long) = plan.format(ms, "MM-dd HH:mm:ss")
    appendLine("进入范围　${stamp(startMs)}")
    appendLine("最接近　　${stamp(timeMs)}")
    appendLine("离开范围　${stamp(endMs)}")
    appendLine()
    appendLine("实际方位　${position.az.deg()}　仰角 ${position.alt.deg()}")
    appendLine("中心偏差　${errorDeg.dec(3)}°")
    appendLine("月相　　　$moonInfo")
    appendLine("太阳仰角　${sunAlt.deg()} · ${light()}")
    appendLine()
    appendLine("机位　${plan.site.lat.dec(6)}, ${plan.site.lon.dec(6)}")
    appendLine("高度　${plan.site.height.dec(0)} m")
    appendLine("目标　${plan.aim.az.deg()} / ${plan.aim.alt.deg()}　半径 ${plan.radius}°")
    append("时区　${plan.zone.id} (${plan.format(timeMs, "XXX")})")
}
