package dev.lethewind.vibewindow

import org.junit.Assert.*
import org.junit.Test

class TimerTest {
    @Test fun pausePreservesPartialSecondsAndCountsOnlyWork() {
        val timer = FocusTimer(FocusState())
        timer.configure(1, 2)
        timer.toggle(100)
        timer.toggle(1_750)
        assertEquals(59, timer.state.remainingSeconds)
        assertFalse(timer.tick(90_000))
        timer.toggle(90_000)
        assertFalse(timer.tick(148_349))
        assertTrue(timer.tick(148_350))
        assertEquals(1, timer.state.completed)
        assertTrue(timer.state.resting)
        assertEquals(120, timer.state.remainingSeconds)
        assertFalse(timer.state.running)
        assertFalse(timer.tick(200_000))
        timer.toggle(200_000)
        assertTrue(timer.tick(320_000))
        assertEquals(1, timer.state.completed)
        assertFalse(timer.state.resting)
        assertEquals(60, timer.state.remainingSeconds)
    }

    @Test fun resetAndReconfigureNeverCompleteAWorkInterval() {
        val timer = FocusTimer(FocusState(completed = 2))
        timer.configure(0, 999)
        assertEquals(1, timer.state.workMinutes)
        assertEquals(60, timer.state.breakMinutes)
        assertEquals(2, timer.state.completed)
        timer.toggle(0)
        timer.reset()
        assertFalse(timer.tick(Long.MAX_VALUE))
        assertEquals(0, timer.state.completed)
    }

    @Test fun pauseAtDeadlineFinishesOnlyOnce() {
        val timer = FocusTimer(FocusState())
        timer.toggle(0)
        assertTrue(timer.toggle(25 * 60_000L))
        assertFalse(timer.tick(26 * 60_000L))
        assertEquals(1, timer.state.completed)
    }

    @Test fun everySleepOptionFadesOverFifteenSecondsThenClearsTheCountdown() {
        val timer = SleepTimer()
        for (minutes in listOf(15, 30, 45, 60)) {
            timer.set(minutes, 50L)
            val deadline = minutes * 60_000L + 50L
            assertEquals(minutes * 60, timer.seconds(50L))
            assertEquals(1f, timer.gain(deadline - 15_000))
            assertEquals(0.5f, timer.gain(deadline - 7_500))
            var previous = 1f
            for (time in deadline - 15_000 until deadline step 50L) {
                timer.tick(time)
                val current = timer.gain(time)
                assertFalse(timer.asleep)
                assertTrue(current > 0f && current <= previous && previous - current < .006f)
                previous = current
            }
            timer.tick(deadline)
            assertTrue(timer.asleep)
            assertEquals(0f, timer.gain(deadline))
            assertEquals(0, timer.seconds(deadline))
            assertEquals(0, timer.minutes)
            // Nothing is left to extend, and no later tick wakes the window.
            timer.extend(15, deadline + 1)
            timer.tick(deadline + 1)
            assertTrue(timer.asleep)
            timer.set(0, deadline + 2)
            assertFalse(timer.asleep)
            assertEquals(1f, timer.gain(deadline + 2))
        }
    }

    @Test fun changingTheTimerDuringTheFadeRecoversWithoutAJump() {
        val changes = listOf<(SleepTimer, Long) -> Unit>(
            { timer, now -> timer.set(0, now) },
            { timer, now -> timer.set(30, now) },
            { timer, now -> timer.extend(15, now) }
        )
        for (change in changes) for (left in listOf(14_000L, 7_500L, 50L)) {
            val timer = SleepTimer()
            timer.set(15, 0)
            val now = 900_000L - left
            var previous = timer.gain(now)
            change(timer, now)
            assertEquals(previous, timer.gain(now), .0011f)
            for (time in now..now + 600 step 10L) {
                val current = timer.gain(time)
                assertTrue(current >= previous - .0001f && current - previous < .03f)
                previous = current
            }
            assertEquals(1f, timer.gain(now + 600))
        }
    }

    @Test fun extendingAddsToTheTimeLeftUpToTwoHoursAndNeverStartsATimer() {
        val timer = SleepTimer()
        timer.extend(15, 0)
        assertEquals(0, timer.seconds(0))
        timer.set(15, 0)
        timer.extend(15, 600_000)
        assertEquals(20 * 60, timer.seconds(600_000))
        assertEquals(30, timer.minutes)
        repeat(20) { timer.extend(15, 600_000) }
        assertEquals(120 * 60, timer.seconds(600_000))
        timer.set(20, 0)
        assertEquals(0, timer.minutes)
        assertEquals(0, timer.seconds(0))
    }

    @Test fun radioRequiresAnExplicitHttpsOrigin() {
        assertTrue(validRadioUri("https://example.org/live"))
        listOf("", "http://example.org", "https:///live", "file:///music", "https://a@example.org",
            "https://example.org:99999").forEach { assertFalse(validRadioUri(it)) }
    }

    @Test fun aPresetLengthAppliesAtOnceOnlyToAnUntouchedInterval() {
        assertEquals(listOf(25 to 5, 45 to 10, 50 to 10), FocusTimer.CHOICES)
        for ((work, rest) in FocusTimer.CHOICES) {
            val timer = FocusTimer(FocusState())
            timer.configure(work, rest)
            assertEquals(work * 60, timer.state.remainingSeconds)
            assertEquals(0, timer.state.heldMinutes)
            timer.toggle(0)
            assertTrue(timer.tick(work * 60_000L))
            assertEquals(work, timer.finishedMinutes)
            assertEquals(rest * 60, timer.state.remainingSeconds)
        }
    }

    @Test fun aRunningOrPausedIntervalKeepsItsLengthUntilItEndsOrIsReset() {
        for (paused in listOf(false, true)) {
            val timer = FocusTimer(FocusState())
            timer.toggle(0)
            timer.tick(60_000)
            if (paused) timer.toggle(60_000)
            timer.configure(50, 10)
            assertEquals(!paused, timer.state.running)
            assertEquals(24 * 60, timer.state.remainingSeconds)
            assertEquals(25 * 60, timer.state.durationSeconds)
            // Going back to the first choice leaves nothing pending.
            timer.configure(25, 5)
            assertEquals(0, timer.state.heldMinutes)
            timer.configure(45, 10)
            if (paused) timer.toggle(60_000)
            assertFalse(timer.tick(25 * 60_000L - 1))
            assertTrue(timer.tick(25 * 60_000L + 500))
            assertEquals(25, timer.finishedMinutes)
            assertEquals(500L, timer.overdueMs)
            assertEquals(10 * 60, timer.state.remainingSeconds)
            assertEquals(0, timer.state.heldMinutes)
        }
        val timer = FocusTimer(FocusState())
        timer.toggle(0)
        timer.configure(50, 10)
        timer.reset()
        assertEquals(50 * 60, timer.state.remainingSeconds)
        assertEquals(0, timer.state.heldMinutes)
    }

    @Test fun choosingALengthDuringABreakNeverSkipsTheBreak() {
        val timer = FocusTimer(FocusState())
        timer.toggle(0)
        timer.tick(25 * 60_000L)
        timer.configure(45, 10)
        assertTrue(timer.state.resting)
        assertEquals(10 * 60, timer.state.remainingSeconds)
        timer.toggle(0)
        timer.configure(25, 5)
        assertEquals(10, timer.state.heldMinutes)
        assertTrue(timer.tick(10 * 60_000L))
        assertEquals(25 * 60, timer.state.remainingSeconds)
    }
}
