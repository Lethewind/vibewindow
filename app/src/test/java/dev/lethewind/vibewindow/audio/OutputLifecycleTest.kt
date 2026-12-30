package dev.lethewind.vibewindow.audio

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioTrack
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import dev.lethewind.vibewindow.BuildConfig
import dev.lethewind.vibewindow.Scene
import dev.lethewind.vibewindow.StageAction
import dev.lethewind.vibewindow.VibeWindow
import dev.lethewind.vibewindow.WindowSession
import dev.lethewind.vibewindow.testDocuments
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.util.ReflectionHelpers
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(PicoTestRunner::class)
@Config(application = Application::class, sdk = [35], shadows = [OutputLifecycleTest.BufferedTrack::class])
class OutputLifecycleTest {
    // Keep the simulated device buffer full so the real worker yields between writes.
    @Implements(AudioTrack::class)
    class BufferedTrack : ShadowAudioTrack() {
        @Volatile var writableBlocks = 0
        // The left channel of every accepted block.
        val heard = java.util.Collections.synchronizedList(mutableListOf<Float>())

        @Implementation
        protected fun write(data: FloatArray, offset: Int, size: Int, mode: Int): Int {
            check(offset >= 0 && size > 0 && offset + size <= data.size)
            check(mode == AudioTrack.WRITE_NON_BLOCKING)
            if (writableBlocks == 0) return 0
            writableBlocks--
            for (i in offset until offset + size step 2) heard.add(data[i])
            return size
        }
    }

    private val app = RuntimeEnvironment.getApplication()
    private val audio = shadowOf(app.getSystemService(AudioManager::class.java))
    private val changes = mutableListOf<Boolean>()
    private var onOutput: ((Float) -> Unit)? = null
    private val gains = mutableListOf<Float>()
    private val sound = SpatialSoundscape(app) {
        changes.add(it > 0f)
        gains.add(it)
        onOutput?.invoke(it)
    }
    private val worker = ReflectionHelpers.getField<Handler>(sound, "worker")

    private fun currentMixer(): SoundscapeMixer = ReflectionHelpers.getField(sound, "mixer")

    private fun currentRenderer(): PicoRenderer? = ReflectionHelpers.getField(currentMixer(), "pico")

    private fun currentTrack(): AudioTrack {
        val session = ReflectionHelpers.getField<Any>(sound, "session")
        return ReflectionHelpers.getField(session, "output")
    }

    private fun drainWorker() {
        val reached = CountDownLatch(1)
        assertTrue(worker.post { reached.countDown() })
        assertTrue(reached.await(4, TimeUnit.SECONDS))
    }

    private fun deliver() {
        drainWorker()
        shadowOf(Looper.getMainLooper()).idle()
    }

    // The lifecycle cases below exercise the native engine, which is off by default.
    @Before fun switchNativeOn() = sound.setNative(true)

    @After fun shutdown() {
        sound.close()
        sound.close()
        worker.looper.thread.join(4000)
        assertFalse(worker.looper.thread.isAlive)
    }

    @Test fun nativeEngineStaysOffUntilSwitchedOn() {
        sound.setNative(false)
        sound.setMix(sceneMix(Scene.TOKYO), 1f)
        sound.setActive(true)
        deliver()
        assertNull(currentRenderer())
    }

    @Test fun libraryLoadFailureUsesTheOriginalKotlinMix() {
        val voices = soundField()
        val renderer = PicoRenderer.open(app.assets, voices.size) { _, _, _ ->
            throw UnsatisfiedLinkError("missing libpico.so")
        }
        assertNull(renderer)
        val messages = ShadowLog.getLogsForTag("PicoAcoustics")
        assertTrue(messages.any { it.msg.contains("engine=kotlin") && it.msg.contains("UnsatisfiedLinkError") })
        val fallback = SoundscapeMixer(voices, renderer)
        val original = SoundscapeMixer()
        val actual = FloatArray(2 * BLOCK_FRAMES)
        val expected = FloatArray(2 * BLOCK_FRAMES)
        val mix = Mix(sceneMix(Scene.TOKYO), 1f)
        repeat(8) {
            assertTrue(fallback.render(actual, mix))
            original.render(expected, mix)
            assertArrayEquals(expected, actual, 0f)
        }
    }

