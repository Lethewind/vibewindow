package dev.lethewind.vibewindow

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import dev.lethewind.vibewindow.audio.Soundscape
import java.nio.ByteBuffer

/** Main-thread playback for the shared window session. No Activity, View or Surface is held here. */
internal class WindowPlayback(private val app: Context, private val session: WindowSession) {
    private val main = Handler(Looper.getMainLooper())
    private var visible = false
    private var handingOff = false
    private val expire = Runnable { cancelHandoff() }
    private val fade = object : Runnable {
        override fun run() {
            session.tick()
            if (handingOff && !visible) main.postDelayed(this, 50L)
        }
    }

    private var audio: Soundscape? = null
    private var playing = false
    private var coexist = false
    private var focusGain = 0f
    private var levels = emptyMap<Track, Float>()
    val video = LoopPlayer(app, session::mediaFailed, retainVideo = { handingOff })
    private val radio = LoopPlayer(app, failed = { uri ->
        if (playing && session.state.radioUrl == uri.toString()) session.radioFailed()
    })

    // Only an explicit host transition may outlive a pause. The old panel disappears before
    // the regular window is mounted, so waiting for its replacement to opt in is too late.
    fun beginHandoff() {
        if (!visible || !playing || handingOff) return
        handingOff = true
        main.postDelayed(expire, 2_000L)
    }

    fun cancelHandoff() {
        handingOff = false
        main.removeCallbacks(expire)
        main.removeCallbacks(fade)
        if (!visible) release()
    }

    fun resume(factory: (Context, (Float) -> Unit) -> Soundscape) {
        visible = true
        cancelHandoff()
        if (audio == null) audio = factory(app) { gain ->
            focusGain = if (playing) gain else 0f
            syncExternalAudio()
        }
        sync()
    }

    fun pause() {
        visible = false
        if (handingOff) {
            // The old View's tick is gone. Keep the sleep deadline and final fade running.
            if (session.state.sleepMinutes > 0 || session.gain < 1f) main.post(fade)
        } else release()
    }

    fun sync(requestPlayback: Boolean = false) {
        val output = audio ?: return
        val state = session.state
        val awake = !session.asleep
        levels = session.ambience.mix(state.levels)
        output.setNative(state.spatialAudio)
        output.setMix(levels, session.masterGain, state.radioOn, state.soundtrackGain > 0f)
        // Reattaching a host must neither restart a playing track nor reclaim lost focus.
        val policyChanged = coexist != state.coexist
        if (playing != awake || (awake && (requestPlayback || policyChanged))) {
            playing = awake
            coexist = state.coexist
            if (!awake || policyChanged) focusGain = 0f
            output.setActive(awake, coexist)
        }
        if (!awake || session.video == null) video.close()
        syncExternalAudio()
        if (!awake && handingOff) cancelHandoff()
    }

    fun chime() {
        val state = session.state
        if (playing && !state.muted && state.focusChime) audio?.chime(state.focus.resting)
    }

    fun placeWindow(x: Float, y: Float, z: Float) {
        audio?.placeWindow(x, y, z)
    }

    fun pushPose(pose: ByteBuffer) {
        if (playing) audio?.pushPose(pose)
    }

    private fun syncExternalAudio() {
        val state = session.state
        val master = session.masterGain * focusGain
        video.setGain(master * state.soundtrackGain)
        val volume = master * (levels[Track.LOFI] ?: 0f)
        val stream = playing && state.radioOn && volume > 0f
        radio.play(if (stream) Uri.parse(state.radioUrl) else null)
        radio.setGain(if (stream) volume else 0f)
    }

    private fun release() {
        if (playing) audio?.setActive(false)
        playing = false
        focusGain = 0f
        radio.close()
        video.close()
        audio?.close()
        audio = null
    }
}
