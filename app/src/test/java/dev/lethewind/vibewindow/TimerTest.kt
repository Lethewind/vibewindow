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

    @Test fun everySleepOptionFadesMonotonicallyAndStaysAsleepUntilCancelled() {
        val timer = SleepTimer()
        for (minutes in listOf(15, 30, 45, 60)) {
            timer.set(minutes, 50L)
            val deadline = minutes * 60_000L + 50L
            assertEquals(minutes * 60, timer.seconds(50L))
            assertEquals(1f, timer.gain(deadline - 60_000))
            assertEquals(0.5f, timer.gain(deadline - 30_000))
            var previous = 1f
            for (time in deadline - 60_000..deadline step 50L) {
                val current = timer.gain(time)
                assertTrue(current in 0f..previous)
                previous = current
            }
            assertEquals(0f, timer.gain(deadline + 1))
            assertEquals(0, timer.seconds(deadline + 1))
            timer.set(0, deadline)
            assertEquals(1f, timer.gain(deadline))
        }
    }

    @Test fun radioRequiresAnExplicitHttpsOrigin() {
        assertTrue(validRadioUri("https://example.org/live"))
        listOf("", "http://example.org", "https:///live", "file:///music", "https://a@example.org",
            "https://example.org:99999").forEach { assertFalse(validRadioUri(it)) }
    }
}
