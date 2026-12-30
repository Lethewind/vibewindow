package dev.lethewind.vibewindow.audio

import dev.lethewind.vibewindow.Track
import java.nio.ByteBuffer

/** One focus request covers synthesized sound, the radio and the video's original sound. */
interface Soundscape : AutoCloseable {
    fun setMix(levels: Map<Track, Float>, master: Float, externalLofi: Boolean = false, soundtrack: Boolean = false)
    fun setActive(active: Boolean, coexist: Boolean = false)
    /** Synchronous, borrowed PicoBridge pose, timestamped on the playback clock. */
    fun pushPose(pose: ByteBuffer): Boolean = false
    /** The persisted native spatial audio switch. Safe to flip while playing. */
    fun setNative(enabled: Boolean) = Unit
    /** Window centre relative to the listening anchor, metres; sources turn with it. */
    fun placeWindow(x: Float, y: Float, z: Float) = Unit
    /** Falling notes lead into a rest, rising ones back to work. */
    fun chime(resting: Boolean = true)
}
