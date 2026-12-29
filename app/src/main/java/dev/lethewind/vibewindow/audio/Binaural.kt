package dev.lethewind.vibewindow.audio

import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Listener-relative angles in degrees: 0 is forward, positive azimuth is right.
 * A mono delay line feeds both ears and two wall reflections. At 48 kHz the
 * longest path (about 15 ms) fits in 1024 samples.
 */
internal class Binaural(azimuth: Int, elevation: Int, orbitSeconds: Int = 0) {
    private val history = FloatArray(1024)
    private var cursor = 0
    private var lowLeft = 0f
    private var lowRight = 0f

    private val horizontal = cos(elevation * PI / 180)
    private val height = sin(elevation * PI / 180)
    private val pinnaDelay = (4.0 - 1.5 * height).toFloat()
    private var angle = azimuth * PI / 180
    private val rotation = if (orbitSeconds > 0) 2 * PI / (SAMPLE_RATE * orbitSeconds) else 0.0
    private var side = (sin(angle) * horizontal).toFloat()
    private var back = (-cos(angle) * horizontal).toFloat().coerceAtLeast(0f)
    private var sideStep = 0f
    private var backStep = 0f

    fun clear() {
        history.fill(0f)
        lowLeft = 0f
        lowRight = 0f
    }

    private fun advance(frames: Int) {
        angle += rotation * frames
        if (angle >= 2 * PI) angle -= 2 * PI
    }

    // One metre from the anchor. Positive azimuth turns from -Z toward +X.
    fun writeSource(target: FloatBuffer, moving: Boolean) {
        if (moving && rotation != 0.0) advance(PicoBridge.BLOCK)
        target.put((sin(angle) * horizontal).toFloat())
        target.put(height.toFloat())
        target.put((-cos(angle) * horizontal).toFloat())
        target.put(1f) // The per-sample fader is already in the mono signal.
    }

    // Interpolate the acoustic paths between block boundaries to avoid delay jumps.
    fun beginBlock(frames: Int) {
        if (rotation == 0.0) return
        advance(frames)
        sideStep = ((sin(angle) * horizontal).toFloat() - side) / frames
        backStep = ((-cos(angle) * horizontal).toFloat().coerceAtLeast(0f) - back) / frames
    }

    fun add(sample: Float, gain: Float, stereo: FloatArray, index: Int) {
        history[cursor] = sample
        val shadowLeft = side.coerceAtLeast(0f)
        val shadowRight = (-side).coerceAtLeast(0f)

        // Up to 650 us of interaural delay. The pinna's short secondary path
        // shifts the first spectral notch from ~4.4 kHz below to ~9.6 kHz above.
        val delayLeft = shadowLeft * (SAMPLE_RATE * 0.00065f)
        val delayRight = shadowRight * (SAMPLE_RATE * 0.00065f)
        val left = 0.68f * tap(delayLeft) + 0.32f * tap(delayLeft + pinnaDelay)
        val right = 0.68f * tap(delayRight) + 0.32f * tap(delayRight + pinnaDelay)

        // Head shadow attenuates treble more than bass. Rear arrivals lose
        // additional treble even when their interaural delay matches the front.
        lowLeft += 0.22f * (left - lowLeft)
        lowRight += 0.22f * (right - lowRight)
        val high = 1f - 0.60f * back
        val earLeft = (lowLeft + (left - lowLeft) * (high - 0.62f * shadowLeft)) *
            (1f - 0.36f * shadowLeft)
        val earRight = (lowRight + (right - lowRight) * (high - 0.62f * shadowRight)) *
            (1f - 0.36f * shadowRight)

        // Reflected paths approach from the opposite side, 6–15 ms later.
        val roomLeft = 0.14f * tap(288f + delayRight) + 0.075f * tap(699f + delayLeft)
        val roomRight = 0.14f * tap(310f + delayLeft) + 0.075f * tap(664f + delayRight)
        stereo[index] += (earLeft + roomLeft) * gain
        stereo[index + 1] += (earRight + roomRight) * gain
        cursor = (cursor + 1) and history.lastIndex
        side += sideStep
        back += backStep
    }

    private fun tap(delay: Float): Float {
        val whole = delay.toInt()
        val newer = history[(cursor - whole) and history.lastIndex]
        val older = history[(cursor - whole - 1) and history.lastIndex]
        return newer + (older - newer) * (delay - whole)
    }
}
