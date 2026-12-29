package dev.lethewind.vibewindow.audio

import dev.lethewind.vibewindow.Scene
import dev.lethewind.vibewindow.Track
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max

fun sceneMix(scene: Scene): Map<Track, Float> = when (scene) {
    Scene.TOKYO -> levels(rain = 0.78f, thunder = 0.24f, rail = 0.10f, wind = 0.22f, lofi = 0.34f)
    Scene.ALPS -> levels(rail = 0.74f, wind = 0.44f, lofi = 0.18f)
    Scene.CABIN -> levels(rain = 0.24f, thunder = 0.08f, fire = 0.82f, wind = 0.18f, lofi = 0.16f)
    Scene.AURORA -> levels(wind = 0.56f, lofi = 0.49f)
    Scene.VIDEO -> levels(wind = 0.12f)
    Scene.PHOTO -> levels(rain = 0.28f, wind = 0.32f, lofi = 0.16f)
}

private fun levels(
    rain: Float = 0f,
    thunder: Float = 0f,
    fire: Float = 0f,
    rail: Float = 0f,
    wind: Float = 0f,
    lofi: Float = 0f
) = mapOf(
    Track.RAIN to rain, Track.THUNDER to thunder, Track.FIRE to fire,
    Track.RAIL to rail, Track.WIND to wind, Track.LOFI to lofi
)

internal const val SAMPLE_RATE = 48000
internal const val BLOCK_FRAMES = SAMPLE_RATE / 100
/** 200 ms. Scenes, presets, single faders, mute and ducking all cross over on this ramp. */
internal const val RAMP_FRAMES = SAMPLE_RATE / 5

/** Snapshot the caller's map once, outside the audio loop. */
internal class Mix @JvmOverloads constructor(
    levels: Map<Track, Float>,
    master: Float,
    externalLofi: Boolean = false,
    soundtrack: Boolean = false
) {
    val master = master.level()
    private val gains = FloatArray(Track.entries.size) { levels[Track.entries[it]].level() }
    val audible = this.master > 0f && (soundtrack || gains.any { it > 0f })

    init {
        // The network player shares this focus request, even with every other fader down.
        if (externalLofi) gains[Track.LOFI.ordinal] = 0f
    }

    operator fun get(track: Track): Float = gains[track.ordinal]

    private fun Float?.level() = if (this != null && isFinite()) coerceIn(0f, 1f) else 0f
}

private class Gain {
    private var value = 0f
    private var target = 0f
    private var step = 0f
    private var remaining = 0
    val silent: Boolean get() = value == 0f && target == 0f

    fun rampTo(level: Float) {
        if (target == level) return
        target = level
        remaining = RAMP_FRAMES // With an exact zero at the end of a fade.
        step = (target - value) / remaining
    }

    fun clear() {
        value = 0f
        target = 0f
        remaining = 0
    }

    fun next(): Float {
        // Measured from the end, so that thousands of small steps cannot add up to an offset.
        if (remaining > 0) value = target - step * --remaining
        return value
    }
}

internal class Voice(val track: Track, private val source: SoundSource, val position: Binaural) {
    private val gain = Gain()

    fun clearGain() = gain.clear()

    fun writeMono(positions: FloatBuffer, planar: FloatBuffer, level: Float): Boolean {
        gain.rampTo(level)
        val active = !gain.silent
        position.writeSource(positions, active)
        if (active) {
            repeat(PicoBridge.BLOCK) { planar.put(source.next() * gain.next()) }
        } else {
            repeat(PicoBridge.BLOCK) { planar.put(0f) }
        }
        return active
    }

    fun addTo(stereo: FloatArray, level: Float): Boolean {
        gain.rampTo(level)
        if (gain.silent) return false
        position.beginBlock(stereo.size / 2)
        for (i in stereo.indices step 2) {
            position.add(source.next(), gain.next(), stereo, i)
        }
        return true
    }
}

internal fun soundField() = arrayOf(
    Voice(Track.RAIN, Rain(), Binaural(0, 78)),
    Voice(Track.THUNDER, Thunder(), Binaural(135, 10)),
    Voice(Track.FIRE, Fire(), Binaural(-45, -10)),
    Voice(Track.RAIL, Rail(), Binaural(0, -74)),
    Voice(Track.WIND, Wind(0x15621d), Binaural(-90, 0)),
    Voice(Track.WIND, Wind(0x46382e), Binaural(90, 0)),
    Voice(Track.LOFI, ChordPad(), Binaural(0, 8, orbitSeconds = 32))
)

// Link the channels so that a loud transient preserves the interaural level ratio.
internal fun limiterGain(left: Float, right: Float): Float {
    val peak = max(abs(left), abs(right))
    if (peak <= 0.72f) return 1f
    val excess = peak - 0.72f
    return (0.72f + 0.24f * (excess / (excess + 0.24f))) / peak
}

internal class SoundscapeMixer(
    private val voices: Array<Voice> = soundField(),
    private var pico: PicoRenderer? = null
) : AutoCloseable {
    private val master = Gain()
    private val bell = Chime()
    val ringing: Boolean get() = bell.ringing
    val muted: Boolean get() = master.silent

    @JvmOverloads
    fun chime(resting: Boolean = true) = bell.strike(resting)

    // Close on the rendering thread after synchronizing with the sole pose producer.
    @Synchronized
    fun pushPose(pose: ByteBuffer): Boolean = pico?.pushPose(pose) ?: false

    @Synchronized
    override fun close() {
        pico?.close()
        pico = null
    }

    private fun mixVoices(stereo: FloatArray, mix: Mix, startNs: Long): Boolean {
        val renderer = pico
        if (renderer != null) {
            try {
                return renderer.render(voices, mix, stereo, startNs)
            } catch (error: IllegalStateException) {
                PicoRenderer.fallback(renderer.route, "embedded_verified", error)
            } catch (error: LinkageError) {
                PicoRenderer.fallback(renderer.route, "embedded_verified", error)
            }
            close()
            stereo.fill(0f)
        }
        var playing = false
        for (voice in voices) {
            if (voice.addTo(stereo, mix[voice.track])) playing = true
        }
        return playing
    }

    /** Return false for an entirely idle block, so the output can drain and sleep. */
    @JvmOverloads
    fun render(
        stereo: FloatArray,
        mix: Mix,
        focusGain: Float = 1f,
        startNs: Long = System.nanoTime()
    ): Boolean {
        stereo.fill(0f)
        master.rampTo(mix.master * focusGain)
        if (master.silent) {
            bell.silence()
            return false
        }

        val playing = mixVoices(stereo, mix, startNs) || bell.ringing
        // The bell keeps its own short room. It never enters the native source list.
        bell.addTo(stereo)
        for (i in stereo.indices step 2) {
            val left = stereo[i]
            val right = stereo[i + 1]
            val gain = master.next() * limiterGain(left, right)
            stereo[i] = left * gain
            stereo[i + 1] = right * gain
        }
        if (master.silent) {
            // The next mix can arrive before the output has finished draining.
            for (voice in voices) voice.clearGain()
            bell.silence()
        }
        return playing
    }
}