    @Test fun muteDrainsAndReleasesThenWakeCreatesAFreshRenderer() {
        val levels = sceneMix(Scene.TOKYO)
        sound.setMix(levels, 1f)
        sound.setActive(true)
        deliver()
        val request = audio.lastAudioFocusRequest
        val original = currentMixer()
        val renderer = currentRenderer()
        if (System.getProperty("pico.hostLibrary") == null) assertNull(renderer) else assertNotNull(renderer)
        val track = shadowOf(currentTrack()) as BufferedTrack
        sound.setMix(levels, 0f)
        track.writableBlocks = 100
        for (i in 1..100) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
            drainWorker()
            if (audio.lastAbandonedAudioFocusRequest != null) break
        }
        assertSame(request.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        assertFalse(original.pushPose(ByteBuffer.allocate(0)))
        if (renderer != null) assertThrows(IllegalStateException::class.java) { renderer.latencyFrames }
        sound.setMix(levels, 1f)
        deliver()
        assertNotSame(original, currentMixer())
        if (renderer != null) assertNotNull(currentRenderer())
    }

    private fun pump(track: BufferedTrack, blocks: Int) {
        track.writableBlocks = blocks
        for (i in 1..400) {
            if (track.writableBlocks == 0) return
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
            drainWorker()
        }
        fail("The output stopped asking for data")
    }

    @Test fun stoppingPlaysTheRampToSilenceBeforeFocusIsReturned() {
        sound.setMix(sceneMix(Scene.ALPS), 1f)
        sound.setActive(true)
        deliver()
        val track = shadowOf(currentTrack()) as BufferedTrack
        pump(track, 40)
        val before = track.heard.size
        assertNull(audio.lastAbandonedAudioFocusRequest)
        track.writableBlocks = 100
        sound.setActive(false)
        deliver()
        assertNotNull(audio.lastAbandonedAudioFocusRequest)
        val tail = track.heard.drop(before)
        assertTrue("Only ${tail.size} frames", tail.size in RAMP_FRAMES..RAMP_FRAMES + 40 * BLOCK_FRAMES)
        assertTrue(tail.takeLast(RAMP_FRAMES).take(RAMP_FRAMES / 2).any { kotlin.math.abs(it) > .001f })
        assertEquals(0f, tail.last(), 0f)
        assertTrue(tail.takeLast(48).all { kotlin.math.abs(it) < .01f })
    }

