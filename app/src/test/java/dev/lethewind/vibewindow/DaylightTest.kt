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

    @Test fun midnightIsSeamlessAndEveryWindowClosesExactlyAtItsEdges() {
        val night = DayPeriod.NIGHT.ambience
        for (time in listOf(LocalTime.of(23, 45), LocalTime.of(23, 59, 59), LocalTime.MAX, LocalTime.MIDNIGHT,
            LocalTime.of(0, 0, 1), LocalTime.of(0, 15), LocalTime.of(4, 45))) {
            assertEquals(time.toString(), night, daylight(time))
        }
        for (period in DayPeriod.entries) {
            val start = LocalTime.of(period.startHour, 0)
            val before = DayPeriod.at(start.minusSeconds(1)).ambience
            assertEquals(before, daylight(start.minusMinutes(15).minusNanos(1)))
            assertEquals(period.ambience, daylight(start.plusMinutes(15).plusNanos(1)))
        }
    }

    @Test fun lightAndTracksNeverStepWithinAWholeDay() {
        var previous = daylight(LocalTime.MAX)
        for (second in 0 until 86_400 step 5) {
            val time = LocalTime.ofSecondOfDay(second.toLong())
            val current = daylight(time)
            assertTrue("$time", abs(current.warmth - previous.warmth) < .002f)
            assertTrue("$time", abs(current.shade - previous.shade) < .002f)
            for (track in Track.entries) {
                assertTrue("$time $track", abs(current.gains.getValue(track) - previous.gains.getValue(track)) < .005f)
            }
            previous = current
        }
    }

    @Test fun fractionsOfASecondMoveDawnAndDuskForward() {
        for (hour in listOf(5, 17)) {
            val time = LocalTime.of(hour, 0)
            assertTrue(daylight(time.plusNanos(900_000_000)).warmth > daylight(time).warmth)
        }
    }
}
