package dev.lethewind.vibewindow

/**
 * Decides when an untouched dock may rest, and when a pointer at the lower edge brings it back.
 * It only does arithmetic on the session clock and knows neither views nor preferences.
 */
internal class DockIdle(start: Long, var timeoutMs: Long = TIMEOUT_MS) {
    private var lastActivity = start
    private var holding = false
    private var hovering = false
    private var armed = true

    fun touch(now: Long) {
        lastActivity = now
    }

    /** An open panel keeps the dock. Closing it starts a full interval. */
    fun hold(active: Boolean, now: Long) {
        if (holding == active) return
        holding = active
        lastActivity = now
    }

    /** Put away by hand. The pointer is still over the button, so it has to leave before it can wake the dock. */
    fun dismissed() {
        armed = false
    }

    /** Returns true if a hidden dock should come back. */
    fun hover(inside: Boolean, now: Long): Boolean {
        if (hovering != inside) lastActivity = now
        hovering = inside
        if (!inside) armed = true
        return inside && armed
    }

    /** A new host has neither an open panel nor a pointer yet. */
    fun restart(now: Long) {
        holding = false
        hovering = false
        lastActivity = now
    }

    fun due(now: Long) = !holding && !hovering && now - lastActivity >= timeoutMs

    companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
