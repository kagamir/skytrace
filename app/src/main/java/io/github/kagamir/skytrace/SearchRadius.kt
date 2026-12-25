package io.github.kagamir.skytrace

import kotlin.math.roundToInt
import kotlin.math.tan

/** Linear slider with integer stops, including the old 0.25° and 0.5° presets. */
internal object SearchRadius {
    const val DEFAULT = 0.5
    private const val STEPS_PER_DEGREE = 20
    private const val FIRST = 2 // 0.1°
    const val LAST_PROGRESS = 10 * STEPS_PER_DEGREE - FIRST

    fun degrees(progress: Int) =
        (FIRST + progress.coerceIn(0, LAST_PROGRESS)).toDouble() / STEPS_PER_DEGREE

    fun progress(degrees: Double) =
        ((degrees * STEPS_PER_DEGREE).roundToInt() - FIRST).coerceIn(0, LAST_PROGRESS)

    // The search cone is centred on the optical axis. A ray at its edge projects
    // to a circle in the same image coordinates used by SkyProjection.guide.
    fun projected(focal: Float, degrees: Double) = (focal * tan(Math.toRadians(degrees))).toFloat()
}
