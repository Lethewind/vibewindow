package dev.lethewind.vibewindow

import kotlin.math.PI
import kotlin.math.cos

/** Monotonic deadlines survive delayed UI frames and foreground/background transitions. */
internal class FocusTimer(initial: FocusState) {
    var state = initial
        private set
    private var remainingMs = initial.remainingSeconds * 1000L
    private var startedAt = 0L

    /** Length of the interval that [tick] finished last, and how long ago it was due at that moment. */
    var finishedMinutes = 0
        private set
    var overdueMs = 0L
        private set

    /** An interval that has begun, even if paused, keeps its length. An untouched one follows at once. */
    fun configure(work: Int, rest: Int) {
        val length = state.durationSeconds / 60
        val begun = state.running || remainingMs < length * 60_000L
        val next = state.copy(workMinutes = work.coerceIn(1, 120), breakMinutes = rest.coerceIn(1, 60),
            heldMinutes = 0)
        if (begun) {
            state = next.copy(heldMinutes = if (next.durationSeconds == length * 60) 0 else length)
        } else {
            state = next
            prepare()
        }
    }

    fun reset() {
        state = state.copy(resting = false, completed = 0)
        prepare()
    }

    private fun prepare() {
        state = state.copy(heldMinutes = 0)
        remainingMs = state.durationSeconds * 1000L
        state = state.copy(running = false, remainingSeconds = state.durationSeconds)
    }

    fun toggle(now: Long): Boolean {
        if (state.running) {
            if (tick(now)) return true
            remainingMs -= now - startedAt
        } else {
            startedAt = now
        }
        state = state.copy(running = !state.running)
        return false
    }

    /** Returns true exactly once per finished interval. The next interval waits for a tap. */
    fun tick(now: Long): Boolean {
        if (!state.running) return false
        val left = remainingMs - (now - startedAt)
        if (left > 0) {
            val seconds = ((left + 999) / 1000).toInt()
            if (seconds != state.remainingSeconds) state = state.copy(remainingSeconds = seconds)
            return false
        }
        finishedMinutes = state.durationSeconds / 60
        overdueMs = -left
        state = state.copy(
            resting = !state.resting,
            completed = state.completed + if (state.resting) 0 else 1
        )
        prepare()
        return true
    }

    companion object {
        /** Work and rest, in minutes. */
        val CHOICES = listOf(25 to 5, 45 to 10, 50 to 10)
    }
}

/**
 * Off, counting, fading and asleep. The deadline clears the countdown and leaves only [asleep] behind,
 * until the next [set]. Changing the timer during the fade eases the gain back instead of jumping.
 */
internal class SleepTimer {
    private var end: Long? = null
    private var recoverFrom = 1f
    private var recoverStart = 0L
    var minutes = 0
        private set
    var asleep = false
        private set

    fun set(duration: Int, now: Long) {
        recover(now)
        minutes = if (duration in CHOICES) duration else 0
        end = if (minutes > 0) now + minutes * 60_000L else null
    }

    /** Adds to the time left. Does nothing unless a countdown is running. */
    fun extend(by: Int, now: Long) {
        val deadline = end ?: return
        if (by <= 0) return
        recover(now)
        val next = minOf(maxOf(deadline, now) + by * 60_000L, now + MAX_MINUTES * 60_000L)
        minutes = (minutes + by).coerceAtMost(MAX_MINUTES)
        end = next
    }

    private fun recover(now: Long) {
        // Waking opens a new output, which has its own ramp from silence.
        recoverFrom = if (asleep) 1f else gain(now).coerceAtLeast(.001f)
        recoverStart = now
        asleep = false
    }

    /** Clears the countdown once its deadline has passed. */
    fun tick(now: Long) {
        val deadline = end ?: return
        if (now < deadline) return
        end = null
        minutes = 0
        asleep = true
    }

    fun seconds(now: Long): Int {
        val deadline = end ?: return 0
        return ((deadline - now + 999).coerceAtLeast(0) / 1000).toInt()
    }

    /** Raised cosines are flat at both ends, for the fade as well as for the recovery. */
    fun gain(now: Long): Float {
        if (asleep) return 0f
        val fade = end?.let { ease((it - now) / FADE_MS.toDouble()) } ?: 1f
        if (recoverFrom >= 1f) return fade
        val back = recoverFrom + (1f - recoverFrom) * ease((now - recoverStart) / RECOVERY_MS.toDouble())
        return minOf(fade, back)
    }

    private fun ease(position: Double) = ((1 - cos(PI * position.coerceIn(0.0, 1.0))) / 2).toFloat()

    companion object {
        val CHOICES = listOf(15, 30, 45, 60)
        const val EXTENSION = 15
        const val MAX_MINUTES = 120
        const val FADE_MS = 15_000L
        const val RECOVERY_MS = 600L
    }
}