    @Test fun aBellAloneOnlyBorrowsFocusAndContinuousSoundThenAsksForItsOwn() {
        sound.setMix(emptyMap(), 1f)
        sound.setActive(true)
        deliver()
        assertNull(audio.lastAudioFocusRequest)
        sound.chime(resting = true)
        deliver()
        val bell = audio.lastAudioFocusRequest.audioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, bell.focusGain)
        sound.setMix(sceneMix(Scene.TOKYO), 1f)
        deliver()
        assertSame(bell, audio.lastAbandonedAudioFocusRequest)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, audio.lastAudioFocusRequest.audioFocusRequest.focusGain)
    }

    @Test fun quickUnmuteDiscardsTheOldRoomWhileKeepingTrackAndFocus() {
        val levels = sceneMix(Scene.TOKYO)
        sound.setMix(levels, 1f)
        sound.setActive(true)
        deliver()
        drainWorker()
        val original = currentMixer()
        val room = currentRenderer()
        val track = currentTrack()
        val request = audio.lastAudioFocusRequest
        val output = shadowOf(track) as BufferedTrack
        sound.setMix(levels, 0f)
        drainWorker()
        // Accept the queued block and the whole ramp, then stall the silent drain.
        output.writableBlocks = RAMP_FRAMES / BLOCK_FRAMES + 1
        for (i in 1..100) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
            drainWorker()
            if (output.writableBlocks == 0) break
        }
        assertTrue(original.muted)
        sound.setMix(sceneMix(Scene.AURORA), 1f)
        deliver()
        assertSame(track, currentTrack())
        assertSame(request, audio.lastAudioFocusRequest)
        assertNotSame(original, currentMixer())
        if (room != null) {
            assertThrows(IllegalStateException::class.java) { room.latencyFrames }
            assertNotNull(currentRenderer())
        }
    }

    @Test fun transientLossResumesButPermanentLossNeedsAnExplicitStart() {
        sound.setMix(sceneMix(Scene.TOKYO), 1f)
        sound.setActive(true)
        deliver()
        assertEquals(listOf(true), changes)
        val request = audio.lastAudioFocusRequest
        val attributes = request.audioFocusRequest.audioAttributes
        assertTrue(attributes.isContentSpatialized)
        assertEquals(AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER, attributes.spatializationBehavior)
        fun change(event: Int) {
            worker.post { request.listener.onAudioFocusChange(event) }
            deliver()
        }
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(changes.last())
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(changes.last())
        change(AudioManager.AUDIOFOCUS_LOSS)
        assertSame(request.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        sound.setMix(sceneMix(Scene.CABIN), 1f)
        sound.chime()
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertSame(request, audio.lastAudioFocusRequest)
        assertEquals(listOf(true, false, true, false), changes)
        sound.setActive(true)
        deliver()
        assertNotSame(request, audio.lastAudioFocusRequest)
        assertTrue(changes.last())
        change(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue(changes.last())
    }

    @Test fun pendingOutputFromBeforeSleepCannotAuthorizeADeniedWake() {
        sound.setMix(sceneMix(Scene.AURORA), 1f)
        sound.setActive(true)
        drainWorker()
        val first = audio.lastAudioFocusRequest
        sound.setActive(false)
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        sound.setActive(true)
        deliver()
        assertSame(first.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        assertNotSame(first, audio.lastAudioFocusRequest)
        assertFalse(changes.contains(true))
    }

    @Test fun coexistDucksAndRestoresEvenWhenOnlyTheOriginalTrackIsAudible() {
        sound.setMix(emptyMap(), .32f, soundtrack = true)
        sound.setActive(true, coexist = true)
        deliver()
        val shared = audio.lastAudioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, shared.audioFocusRequest.focusGain)
        fun event(change: Int) {
            worker.post { shared.listener.onAudioFocusChange(change) }
            deliver()
        }
        event(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(.2f, gains.last())
        assertTrue(changes.all { it })
        event(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1f, gains.last())
        event(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(0f, gains.last())
        event(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1f, gains.last())
        sound.setActive(true, coexist = false)
        deliver()
        assertSame(shared.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        val exclusive = audio.lastAudioFocusRequest
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, exclusive.audioFocusRequest.focusGain)
        event(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(1f, gains.last())
        worker.post { exclusive.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) }
        deliver()
        assertEquals(0f, gains.last())
        sound.setActive(false)
        deliver()
        assertSame(exclusive.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        worker.post { exclusive.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN) }
        deliver()
        assertEquals(0f, gains.last())
    }

    @Test fun changingPolicyDropsAnOldPendingGrantEvenIfTheNewRequestIsDenied() {
        sound.setMix(sceneMix(Scene.TOKYO), 1f)
        sound.setActive(true)
        drainWorker()
        val first = audio.lastAudioFocusRequest
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        sound.setActive(true, coexist = true)
        deliver()
        assertSame(first.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
        assertFalse(changes.contains(true))
        assertNotSame(first, audio.lastAudioFocusRequest)
    }

    @Test fun roundTripKeepsTheSameTrackFocusAndDuckedRadioAcrossTheReturnGap() {
        val window = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val portal = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        // Keep daylight gain constant while comparing focus ducking across the handoff.
        val session = WindowSession(app, ::sceneMix, localTime = { LocalTime.NOON })
        val streams = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60000, 5) }
        ShadowMediaPlayer.setCreateListener { _, player -> streams.add(player) }
        val clock = shadowOf(Looper.getMainLooper())
        var created = 0
        fun mount(owner: ComponentActivity, inPortal: Boolean): VibeWindow {
            val action = StageAction(inPortal, owner, session.playback::beginHandoff)
            val view = VibeWindow(owner, action, session) { context, notify ->
                assertSame(app, context)
                created++
                onOutput = notify
                sound
            }
            owner.setContentView(view)
            return view
        }
        fun leave(view: VibeWindow, label: String) {
            val button = view.descendants.filterIsInstance<TextView>().single { it.text == label }
            assertTrue(button.performClick())
            (view.context as ComponentActivity).setContentView(View(view.context))
            assertFalse(view.isAttachedToWindow)
        }
        try {
            session.setSpatialAudio(true)
            session.setCoexist(true)
            session.setRadio("https://example.org/stream", true)
            val first = mount(window.get(), false)
            deliver()
            clock.idleFor(Duration.ofMillis(10))
            val request = audio.lastAudioFocusRequest
            val track = currentTrack()
            val renderer = currentRenderer()
            if (System.getProperty("pico.hostLibrary") != null) {
                assertEquals(BuildConfig.PICO_ROUTE, checkNotNull(renderer).route.name)
            }
            val mixer = currentMixer()
            worker.post { request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) }
            deliver()
            val ducked = streams.single().leftVolume
            assertTrue(ducked > 0f)
            leave(first, "进入透视")
            window.pause().stop()
            clock.idleFor(Duration.ofMillis(24))
            val stage = mount(portal.get(), true)
            deliver()
            assertSame(track, currentTrack())
            assertSame(mixer, currentMixer())
            assertSame(renderer, currentRenderer())
            val pose = ByteBuffer.allocateDirect(PicoBridge.POSE_BYTES).order(ByteOrder.nativeOrder())
            pose.putLong(0, System.nanoTime()).putFloat(32, 1f)
            session.playback.pushPose(pose)
            // A duplicate timestamp is rejected by the same native pose queue.
            assertFalse(sound.pushPose(pose))
            if (renderer != null) assertTrue(sound.pushPose(pose.putLong(0, pose.getLong(0) + 1)))
            leave(stage, "返回窗口")
            portal.pause().stop()
            clock.idleFor(Duration.ofMillis(603))
            deliver()
            assertTrue(streams.single().isReallyPlaying)
            assertNull(audio.lastAbandonedAudioFocusRequest)
            window.restart().start().resume()
            mount(window.get(), false)
            deliver()
            assertEquals(1, created)
            assertSame(request, audio.lastAudioFocusRequest)
            assertSame(track, currentTrack())
            assertSame(mixer, currentMixer())
            assertSame(renderer, currentRenderer())
            assertEquals(AudioTrack.PLAYSTATE_PLAYING, track.playState)
            assertEquals(listOf(1f, .2f), gains)
            assertEquals(ducked, streams.single().leftVolume)
            window.pause().stop()
            worker.looper.thread.join(4000)
            if (renderer != null) assertThrows(IllegalStateException::class.java) { renderer.latencyFrames }
            assertSame(request.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
            assertEquals(ShadowMediaPlayer.State.END, streams.single().state)
        } finally {
            window.destroy()
            portal.destroy()
        }
    }

    @Test fun losingFocusDuringHandoffDoesNotGiveTheReturningWindowPermissionToReclaimIt() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val session = WindowSession(app, ::sceneMix)
        val owner = activity.get()
        try {
            owner.setContentView(VibeWindow(owner, session = session, soundFactory = { _, notify ->
                onOutput = notify
                sound
            }))
            deliver()
            val first = audio.lastAudioFocusRequest
            session.playback.beginHandoff()
            owner.setContentView(View(owner))
            worker.post { first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS) }
            deliver()
            assertSame(first.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)
            owner.setContentView(VibeWindow(owner, session = session, soundFactory = { _, _ ->
                error("Returning to the same session recreated the engine")
            }))
            deliver()
            assertSame(first, audio.lastAudioFocusRequest)
            assertEquals(listOf(true, false), changes)
            session.resetMix()
            deliver()
            assertNotSame(first, audio.lastAudioFocusRequest)
            assertTrue(changes.last())
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test fun foregroundWindowRespectsLostFocusDuringFallbackAndDeniedWake() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var elapsed = 0L
        val session = WindowSession(app, ::sceneMix, testDocuments()) { elapsed }
        val streams = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(60000, 5) }
        ShadowMediaPlayer.setCreateListener { _, player -> streams.add(player) }
        try {
            val window = VibeWindow(activity.get(), session = session, soundFactory = { _, notify ->
                onOutput = notify
                sound
            })
            activity.get().setContentView(window)
            val clip = Uri.parse("content://documents/broken")
            session.importMedia(Scene.VIDEO, clip)
            deliver()
            val first = audio.lastAudioFocusRequest
            worker.post { first.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS) }
            deliver()
            session.mediaFailed(clip)
            deliver()
            assertEquals(Scene.TOKYO, session.state.scene)
            assertSame(first, audio.lastAudioFocusRequest)
            assertFalse(changes.last())

            session.setRadio("https://example.org/stream", true)
            deliver()
            assertNotSame(first, audio.lastAudioFocusRequest)
            assertEquals(1, streams.size)
            session.setSleep(15)
            elapsed = 900_000
            session.tick()
            audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            session.setSleep(0)
            deliver()
            assertFalse(changes.last())
            assertEquals(ShadowMediaPlayer.State.END, streams.single().state)
        } finally {
            activity.pause().stop().destroy()
        }
    }
}
