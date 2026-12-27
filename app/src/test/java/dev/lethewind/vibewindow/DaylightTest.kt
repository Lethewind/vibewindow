package dev.lethewind.vibewindow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import kotlin.math.abs

class DaylightTest {
    @Test fun localHoursAndMidnightUseHalfOpenIntervals() {
        for (minute in 0 until 1440) {
            val time = LocalTime.ofSecondOfDay(minute * 60L)
            val expected = when (time.hour) {
                in 5..9 -> DayPeriod.DAWN
                in 10..16 -> DayPeriod.DAY
                in 17..19 -> DayPeriod.DUSK
                else -> DayPeriod.NIGHT
            }
            assertEquals(time.toString(), expected, DayPeriod.at(time))
        }
        assertEquals(daylight(LocalTime.MAX), daylight(LocalTime.MIDNIGHT))
    }

    @Test fun smoothTransitionsSpanAllSixFadersAndBothLightComponents() {
        for (period in DayPeriod.entries) {
            val boundary = LocalTime.of(period.startHour, 0)
            val before = DayPeriod.at(boundary.minusSeconds(1)).ambience
            val after = period.ambience
            assertEquals(before, daylight(boundary.minusMinutes(15)))
            assertEquals(after, daylight(boundary.plusMinutes(15)))
            assertEquals(before.blend(after, .5f), daylight(boundary))
            val left = daylight(boundary.minusSeconds(1))
            val right = daylight(boundary.plusSeconds(1))
            assertTrue(abs(right.warmth - left.warmth) < .001f)
            assertTrue(abs(right.shade - left.shade) < .001f)
            assertEquals(Track.entries.toSet(), right.gains.keys)
            for (track in Track.entries) {
                assertTrue(abs(right.gains.getValue(track) - left.gains.getValue(track)) < .002f)
            }
        }
    }

    @Test fun nightIsCoolAndQuietAndTheDayProfilePreservesTheOriginalMix() {
        val levels = Track.entries.associateWith { if (it == Track.RAIL) 0f else .73f }
        assertEquals(levels, daylight(LocalTime.NOON).mix(levels))
        assertTrue(daylight(LocalTime.of(7, 30)).warmth > 0)
        assertTrue(daylight(LocalTime.of(18, 20)).warmth > daylight(LocalTime.of(6, 0)).warmth)
        val night = daylight(LocalTime.of(2, 30))
        assertTrue(night.shade in 0.1f..0.25f && night.warmth < 0)
        assertTrue(night.gains.values.all { it > 0f && it < 1f })
        assertEquals(0f, night.mix(levels).getValue(Track.RAIL))
        assertTrue(night.gains.getValue(Track.THUNDER) < night.gains.getValue(Track.FIRE))
    }
}
