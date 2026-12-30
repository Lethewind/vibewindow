package dev.lethewind.vibewindow.audio

import dev.lethewind.vibewindow.Scene
import dev.lethewind.vibewindow.Track
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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
    // A short FIFO of generated frames, so that two renderers can read the same
    // samples while one crossfades into the other. Empty in steady state.
    private val samples = FloatArray(FIFO)
    private val gains = FloatArray(FIFO)
    private var written = 0
    private var read = 0
    private var marked = 0

    fun clearGain() {
        gain.clear()
        read = written
    }

    fun mark() {
        marked = read
    }

    fun rewind() {
        read = marked
    }

    // While two renderers overlap, each keeps its own place in the same samples.
    private var other = 0

    fun fork() {
        other = read
    }

    fun swap() {
        val here = read
        read = other
        other = here
    }

    private val silent get() = gain.silent && read == written

    private fun pull(): Int {
        if (read == written) {
            val slot = written and (FIFO - 1)
            samples[slot] = source.next()
            gains[slot] = gain.next()
            written++
        }
        return read++ and (FIFO - 1)
    }

    fun writeMono(positions: FloatBuffer, planar: FloatBuffer, level: Float): Boolean {
        gain.rampTo(level)
        val active = !silent
        position.writeSource(positions, active)
        if (active) {
            repeat(PicoBridge.BLOCK) {
                val slot = pull()
                planar.put(samples[slot] * gains[slot])
            }
        } else {
            repeat(PicoBridge.BLOCK) { planar.put(0f) }
        }
        return active
    }

    fun addTo(stereo: FloatArray, level: Float): Boolean {
        gain.rampTo(level)
        if (silent) return false
        position.beginBlock(stereo.size / 2)
        for (i in stereo.indices step 2) {
            val slot = pull()
            position.add(samples[slot], gains[slot], stereo, i)
        }
        return true
    }

    private companion object {
        const val FIFO = 2048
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

private const val POSE_SLOTS = 16

/** 20 ms between engines. */
internal const val SWITCH_FRAMES = BLOCK_FRAMES * 2

internal class SoundscapeMixer(
    private val voices: Array<Voice> = soundField(),
    private var pico: PicoRenderer? = null,
    /** Receives a renderer the audio loop has finished with. */
    private val retire: (PicoRenderer) -> Unit = { it.reportAndClose() }
) : AutoCloseable {
    private val master = Gain()
    private val bell = Chime()
    val ringing: Boolean get() = bell.ringing
    val muted: Boolean get() = master.silent

    // Other threads hand things over here; the audio loop never takes a monitor.
    private class Switch(val renderer: PicoRenderer?)
    private val requested = AtomicReference<Switch?>()
    // Single producer, single consumer, preallocated.
    private val poses = Array(POSE_SLOTS) {
        ByteBuffer.allocateDirect(PicoBridge.POSE_BYTES).order(ByteOrder.nativeOrder())
    }
    private val written = AtomicInteger()
    private val consumed = AtomicInteger()
    private var lastPoseNs = Long.MIN_VALUE // pose producer only
    @Volatile private var accepting = pico != null
    @Volatile var yaw = 0f
    private var previous: PicoRenderer? = null
    private var fade = 0
    private val scratch = FloatArray(BLOCK_FRAMES * 2)
    private var lastLeft = 0f
    private var lastRight = 0f
    private var holdLeft = 0f
    private var holdRight = 0f
    private var hold = 0

    @JvmOverloads
    fun chime(resting: Boolean = true) = bell.strike(resting)

    fun pushPose(pose: ByteBuffer): Boolean {
        if (!accepting || pose.remaining() < PicoBridge.POSE_BYTES) return false
        // Same rejection rule as the native queue, answered on the producer's thread.
        val start = pose.position()
        val time = pose.getLong(start)
        if (time <= lastPoseNs) return false
        for (field in 0 until 7) if (!pose.getFloat(start + 8 + 4 * field).isFinite()) return false
        lastPoseNs = time
        val head = written.get()
        // Full only while the loop sleeps; a later sample follows within one frame.
        if (head - consumed.get() >= POSE_SLOTS) return true
        val slot = poses[head and (POSE_SLOTS - 1)]
        for (word in 0 until PicoBridge.POSE_BYTES / 4) slot.putInt(word * 4, pose.getInt(start + word * 4))
        written.set(head + 1)
        return true
    }

    /** Any thread. The audio loop crossfades to [renderer], or to the Kotlin path for null. */
    fun switchTo(renderer: PicoRenderer?) {
        requested.getAndSet(Switch(renderer))?.renderer?.let(retire)
    }

    /** Call once the audio loop has stopped. */
    override fun close() {
        accepting = false
        requested.getAndSet(null)?.renderer?.close()
        previous?.close()
        previous = null
        pico?.close()
        pico = null
        fade = 0
        consumed.set(written.get())
    }

    private fun take() {
        if (fade > 0) return
        val next = requested.getAndSet(null) ?: return
        if (next.renderer === pico) return
        for (voice in voices) voice.fork()
        previous = pico
        previous?.fadeRoom()
        pico = next.renderer
        accepting = pico != null
        fade = SWITCH_FRAMES
        // The Kotlin path was idle while the native one played; drop its stale echoes.
        if (pico == null) for (voice in voices) voice.position.clear()
    }

    private fun path(renderer: PicoRenderer?, stereo: FloatArray, mix: Mix, startNs: Long): Boolean {
        if (renderer != null) {
            renderer.yaw = yaw
            return renderer.render(voices, mix, stereo, startNs)
        }
        var playing = false
        for (voice in voices) {
            if (voice.addTo(stereo, mix[voice.track])) playing = true
        }
        return playing
    }

    // A failed renderer is dropped and the Kotlin path replays the same frames.
    private fun safePath(renderer: PicoRenderer?, stereo: FloatArray, mix: Mix, startNs: Long): Boolean {
        for (voice in voices) voice.mark()
        if (renderer != null) {
            try {
                return path(renderer, stereo, mix, startNs)
            } catch (error: IllegalStateException) {
                drop(renderer, error)
            } catch (error: LinkageError) {
                drop(renderer, error)
            }
            for (voice in voices) {
                voice.rewind()
                voice.position.clear()
            }
            stereo.fill(0f)
        }
        return path(null, stereo, mix, startNs)
    }

    private fun drop(renderer: PicoRenderer, error: Throwable) {
        if (renderer === pico) {
            pico = null
            accepting = false
        }
        if (renderer === previous) previous = null
        // Glide from the last sample heard into the Kotlin path.
        holdLeft = lastLeft
        holdRight = lastRight
        hold = SWITCH_FRAMES / 2
        renderer.failure = error // reported by whoever retires it, off this thread
        retire(renderer)
    }

    private fun mixVoices(stereo: FloatArray, mix: Mix, startNs: Long): Boolean {
        take()
        var tail = consumed.get()
        val head = written.get()
        while (tail != head) {
            pico?.pushPose(poses[tail and (POSE_SLOTS - 1)])
            tail++
        }
        consumed.set(tail)
        var playing: Boolean
        if (fade > 0) {
            val old = previous
            for (voice in voices) voice.swap()
            var outgoing: Boolean
            try {
                outgoing = path(old, stereo, mix, startNs)
            } catch (error: IllegalStateException) {
                outgoing = false
                if (old != null) drop(old, error)
            }
            for (voice in voices) voice.swap()
            // The loop always renders BLOCK_FRAMES, so the scratch block matches.
            check(stereo.size == scratch.size)
            scratch.fill(0f)
            val incoming = safePath(pico, scratch, mix, startNs)
            for (i in stereo.indices step 2) {
                val t = 1f - maxOf(fade - i / 2, 0) / SWITCH_FRAMES.toFloat()
                stereo[i] += t * (scratch[i] - stereo[i])
                stereo[i + 1] += t * (scratch[i + 1] - stereo[i + 1])
            }
            fade = maxOf(fade - stereo.size / 2, 0)
            if (fade == 0) {
                previous?.let(retire)
                previous = null
            }
            playing = outgoing || incoming
        } else {
            playing = safePath(pico, stereo, mix, startNs)
        }
        var i = 0
        while (hold > 0 && i < stereo.size) {
            val t = hold / (SWITCH_FRAMES / 2f)
            stereo[i] += t * (holdLeft - stereo[i])
            stereo[i + 1] += t * (holdRight - stereo[i + 1])
            hold--
            i += 2
        }
        lastLeft = stereo[stereo.size - 2]
        lastRight = stereo[stereo.size - 1]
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
