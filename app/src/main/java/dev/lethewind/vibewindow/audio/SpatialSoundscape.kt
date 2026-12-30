package dev.lethewind.vibewindow.audio

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.atan2
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import dev.lethewind.vibewindow.Track
import java.nio.ByteBuffer
import java.util.concurrent.locks.LockSupport

class SpatialSoundscape(context: Context, private val outputChanged: (Float) -> Unit) : Soundscape {
    private val assets = context.applicationContext.assets
    private val audio = context.applicationContext.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .setIsContentSpatialized(true)
        .setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER)
        .build()
    private val thread = HandlerThread("VibeWindow audio", Process.THREAD_PRIORITY_AUDIO).apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    // The UI invalidates queued grants immediately, even while the worker is still stopping.
    private var playbackGeneration = 0L
    private var requestedCoexist = false

    // The UI can only publish a pose. The audio looper owns rendering, focus and teardown.
    @Volatile private var mixer: SoundscapeMixer? = null
    private var activeGeneration: Long? = null
    private var mixing = false
    private var mix = Mix(emptyMap(), 0f)
    private var session: Session? = null

    override fun pushPose(pose: ByteBuffer): Boolean = mixer?.pushPose(pose) ?: false

    override fun setMix(levels: Map<Track, Float>, master: Float, externalLofi: Boolean, soundtrack: Boolean) {
        val next = Mix(levels, master, externalLofi, soundtrack)
        enqueue {
            val wake = activeGeneration != null && !mix.audible && next.audible
            mix = next
            if (wake) {
                // A bell alone only borrowed the focus. Continuous sound asks for its own.
                if (session?.brief == true) session?.end()
                // A quick unmute can arrive after the fade but before AudioTrack drains.
                // Drop the previous scene's partial native block and reverberation tail.
                val previous = mixer
                if (previous != null && previous.muted) {
                    previous.close()
                    mixer = newMixer()
                }
                startSession()
            }
            if (!mix.audible && session?.suspended == true) session?.end()
        }
    }

    override fun setActive(active: Boolean, coexist: Boolean) {
        if (!active || requestedCoexist != coexist) playbackGeneration++
        requestedCoexist = coexist
        val generation = playbackGeneration
        enqueue {
            if (!active || mixing != coexist) session?.end()
            mixing = coexist
            activeGeneration = if (active) generation else null
            if (active && mix.audible) startSession()
        }
    }

    override fun chime(resting: Boolean) {
        enqueue {
            if (activeGeneration != null && mix.master > 0f) {
                startSession()
                session?.chime(resting)
            }
        }
    }

    @Synchronized
    private fun enqueue(action: Runnable) {
        if (!closed) worker.post(action)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        worker.postAtFrontOfQueue {
            session?.end()
            loader.shutdown()
            handoff.getAndSet(null)?.close()
            thread.quit()
        }
    }

    private fun startSession() {
        if (closed || session != null) return
        val next = Session()
        val granted = try {
            audio?.requestAudioFocus(next.request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } catch (_: RuntimeException) {
            false
        }
        if (granted) {
            session = next
            next.open()
        }
    }

    @Volatile private var wantsNative = false
    @Volatile private var windowYaw = 0f
    // Engines are opened and closed here, never in the audio loop.
    private val loader = Executors.newSingleThreadExecutor { task -> Thread(task, "pico-loader") }

    // A renderer on its way from the loader to the worker; close() collects strays.
    private val handoff = AtomicReference<PicoRenderer?>()

    private fun retire(renderer: PicoRenderer) {
        if (loader.isShutdown) renderer.reportAndClose() else loader.execute(renderer::reportAndClose)
    }

    override fun setNative(enabled: Boolean) {
        if (wantsNative == enabled || loader.isShutdown) return
        wantsNative = enabled
        worker.post {
            val target = mixer ?: return@post
            if (!enabled) {
                target.switchTo(null)
                return@post
            }
            val count = soundField().size
            loader.execute {
                val renderer = PicoRenderer.open(assets, count) ?: return@execute
                renderer.joinMidStream()
                handoff.getAndSet(renderer)?.close()
                val delivered = worker.post {
                    val arrived = handoff.getAndSet(null) ?: return@post
                    if (mixer === target && wantsNative) target.switchTo(arrived) else retire(arrived)
                }
                if (!delivered || closed) handoff.getAndSet(null)?.close()
            }
        }
    }

    override fun placeWindow(x: Float, y: Float, z: Float) {
        if (!x.isFinite() || !z.isFinite() || x == 0f && z == 0f) return
        val yaw = atan2(x, -z)
        if (yaw == windowYaw) return
        windowYaw = yaw
        worker.post { mixer?.yaw = yaw }
    }

    private fun newMixer(): SoundscapeMixer {
        val voices = soundField()
        // Off unless switched on; the Kotlin mixer is the safe path.
        val renderer = if (wantsNative) PicoRenderer.open(assets, voices.size) else null
        return SoundscapeMixer(voices, renderer, ::retire).also { it.yaw = windowYaw }
    }

    private inner class Session : Runnable, AudioManager.OnAudioFocusChangeListener {
        /** Nothing but the bell is audible, so other players may carry on beneath it. */
        val brief = !mix.audible
        val request: AudioFocusRequest = AudioFocusRequest.Builder(
            if (mixing || brief) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK else AudioManager.AUDIOFOCUS_GAIN
        )
            .setAudioAttributes(attributes)
            // Receive CAN_DUCK ourselves so the two external players follow the same curve as PCM.
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(this, worker)
            .build()

        @Volatile private var output: AudioTrack? = null
        val suspended: Boolean get() = output == null
        private val pcm = FloatArray(BLOCK_FRAMES * 2)
        private val timestamp = AudioTimestamp()
        private var renderedFrames = 0L
        private var nextStartNs = 0L
        private var offset = pcm.size
        private var bufferFrames = 0
        private var silentFrames = 0
        private var emptyWrites = 0
        private var rebuilt = false
        private var focusGain = 1f

        override fun onAudioFocusChange(change: Int) {
            // Android can deliver a late callback for an abandoned request.
            if (closed || session !== this) return
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    activeGeneration = null
                    end()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> suspendOutput()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                    if (mixing) adjustGain(.2f) else suspendOutput()
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (suspended) {
                        focusGain = 1f
                        open()
                    } else adjustGain(1f)
                }
            }
        }

        private fun suspendOutput() {
            if (mix.audible) releaseOutput() else end()
        }

        private fun adjustGain(gain: Float) {
            val track = output ?: return
            val generation = activeGeneration ?: return
            focusGain = gain
            main.post {
                if (!closed && generation == playbackGeneration && output === track) outputChanged(gain)
            }
        }

        fun chime(resting: Boolean) {
            if (!suspended) mixer?.chime(resting)
        }

        fun open() {
            if (closed) return
            if (activeGeneration == null) return
            val channels = AudioFormat.CHANNEL_OUT_STEREO
            val encoding = AudioFormat.ENCODING_PCM_FLOAT
            try {
                val minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE, channels, encoding)
                if (minimum <= 0) {
                    end()
                    return
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(channels)
                            .setEncoding(encoding)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(minimum, 3 * BLOCK_FRAMES * 2 * Float.SIZE_BYTES))
                    .build()
                output = track
                check(track.state == AudioTrack.STATE_INITIALIZED)
                bufferFrames = track.bufferSizeInFrames.coerceAtLeast(BLOCK_FRAMES)
                offset = pcm.size
                silentFrames = 0
                emptyWrites = 0
                renderedFrames = 0L
                nextStartNs = 0L
                mixer = newMixer()
                track.play()
                // Rebuilding a disconnected route must preserve any outstanding duck request.
                adjustGain(focusGain)
                worker.post(this)
            } catch (_: RuntimeException) {
                end()
            }
        }

        // AudioTrack timestamps and System.nanoTime share CLOCK_MONOTONIC. A full
        // buffer may be queued ahead of the listener. Re-anchor after startup
        // and once per second, using a wrapping 32-bit playback head delta.
        private fun blockStartNs(track: AudioTrack): Long {
            val now = System.nanoTime()
            var start = maxOf(now, nextStartNs)
            if (renderedFrames % SAMPLE_RATE == SAMPLE_RATE / 10L && track.getTimestamp(timestamp)) {
                val queued = (renderedFrames - timestamp.framePosition).toInt()
                // Correct a fast device clock too, without reversing adjacent block times.
                val presentation = timestamp.nanoTime + queued * 1_000_000_000L / SAMPLE_RATE
                start = maxOf(now, nextStartNs - 1_000_000L, presentation)
            }
            nextStartNs = start + BLOCK_FRAMES * 1_000_000_000L / SAMPLE_RATE
            renderedFrames += BLOCK_FRAMES
            return start
        }

        override fun run() {
            if (closed) return
            val track = output ?: return
            val mixer = mixer ?: return
            if (offset == pcm.size) {
                // Push a buffer of zeros after a fade or the bell tail before
                // flushing the device, otherwise queued audio would be cut off.
                if (silentFrames >= bufferFrames && !mix.audible && !mixer.ringing) {
                    end(fade = false)
                    return
                }
                val playing = mixer.render(pcm, mix, focusGain, blockStartNs(track))
                silentFrames = if (playing) 0 else silentFrames + BLOCK_FRAMES
                offset = 0
            }

            val written = try {
                track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
            } catch (_: RuntimeException) {
                end(fade = false)
                return
            }
            when {
                written == AudioTrack.ERROR_DEAD_OBJECT && !rebuilt -> {
                    rebuilt = true
                    releaseOutput(fade = false)
                    open()
                }
                written < 0 -> end(fade = false)
                written == 0 -> {
                    if (++emptyWrites >= 200) end(fade = false) else worker.postDelayed(this, 5L)
                }
                else -> {
                    emptyWrites = 0
                    offset += written
                    worker.post(this)
                }
            }
        }

        /**
         * Play one last ramp to zero before the track closes, instead of cutting the waveform.
         * This runs on the audio looper in real time. A device that stops accepting data ends it early.
         */
        private fun fadeOut(track: AudioTrack, source: SoundscapeMixer) {
            if (source.muted) return
            var stalled = 0
            while (true) {
                while (offset < pcm.size) {
                    val written = track.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                    if (written < 0) return
                    if (written > 0) {
                        offset += written
                        stalled = 0
                    } else {
                        if (++stalled > 12) return
                        LockSupport.parkNanos(5_000_000L)
                    }
                }
                if (source.muted) break
                source.render(pcm, mix, 0f, blockStartNs(track))
                offset = 0
            }
            // The end of the ramp is still queued in the device.
            LockSupport.parkNanos(bufferFrames * 1_000_000_000L / SAMPLE_RATE)
        }

        private fun releaseOutput(fade: Boolean = true) {
            worker.removeCallbacks(this)
            val track = output ?: return
            output = null
            val previous = mixer
            mixer = null
            main.post { if (!closed) outputChanged(0f) }
            if (fade && previous != null) runCatching { fadeOut(track, previous) }
            previous?.close()
            // A disconnected route can fail on pause; still release the track and focus.
            runCatching {
                track.pause()
                track.flush()
            }
            runCatching { track.release() }
        }

        fun end(fade: Boolean = true) {
            if (session !== this) return
            session = null
            releaseOutput(fade)
            runCatching { audio?.abandonAudioFocusRequest(request) }
        }
    }
}
