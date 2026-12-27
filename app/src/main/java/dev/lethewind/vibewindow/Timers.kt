package dev.lethewind.vibewindow

/** Monotonic deadlines survive delayed UI frames and foreground/background transitions. */
internal class FocusTimer(initial: FocusState) {
    var state = initial
        private set
    private var remainingMs = initial.remainingSeconds * 1000L
    private var startedAt = 0L

    fun configure(work: Int, rest: Int) {
        state = state.copy(workMinutes = work.coerceIn(1, 120), breakMinutes = rest.coerceIn(1, 60),
            resting = false)
        prepare()
    }

    fun reset() {
        state = state.copy(resting = false, completed = 0)
        prepare()
    }

    private fun prepare() {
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
        state = state.copy(
            resting = !state.resting,
            completed = state.completed + if (state.resting) 0 else 1
        )
        prepare()
        return true
    }
}

internal class SleepTimer {
    private var end: Long? = null
    var minutes = 0
        private set

    fun set(duration: Int, now: Long) {
        minutes = when (duration) {
            15, 30, 45, 60 -> duration
            else -> 0
        }
        end = if (minutes > 0) now + minutes * 60_000L else null
    }

    fun seconds(now: Long): Int {
        val deadline = end ?: return 0
        return ((deadline - now + 999).coerceAtLeast(0) / 1000).toInt()
    }

    /** Smoothstep keeps both ends of the final minute free of brightness and gain jumps. */
    fun gain(now: Long): Float {
        val deadline = end ?: return 1f
        val position = ((deadline - now) / 60_000f).coerceIn(0f, 1f)
        return position * position * (3f - 2f * position)
    }
}
