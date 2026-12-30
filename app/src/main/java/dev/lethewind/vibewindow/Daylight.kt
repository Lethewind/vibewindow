package dev.lethewind.vibewindow

import android.graphics.Color
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

enum class DayPeriod(val title: String, internal val startHour: Int) {
    DAWN("清晨", 5), DAY("日间", 10), DUSK("黄昏", 17), NIGHT("深夜", 20);

    companion object {
        fun at(time: LocalTime) = entries.lastOrNull { time.hour >= it.startHour } ?: NIGHT
    }
}

/** Low-opacity warm/cool light plus neutral shade, below both the frame and the glass. */
internal data class Ambience(
    val warmth: Float,
    val shade: Float,
    val gains: Map<Track, Float>
) {
    val overlayColor: Int
        get() {
            val light = abs(warmth)
            val alpha = shade + light
            if (alpha == 0f) return Color.TRANSPARENT
            val tint = if (warmth > 0f) 0xffffb26b.toInt() else 0xff5486c4.toInt()
            fun channel(value: Int) = (value * light / alpha).roundToInt()
            return Color.argb((255 * alpha).roundToInt(),
                channel(Color.red(tint)), channel(Color.green(tint)), channel(Color.blue(tint)))
        }

    fun mix(levels: Map<Track, Float>) = levels.mapValues { (track, level) ->
        (level * gains.getValue(track)).coerceIn(0f, 1f)
    }

    fun blend(to: Ambience, position: Float): Ambience {
        if (position <= 0f || this == to) return this
        if (position >= 1f) return to
        val t = position * position * (3f - 2f * position)
        fun step(a: Float, b: Float) = a + (b - a) * t
        return Ambience(step(warmth, to.warmth), step(shade, to.shade),
            gains.mapValues { (track, gain) -> step(gain, to.gains.getValue(track)) })
    }
}

private fun profile(
    warmth: Float, shade: Float, rain: Float, thunder: Float, fire: Float, rail: Float, wind: Float, lofi: Float
) = Ambience(warmth, shade, mapOf(
    Track.RAIN to rain, Track.THUNDER to thunder, Track.FIRE to fire,
    Track.RAIL to rail, Track.WIND to wind, Track.LOFI to lofi
))

private val profiles = mapOf(
    //                            light  shade  rain  storm  fire  rail  wind  lo-fi
    DayPeriod.DAWN  to profile( .055f, .015f, .85f, .48f, .76f, .70f, 1.0f, .80f),
    DayPeriod.DAY   to profile(    0f,    0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f),
    DayPeriod.DUSK  to profile( .092f, .058f, .91f, .72f, 1.0f, .76f, .81f, .90f),
    DayPeriod.NIGHT to profile(-.060f, .175f, .60f, .20f, .70f, .38f, .54f, .48f)
)

internal val DayPeriod.ambience: Ambience get() = profiles.getValue(this)

private const val DAY_SECONDS = 24 * 3600.0
private const val HALF_WINDOW = 15 * 60.0

/**
 * The label changes on the hour. The light and all six tracks ease across the same half hour.
 * Distances are taken around the clock, so a window may also reach across midnight.
 */
internal fun daylight(time: LocalTime): Ambience {
    val now = time.toNanoOfDay() / 1e9
    val periods = DayPeriod.entries
    for (period in periods) {
        val delta = (now - period.startHour * 3600 + DAY_SECONDS / 2).mod(DAY_SECONDS) - DAY_SECONDS / 2
        if (abs(delta) <= HALF_WINDOW) {
            val previous = periods[(period.ordinal - 1).mod(periods.size)]
            return previous.ambience.blend(period.ambience, ((delta + HALF_WINDOW) / (2 * HALF_WINDOW)).toFloat())
        }
    }
    return DayPeriod.at(time).ambience
}
