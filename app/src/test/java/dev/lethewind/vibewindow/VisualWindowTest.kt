package dev.lethewind.vibewindow

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.descendants
import dev.lethewind.vibewindow.audio.Soundscape
import dev.lethewind.vibewindow.audio.sceneMix
import dev.lethewind.vibewindow.controls.ControlDeck
import dev.lethewind.vibewindow.widgets.WidgetLayer
import dev.lethewind.vibewindow.widgets.FlipClock
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualWindowTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java)
    private lateinit var window: VibeWindow
    private lateinit var session: WindowSession
    private var elapsed = 0L
    private val output = RecordingOutput()
    private lateinit var outputChanged: (Float) -> Unit
    private var width = 1280
    private var height = 800

    private class RecordingOutput : Soundscape {
        var audible = false
        var closed = false
        var volume = 0f
        var levels = emptyMap<Track, Float>()
        var chimes = 0
        var activationCount = 0
        var externalLofi = false
        var mixing = false
        var hasSoundtrack = false
        override fun setMix(levels: Map<Track, Float>, master: Float, externalLofi: Boolean, soundtrack: Boolean) {
            this.levels = levels
            hasSoundtrack = soundtrack
            volume = master
            this.externalLofi = externalLofi
        }
        override fun setActive(active: Boolean, coexist: Boolean) {
            mixing = coexist
            audible = active
            if (active) activationCount++
        }
        override fun close() { closed = true }
        val bells = mutableListOf<Boolean>()
        override fun chime(resting: Boolean) {
            chimes++
            bells += resting
        }
    }

    @Before fun mount() {
        val context = activity.setup().get()
        session = WindowSession(context, ::sceneMix, testDocuments(), localTime = { LocalTime.NOON }) { elapsed }
        window = VibeWindow(context, session = session, soundFactory = { _, listener ->
            outputChanged = listener
            output
        })
        context.setContentView(window)
        layout()
        assertTrue(output.audible)
    }

    @After fun release() {
        activity.pause().stop().destroy()
        assertTrue(output.closed)
    }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260))
        window.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        window.layout(0, 0, width, height)
    }

    private fun snapshot(name: String): IntArray {
        layout()
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        window.draw(Canvas(image))
        val pixels = IntArray(width * height)
        image.getPixels(pixels, 0, width, 0, 0, width, height)
        val sampledColors = (pixels.indices step 137).mapTo(mutableSetOf()) { pixels[it] }
        assertTrue("$name looks blank", sampledColors.size > 100)
        val file = File(System.getProperty("vibe.visualDir"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
        return pixels
    }

    private fun tap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            try {
                assertTrue(window.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        layout()
    }

    private fun control(label: String): View {
        layout()
        val visible = window.descendants.filter { it.isShown }
        return visible.firstOrNull { it.contentDescription == label }
            ?: visible.filterIsInstance<TextView>().firstOrNull { it.text.toString() == label }
            ?: error("Missing control $label")
    }

    private fun tapLabel(label: String) {
        val target = control(label)
        // Scroll like a user would when a panel is taller than the window.
        if (target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)) layout()
        val bounds = Rect(0, 0, target.width, target.height)
        window.offsetDescendantRectToMyCoords(target, bounds)
        assertTrue("$label outside window", bounds.intersect(0, 0, width, height))
        tap(bounds.exactCenterX(), bounds.exactCenterY())
    }

    @Test fun hostSwitchPreservesAnActiveSessionAndStageButtonFollowsTheDock() {
        session.selectScene(Scene.CABIN)
        session.setLevel(Track.FIRE, 0.4f)
        session.setSleep(30)
        session.toggleFocus()
        val context = activity.get()
        val stageOutput = RecordingOutput()
        var exited = false
        val action = StageAction(inPortal = true) { exited = true }
        window = VibeWindow(context, action, session) { _, _ -> stageOutput }
        elapsed = 4_000
        context.setContentView(window)
        layout()
        assertTrue(output.closed)
        assertTrue(stageOutput.audible)
        assertEquals(0.4f, stageOutput.levels[Track.FIRE])
        assertEquals(1_796, session.state.sleepRemainingSeconds)
        assertEquals(1_496, session.state.focus.remainingSeconds)
        val button = control("返回窗口")
        snapshot("stage-content")
        tapLabel("一键纯净")
        assertFalse(button.isShown)
        tap(640f, 390f)
        tapLabel("返回窗口")
        assertTrue(exited)
    }

    @Test fun overlappingStageHandoffIgnoresLateDetachAndExpiryThenStopsNormally() {
        val old = window
        val owner = activity.get()
        val starts = output.activationCount
        val resumed = RecordingOutput()
        session.playback.beginHandoff()
        window = VibeWindow(owner, StageAction(true) {}, session) { _, _ -> resumed }
        owner.addContentView(window, ViewGroup.LayoutParams(width, height))
        (old.parent as ViewGroup).removeView(old)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertTrue(output.audible)
        assertFalse(output.closed)
        assertEquals(0, resumed.activationCount)
        assertEquals(starts, output.activationCount)
        activity.pause()
        assertFalse(output.audible)
        assertTrue(output.closed)
        activity.resume()
        assertTrue(resumed.audible)
    }

    @Test fun aMissingDestinationHasABoundedLifetimeAndADeniedTransitionDoesNotDelayPause() {
        val owner = activity.get()
        session.playback.beginHandoff()
        session.playback.cancelHandoff()
        assertTrue(output.audible)
        activity.pause()
        assertFalse(output.audible)
        activity.resume()
        val next = RecordingOutput()
        window = VibeWindow(owner, StageAction(true) {}, session) { _, _ -> next }
        owner.setContentView(window)
        session.playback.beginHandoff()
        owner.setContentView(View(owner))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(next.audible)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1400))
        assertTrue(next.closed)
        assertFalse(next.audible)
    }

    @Test fun sleepDeadlineStillFadesAndStopsOutputWithNeitherHostPresent() {
        session.setSleep(15)
        elapsed = 899_500L
        session.tick()
        val remainingGain = output.volume
        session.playback.beginHandoff()
        activity.get().setContentView(View(activity.get()))
        elapsed += 250L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        assertTrue(output.audible && output.volume > 0f && output.volume < remainingGain)
        elapsed += 250L
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        assertTrue(session.asleep)
        assertFalse(output.audible)
        assertTrue(output.closed)
    }

    @Test fun overlappingHostsHandOffPlaybackAndKeepTheNewPickerRegistered() {
        val old = window
        val next = RecordingOutput()
        val context = activity.get()
        window = VibeWindow(context, StageAction(inPortal = true) {}, session) { _, _ -> next }
        context.addContentView(window, ViewGroup.LayoutParams(width, height))
        layout()
        assertTrue(old.isAttachedToWindow)
        assertFalse(old.keepScreenOn)
        assertFalse(output.audible)
        assertTrue(next.audible)
        (old.parent as ViewGroup).removeView(old)
        session.selectScene(Scene.VIDEO)
        val request = shadowOf(context).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        val clip = Uri.parse("content://documents/selected")
        assertTrue(context.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
            Intent().setData(clip)))
        assertEquals(clip, session.video)
        assertTrue(next.audible)
        val back = RecordingOutput()
        val stage = window
        window = VibeWindow(context, session = session, soundFactory = { _, _ -> back })
        context.addContentView(window, ViewGroup.LayoutParams(width, height))
        session.selectScene(Scene.AURORA)
        assertFalse(next.audible)
        assertTrue(next.closed)
        assertTrue(back.audible)
        assertEquals(sceneMix(Scene.AURORA), back.levels)
        assertEquals(sceneMix(Scene.VIDEO), next.levels)
        (stage.parent as ViewGroup).removeView(stage)
        assertTrue(back.audible)
    }

    @Test fun portalWithWrappedContextUsesTheStageOwnerForPendingResultsBackAndPause() {
        val owner = activity.get()
        session.selectScene(Scene.VIDEO)
        val pending = shadowOf(owner).nextStartedActivityForResult
        val stage = RecordingOutput()
        val exit = StageAction(inPortal = true, owner = owner) {}
        window = VibeWindow(owner.application, exit, session) { _, _ -> stage }
        owner.setContentView(window)
        layout()
        val clip = Uri.parse("content://documents/crossing")
        assertTrue(owner.activityResultRegistry.dispatchResult(pending.requestCode, Activity.RESULT_OK,
            Intent().setData(clip)))
        assertEquals(clip, session.video)
        session.toggleControls()
        owner.onBackPressedDispatcher.onBackPressed()
        assertTrue(session.state.controlsVisible)
        activity.pause()
        assertFalse(stage.audible)
        assertFalse(window.keepScreenOn)
        activity.resume()
        assertTrue(stage.audible)
        assertFalse(output.audible)
    }

    @Test fun sceneDockChangesFrameAndBrightnessAndLaunchesTheDocumentPicker() {
        tapLabel("场景")
        tapLabel("雪山列车")
        assertEquals(Scene.ALPS, session.state.scene)
        assertEquals(sceneMix(Scene.ALPS), output.levels)
        assertTrue(control("列车舷窗").isSelected)
        snapshot("scenes")
        tapLabel("暖木")
        tapLabel("景观亮度")
        assertEquals(FrameStyle.WOOD, session.state.frame)
        assertEquals(0.5f, session.state.brightness, 0.02f)
        tapLabel("导入本地视频")
        val picker = shadowOf(activity.get()).nextStartedActivity
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.action)
        assertTrue(picker.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        assertEquals(Scene.ALPS, session.state.scene)
        tapLabel("关闭面板")
        tapLabel("一键纯净")
        assertFalse(session.state.controlsVisible)
        activity.get().onBackPressedDispatcher.onBackPressed()
        assertTrue(session.state.controlsVisible)
    }

    @Test fun sceneButtonsUpdateBothTheHighlightedRecommendationAndTheRenderedRimAfterAManualChoice() {
        tapLabel("场景")
        tapLabel("暖木")
        val rim = window.descendants.filterIsInstance<WindowFrame>().single()
        for ((scene, expected) in listOf(
            Scene.ALPS to FrameStyle.TRAIN, Scene.CABIN to FrameStyle.WOOD,
            Scene.AURORA to FrameStyle.FROST, Scene.TOKYO to FrameStyle.PORTAL
        )) {
            tapLabel(scene.title)
            assertEquals(expected, rim.style)
            assertEquals(listOf(expected), FrameStyle.entries.filter { control(it.title).isSelected })
        }
    }

    @Test fun mixerFadersDriveIndependentTracksAndRestoreTheSavedMix() {
        tapLabel("混音")
        val original = sceneMix(Scene.TOKYO)
        assertFalse(control("载入混音").isEnabled)
        for (track in Track.entries) {
            val before = output.levels
            tapLabel("${track.title} 音量，${track.position}")
            assertEquals(0.5f, output.levels.getValue(track), 0.02f)
            assertEquals(before - track, output.levels - track)
        }
        val saved = output.levels
        tapLabel("保存混音")
        assertTrue(control("载入混音").isEnabled)
        tapLabel("重置混音")
        assertEquals(original, output.levels)
        snapshot("mixer")
        tapLabel("载入混音")
        assertEquals(saved, output.levels)
        tapLabel("静音")
        assertEquals(0f, output.volume)
        tapLabel("静音")
        assertEquals(1f, output.volume)
    }

    @Test fun photoPickerShowsDecodedContentAndRejectsBrokenOrDeletedPhotos() {
        val owner = activity.get()
        val file = File(owner.cacheDir, "ridge.webp")
        owner.assets.open("scenery/alps_train.webp").use { source ->
            file.outputStream().use { source.copyTo(it) }
        }
        val uri = Uri.parse("content://documents/ridge.webp")
        shadowOf(owner.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
        session.selectScene(Scene.CABIN)
        tapLabel("场景")
        tapLabel("导入本地照片")
        val request = shadowOf(owner).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        assertTrue(request.intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false))
        assertArrayEquals(LocalMedia.photoTypes, request.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(owner.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
            Intent().setData(uri)))
        assertEquals(Scene.PHOTO, session.state.scene)
        layout()
        val landscape = window.descendants.filterIsInstance<LandscapeView>().single()
        assertTrue(landscape.scenery is LocalPhoto)
        assertEquals(Scene.PHOTO, session.state.scene)
        assertEquals("ridge.webp", session.state.media?.title)
        tapLabel("并排挂窗")
        val shot = snapshot("local-photo")
        assertEquals(0, shot.first())
        assertEquals(255, Color.alpha(shot[width / 2 + height / 2 * width]))
        activity.pause()
        assertTrue(file.delete())
        activity.resume()
        layout()
        assertEquals(Scene.CABIN, session.state.scene)
        assertFalse(session.documents.retained(uri))
        assertFalse(landscape.scenery is LocalPhoto)
        file.writeBytes(byteArrayOf(0, 1, 2, 3))
        session.importMedia(Scene.PHOTO, uri)
        layout()
        assertEquals(Scene.CABIN, session.state.scene)
        assertFalse(session.documents.retained(uri))
        assertTrue(file.delete())
    }

    @Test fun sharedMp4PlaysInTheCurrentWindowAndHotReplacementStopsTheOldLoop() {
        val decoders = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(900, 5) }
        ShadowMediaPlayer.setCreateListener { _, decoder ->
            ReflectionHelpers.setField(decoder, "videoWidth", 1280)
            ReflectionHelpers.setField(decoder, "videoHeight", 720)
            decoders.add(decoder)
        }
        activity.get().intent = videoIntent("first.mp4")
        activity.get().receiveVideos(session, null)
        val pane = window.descendants.filterIsInstance<VideoPane>().single()
        val texture = SurfaceTexture(0)
        try {
            pane.setSurfaceTexture(texture)
            pane.onSurfaceTextureAvailable(texture, width, height)
            layout()
            pane.onSurfaceTextureUpdated(texture)
            assertTrue(decoders.single().isReallyPlaying)
            assertEquals(0f, decoders.single().leftVolume)
            activity.newIntent(videoIntent("second.mp4"))
            layout()
            pane.onSurfaceTextureUpdated(texture)
            assertEquals(2, decoders.size)
            assertEquals(ShadowMediaPlayer.State.END, decoders.first().state)
            assertTrue(decoders.last().isReallyPlaying)
            assertEquals(0f, decoders.last().rightVolume)
        } finally {
            pane.onSurfaceTextureDestroyed(texture)
            texture.release()
        }
    }

    @Test fun videoFaderFollowsFirstFrameFocusCoexistDuckMuteAndSleep() {
        val decoders = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(900, 5) }
        ShadowMediaPlayer.setCreateListener { _, decoder ->
            ReflectionHelpers.setField(decoder, "videoWidth", 1280)
            ReflectionHelpers.setField(decoder, "videoHeight", 720)
            decoders.add(decoder)
        }
        tapLabel("场景")
        session.importMedia(Scene.VIDEO, Uri.parse("content://documents/rain.webm"))
        layout()
        snapshot("video-controls")
        val video = window.descendants.filterIsInstance<VideoPane>().single()
        val texture = SurfaceTexture(0)
        try {
            video.setSurfaceTexture(texture)
            video.onSurfaceTextureAvailable(texture, width, height)
            layout()
            val decoder = decoders.last()
            video.onSurfaceTextureUpdated(texture)
            assertEquals(0f, decoder.leftVolume)
            tapLabel("原声静音")
            session.setSoundtrackLevel(.1f)
            tapLabel("原声音量")
            assertTrue(output.hasSoundtrack)
            assertEquals(0f, decoder.leftVolume)
            outputChanged(1f)
            assertEquals(.5f, decoder.leftVolume, .02f)
            val level = decoder.leftVolume
            tapLabel("混音")
            tapLabel("与视频 / 阅读共存")
            assertTrue(output.mixing)
            assertEquals(.32f, output.volume)
            assertEquals(0f, decoder.leftVolume)
            outputChanged(1f)
            assertEquals(level * .32f, decoder.leftVolume, .001f)
            outputChanged(.2f)
            assertEquals(level * .32f * .2f, decoder.rightVolume, .001f)
            tapLabel("静音")
            assertEquals(0f, decoder.leftVolume)
            tapLabel("静音")
            outputChanged(1f)
            session.setSleep(15)
            elapsed = 892_500
            session.tick()
            assertEquals(level * .32f * .5f, decoder.leftVolume, .001f)
            elapsed = 900_000
            session.tick()
            assertFalse(output.audible)
            assertEquals(ShadowMediaPlayer.State.END, decoder.state)
        } finally {
            video.onSurfaceTextureDestroyed(texture)
            texture.release()
        }
    }

    @Test fun periodButtonsBlendLightAndSoundWithoutReacquiringFocus() {
        tapLabel("场景")
        tapLabel("雪山列车")
        val original = session.state.levels
        val starts = output.activationCount
        assertTrue(control("自动时段").isSelected)
        tapLabel("黄昏")
        elapsed += 1000
        session.tick()
        assertTrue(control("黄昏").isSelected)
        assertEquals(DayPeriod.DUSK.ambience.mix(original), output.levels)
        tapLabel("关闭面板")
        tapLabel("并排挂窗")
        val warm = snapshot("dusk")
        session.previewPeriod(DayPeriod.NIGHT)
        elapsed += 1000
        session.tick()
        val night = snapshot("night")
        assertEquals(DayPeriod.NIGHT.ambience.mix(original), output.levels)
        tap(640f, 400f)
        tapLabel("场景")
        tapLabel("自动时段")
        elapsed += 1000
        session.tick()
        tapLabel("并排挂窗")
        val noon = snapshot("noon")
        fun mean(shot: IntArray, channel: (Int) -> Int): Double =
            (shot.indices step 101).map { channel(shot[it]) }.average()
        assertTrue(mean(warm, Color::red) - mean(warm, Color::blue) >
            mean(noon, Color::red) - mean(noon, Color::blue) + 6)
        assertTrue(mean(night, Color::green) < mean(noon, Color::green) * .92)
        assertEquals(original, output.levels)
        assertEquals(original, session.state.levels)
        assertEquals(starts, output.activationCount)
    }

    @Test fun compactHasOnlyANarrowNeutralRimAndTapOrBackRestoresTheWindow() {
        session.showFocus(true)
        session.selectScene(Scene.CABIN)
        session.toggleFocus()
        val frame = window.descendants.filterIsInstance<WindowFrame>().single()
        val widgets = window.descendants.filterIsInstance<WidgetLayer>().single()
        val deck = window.descendants.filterIsInstance<ControlDeck>().single()
        tapLabel("小组件")
        tapLabel("并排挂窗")
        width = 420
        height = 300
        val shot = snapshot("side-by-side")
        assertTrue(session.state.compact)
        assertFalse(deck.isShown || widgets.isShown)
        assertTrue(session.state.focus.running && output.audible)
        assertEquals(2f, frame.rimWidth)
        assertEquals(16f, frame.radius)
        assertEquals(0, shot[0])
        val rim = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        frame.draw(Canvas(rim))
        val edge = rim.getPixel(1, height / 2)
        assertTrue(Color.alpha(edge) > 128)
        assertTrue(kotlin.math.abs(Color.red(edge) - Color.blue(edge)) < 6)
        assertEquals(0, rim.getPixel(10, height / 2))
        rim.recycle()
        tap(210f, 150f)
        assertTrue(deck.isShown && widgets.isShown)
        assertEquals(FrameStyle.WOOD, frame.style)
        assertEquals(16f, frame.rimWidth)
        session.toggleCompact()
        activity.get().onBackPressedDispatcher.onBackPressed()
        assertFalse(session.state.compact)
        assertTrue(session.state.controlsVisible)
    }

    @Test fun aVisibleSplitWindowKeepsPlayingUntilItActuallyStops() {
        shadowOf(activity.get()).setInMultiWindowMode(true)
        session.setCoexist(true)
        session.toggleCompact()
        activity.pause()
        assertTrue(window.keepScreenOn && output.audible)
        activity.stop()
        assertFalse(window.keepScreenOn || output.audible)
        activity.restart().start().resume()
        assertTrue(session.state.compact && output.mixing && output.audible)
    }

    @Test fun radioSharesOutputFocusAndTimerTicksCannotReclaimIt() {
        val streams = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(10000, 5) }
        ShadowMediaPlayer.setCreateListener { _, player -> streams.add(player) }
        tapLabel("混音")
        val input = control("HTTPS 电台地址") as EditText
        input.setText("https://example.org/stream")
        tapLabel("电台开关")
        assertTrue(output.externalLofi)
        assertTrue(streams.isEmpty())
        outputChanged(1f)
        layout()
        assertTrue(streams.single().isReallyPlaying)
        assertEquals(output.levels[Track.LOFI], streams.single().leftVolume)
        outputChanged(.2f)
        assertEquals(output.levels.getValue(Track.LOFI) * .2f, streams.single().rightVolume)
        outputChanged(1f)
        assertEquals(output.levels[Track.LOFI], streams.single().rightVolume)
        outputChanged(0f)
        assertEquals(ShadowMediaPlayer.State.END, streams.single().state)
        val starts = output.activationCount
        session.setSleep(15)
        session.setBrightness(0.8f)
        elapsed = 892_500
        session.tick()
        assertEquals(starts, output.activationCount)
        assertEquals(1, streams.size)
        outputChanged(1f)
        layout()
        assertEquals(2, streams.size)
        assertEquals(session.gain * output.levels.getValue(Track.LOFI), streams.last().leftVolume)
        session.toggleMute()
        assertEquals(ShadowMediaPlayer.State.END, streams.last().state)
        session.toggleMute()
        layout()
        assertTrue(streams.last().isReallyPlaying)
        streams.last().invokeErrorListener(1, 0)
        layout()
        assertFalse(output.externalLofi)
        assertEquals(sceneMix(Scene.TOKYO), output.levels)
    }

    @Test fun automaticMediaFallbackCannotReclaimLostAudioFocus() {
        val clip = Uri.parse("content://documents/unavailable")
        session.importMedia(Scene.VIDEO, clip)
        outputChanged(0f)
        val before = output.activationCount
        session.mediaFailed(clip)
        assertEquals(Scene.TOKYO, session.state.scene)
        assertEquals(before, output.activationCount)
        session.setRadio("https://example.org/offline", true)
        outputChanged(0f)
        val withRadio = output.activationCount
        session.radioFailed()
        assertFalse(session.state.radioOn)
        assertEquals(withRadio, output.activationCount)
        session.setLevel(Track.WIND, 0.75f)
        assertEquals(withRadio + 1, output.activationCount)
    }

    @Test fun rapidWakeWaitsForNewOutputBeforeRestartingTheRadio() {
        val streams = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(10000, 5) }
        ShadowMediaPlayer.setCreateListener { _, player -> streams.add(player) }
        session.setRadio("https://example.org/stream", true)
        outputChanged(1f)
        layout()
        assertTrue(streams.single().isReallyPlaying)
        session.setSleep(15)
        elapsed = 900_000
        session.tick()
        assertEquals(ShadowMediaPlayer.State.END, streams.single().state)
        outputChanged(1f)
        session.setSleep(0)
        assertEquals(1, streams.size)
        outputChanged(1f)
        layout()
        assertEquals(2, streams.size)
        assertTrue(streams.last().isReallyPlaying)
    }

    @Test fun reopeningTheSameRadioIgnoresItsPreviousQueuedFailure() {
        val streams = mutableListOf<ShadowMediaPlayer>()
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(10000, 5) }
        ShadowMediaPlayer.setCreateListener { _, player -> streams.add(player) }
        val address = "https://example.org/stream"
        session.setRadio(address, true)
        outputChanged(1f)
        layout()
        streams.single().invokeErrorListener(1, 0)
        session.setRadio(address, false)
        session.setRadio(address, true)
        layout()
        assertEquals(2, streams.size)
        assertTrue(session.state.radioOn)
        assertTrue(streams.last().isReallyPlaying)
    }

    @Test fun cancelledKeysCannotRevealTheDockOrWakeTheWindow() {
        fun cancel(key: Int) {
            window.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key, 0))
            val event = KeyEvent(0, 1, KeyEvent.ACTION_UP, key, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED)
            assertTrue(window.dispatchKeyEvent(event))
        }
        session.toggleControls()
        cancel(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(session.state.controlsVisible)
        cancel(KeyEvent.KEYCODE_MENU)
        assertFalse(session.state.controlsVisible)
        session.setSleep(15)
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        elapsed = 900_000
        session.tick()
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        assertTrue(session.asleep)
        cancel(KeyEvent.KEYCODE_ENTER)
        assertTrue(session.asleep)
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        assertTrue(session.asleep)
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        window.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        assertFalse(session.asleep)
    }

    @Test fun escapeReachesEveryOpenPanelEvenWithFocusOutsideTheWindow() {
        val host = activity.get()
        val outside = TextView(host).apply {
            isFocusableInTouchMode = true
            setOnKeyListener { _, _, _ -> error("Panel leaked Escape to the focused view") }
        }
        host.addContentView(outside, ViewGroup.LayoutParams(1, 1))
        val decor = host.window.decorView
        for (label in listOf("场景", "混音", "小组件", "睡眠")) {
            tapLabel(label)
            val tab = control(label)
            assertTrue(tab.isSelected)
            assertTrue(outside.requestFocus())
            assertTrue(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)))
            assertTrue(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)))
            assertFalse(tab.isSelected)
            assertTrue(session.state.controlsVisible)
        }
    }

    @Test fun escapeClosesRadioEditorWithoutSubmittingOrDiscardingText() {
        tapLabel("混音")
        val input = control("HTTPS 电台地址") as EditText
        assertTrue(input.requestFocus())
        input.setText("https://example.org/live1")
        input.setSelection(input.length())
        val decor = activity.get().window.decorView
        assertTrue(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        assertEquals("https://example.org/live", input.text.toString())
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)
        assertTrue(decor.dispatchKeyEvent(down))
        val cancelled = KeyEvent(0, 1, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0, 0, KeyEvent.FLAG_CANCELED)
        assertTrue(decor.dispatchKeyEvent(cancelled))
        assertTrue(input.hasFocus())
        assertTrue(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE)))
        assertTrue(decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE)))
        assertFalse(input.isShown)
        assertFalse(input.hasFocus())
        assertFalse(session.state.radioOn)
        tapLabel("混音")
        assertEquals("https://example.org/live", input.text.toString())
    }

    @Test fun widgetAndSleepPanelsSupportIndependentConfiguration() {
        tapLabel("小组件")
        tapLabel("专注组件")
        tapLabel("时钟组件")
        assertFalse(session.state.clockVisible)
        assertTrue(session.state.focusVisible)
        tapLabel("时钟组件")
        tapLabel("右侧")
        tapLabel("12 小时制")
        tapLabel("时钟亮度")
        tapLabel("专注时长")
        tapLabel("休息时长")
        assertTrue(session.state.clockVisible)
        assertEquals(Placement.RIGHT, session.state.placement)
        assertFalse(session.state.hour24)
        assertEquals(0.5f, session.state.clockBrightness, 0.02f)
        assertTrue(session.state.focus.workMinutes in 59..62)
        assertTrue(session.state.focus.breakMinutes in 29..32)
        snapshot("settings")
        tapLabel("睡眠")
        for (duration in listOf(15, 30, 45, 60)) {
            tapLabel("睡眠 $duration 分钟")
            assertEquals(duration * 60, session.state.sleepRemainingSeconds)
        }
        tapLabel("延长睡眠定时 15 分钟")
        assertEquals(75 * 60, session.state.sleepRemainingSeconds)
        assertEquals("75 分钟", (control("睡眠") as TextView).text.toString())
        snapshot("timer")
        tapLabel("取消睡眠定时")
        assertEquals("睡眠", (control("睡眠") as TextView).text.toString())
        assertEquals(0, session.state.sleepMinutes)
        tapLabel("关闭面板")
        tapLabel("开始")
        assertTrue(session.state.focus.running)
    }

    @Test fun focusButtonsOperateWhileLandscapeAndClockAreVisible() {
        session.showFocus(true)
        session.setControlsPinned(true)
        session.setDurations(2, 1)
        tapLabel("开始")
        assertTrue(session.state.focus.running)
        elapsed = 12_345
        tapLabel("暂停")
        assertEquals(108, session.state.focus.remainingSeconds)
        assertFalse(session.state.focus.running)
        tapLabel("重置")
        assertEquals(120, session.state.focus.remainingSeconds)
        assertEquals(0, session.state.focus.completed)
    }

    @Test fun resettingDuringBreakClearsRoundsOnScreenAndAfterReopening() {
        session.showFocus(true)
        session.setControlsPinned(true)
        session.setDurations(1, 5)
        tapLabel("开始")
        elapsed = 60_000
        session.tick()
        assertEquals(1, session.state.focus.completed)
        tapLabel("开始")
        elapsed += 2_000
        session.tick()
        val panel = control("休息，剩余 04:58，已完成 1 轮")
        repeat(2) {
            tapLabel("重置")
            assertEquals("专注，剩余 01:00，已完成 0 轮", panel.contentDescription)
            assertEquals(FocusState(workMinutes = 1, remainingSeconds = 60), session.state.focus)
        }
        assertEquals(session.state.focus, WindowSession(activity.get(), ::sceneMix).state.focus)
    }

    @Test fun clockTurnsAcrossNoonAndDimsWithoutLosingItsTime() {
        var now = LocalTime.of(11, 59)
        val clock = FlipClock(activity.get()) { now }
        clock.bind(false, 1f)
        window.addView(clock, 232, 96)
        layout()
        // This clock was added after the host's initial visibility dispatch.
        clock.onVisibilityAggregated(true)
        fun pixels(): IntArray {
            val face = Bitmap.createBitmap(clock.width, clock.height, Bitmap.Config.ARGB_8888)
            clock.draw(Canvas(face))
            val pixels = IntArray(clock.width * clock.height)
            face.getPixels(pixels, 0, clock.width, 0, 0, clock.width, clock.height)
            face.recycle()
            return pixels
        }
        val before = pixels()
        assertEquals("11:59 AM", clock.contentDescription)
        now = LocalTime.NOON
        clock.bind(false, 1f)
        val animator = ReflectionHelpers.getField<ValueAnimator>(clock, "flip")
        assertTrue(animator.isStarted)
        assertEquals(480L, animator.duration)
        animator.currentPlayTime = 220L
        val turning = pixels()
        animator.end()
        val after = pixels()
        assertFalse("Still showing the old face", before.contentEquals(turning))
        assertFalse("Missing the intermediate frame", after.contentEquals(turning))
        assertEquals("12:00 PM", clock.contentDescription)
        // The numerals alone, by the light they add. Their pane does not dim with them.
        fun light() = pixels().sumOf { Color.green(it) * Color.alpha(it) / 255 }
        clock.bind(false, 1f, bare = true)
        val full = light()
        clock.bind(false, 0.25f, bare = true)
        assertTrue(light() < full / 2)
        now = LocalTime.MIDNIGHT
        clock.bind(false, 1f)
        assertEquals("12:00 AM", clock.contentDescription)
        clock.bind(true, 1f)
        assertEquals("00:00", clock.contentDescription)
        clock.onVisibilityAggregated(false)
    }

    @Test fun allFourLandscapesChangeOverTimeAndHaveDistinctFrames() {
        for (glyph in "风景混音") assertTrue(Paint().hasGlyph(glyph.toString()))
        session.showClock(false)
        session.toggleControls()
        val signatures = mutableSetOf<Int>()
        for (scene in Scene.entries.filterNot { it.local }) {
            session.selectScene(scene)
            val pixels = snapshot(scene.name.lowercase())
            assertEquals("A corner leaked past the frame in $scene", 0, pixels.first())
            assertEquals(255, pixels[width * (height / 2) + width / 2] ushr 24)
            signatures.add(pixels.contentHashCode())
            assertEquals(scene.defaultFrame, session.state.frame)
            assertEquals(sceneMix(scene), output.levels)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(760))
            val next = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            window.draw(Canvas(next))
            val sample = IntArray(width * height)
            next.getPixels(sample, 0, width, 0, 0, width, height)
            next.recycle()
            val changed = pixels.indices.count { pixels[it] != sample[it] }
            println("$scene changed $changed pixels in 760 ms")
            assertTrue("Static scene $scene", changed > 600)
        }
        assertEquals(4, signatures.size)
    }

    @Test fun pureModeRevealsOnTapAndWidgetLayoutsFitSmallWindows() {
        val deck = window.descendants.filterIsInstance<ControlDeck>().single()
        assertTrue(deck.isShown)
        snapshot("welcome")
        tap(635f, 405f)
        assertFalse(deck.isShown)
        tap(635f, 405f)
        assertTrue(deck.isShown)
        session.selectScene(Scene.AURORA)
        session.showFocus(true)
        session.toggleFocus()
        session.setHour24(false)
        snapshot("companions")
        width = 720
        height = 480
        session.setPlacement(Placement.LEFT)
        snapshot("compact")
    }

    private fun hover(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        event.source = android.view.InputDevice.SOURCE_MOUSE
        try {
            window.dispatchGenericMotionEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun idle(millis: Long) {
        elapsed += millis
        session.tick()
    }

    @Test fun anUntouchedDockFadesToAHandleAndAnyTapBringsItBack() {
        val deck = window.descendants.filterIsInstance<ControlDeck>().single()
        idle(4_999)
        assertTrue(session.state.controlsVisible)
        // Without this, the test clock would run a whole animation inside one frame.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        try {
            idle(1)
            assertFalse(session.state.controlsVisible)
            repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            assertTrue("The dock must fade, not vanish: ${deck.alpha}", deck.isShown && deck.alpha in .05f.. .95f)
            // Mid-fade, a tap where the dock was reveals it and presses nothing.
            tap(640f, 750f)
        } finally {
            ShadowChoreographer.setPaused(false)
        }
        assertTrue(session.state.controlsVisible)
        assertEquals(1f, deck.alpha)
        assertFalse(session.state.compact || deck.hasPanel)
        idle(5_000)
        layout()
        assertFalse(deck.isShown)
        snapshot("resting-handle")
        tapLabel("唤醒控制栏")
        assertTrue(deck.isShown)
        idle(5_000)
        layout()
        tap(300f, 420f)
        assertTrue(deck.isShown)
        // The tap itself restarted the interval.
        idle(4_900)
        assertTrue(session.state.controlsVisible)
        idle(100)
        activity.get().onBackPressedDispatcher.onBackPressed()
        assertTrue(session.state.controlsVisible)
    }

    @Test fun anOpenPanelHoldsTheDockAndEscapeStartsAFreshInterval() {
        tapLabel("混音")
        idle(60_000)
        assertTrue(session.state.controlsVisible)
        val decor = activity.get().window.decorView
        decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE))
        decor.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE))
        assertFalse(window.descendants.filterIsInstance<ControlDeck>().single().hasPanel)
        idle(4_999)
        assertTrue(session.state.controlsVisible)
        idle(1)
        assertFalse(session.state.controlsVisible)
    }

    @Test fun pinningKeepsTheDockAgainstTimeAndStrayTapsButNotAgainstThePureButton() {
        tapLabel("常驻控制栏")
        assertTrue(control("常驻控制栏").isSelected)
        idle(600_000)
        tap(300f, 420f)
        assertTrue(session.state.controlsVisible)
        tapLabel("一键纯净")
        assertFalse(session.state.controlsVisible || session.state.controlsResting)
        assertTrue(window.descendants.none { it.isShown && it.contentDescription == "唤醒控制栏" })
        tap(300f, 420f)
        assertTrue(session.state.controlsVisible)
        tapLabel("常驻控制栏")
        idle(5_000)
        assertFalse(session.state.controlsVisible)
    }

    @Test fun hoveringTheLowerEdgeWakesAndHoldsButThePureButtonIsNotUndoneByItsOwnPointer() {
        idle(5_000)
        hover(MotionEvent.ACTION_HOVER_ENTER, 640f, 300f)
        hover(MotionEvent.ACTION_HOVER_MOVE, 640f, 400f)
        assertFalse(session.state.controlsVisible)
        hover(MotionEvent.ACTION_HOVER_MOVE, 640f, 760f)
        assertTrue(session.state.controlsVisible)
        idle(60_000)
        assertTrue("A pointer on the dock holds it", session.state.controlsVisible)
        hover(MotionEvent.ACTION_HOVER_EXIT, 640f, 760f)
        tapLabel("一键纯净")
        hover(MotionEvent.ACTION_HOVER_ENTER, 640f, 760f)
        hover(MotionEvent.ACTION_HOVER_MOVE, 642f, 760f)
        assertFalse(session.state.controlsVisible)
        hover(MotionEvent.ACTION_HOVER_MOVE, 640f, 300f)
        hover(MotionEvent.ACTION_HOVER_MOVE, 640f, 760f)
        assertTrue(session.state.controlsVisible)
        // A side window is restored by a tap only, and comes back with its dock and a full interval.
        session.toggleCompact()
        hover(MotionEvent.ACTION_HOVER_MOVE, 640f, 300f)
        hover(MotionEvent.ACTION_HOVER_MOVE, 640f, 760f)
        idle(60_000)
        assertTrue(session.state.compact)
        hover(MotionEvent.ACTION_HOVER_EXIT, 640f, 760f)
        tap(640f, 400f)
        assertFalse(session.state.compact)
        idle(4_999)
        assertTrue(session.state.controlsVisible)
    }

    @Test fun returningToTheForegroundShowsTheDockForAFullInterval() {
        activity.pause()
        elapsed += 3_600_000
        activity.resume()
        assertTrue(session.state.controlsVisible)
        idle(5_000)
        assertFalse(session.state.controlsVisible)
    }

    @Test fun presetButtonsSaveRenameApplyAndDeleteFromThePanel() {
        tapLabel("混音")
        control("应用预设 极光冥想").performClick()
        layout()
        assertEquals(Scene.AURORA, session.state.scene)
        assertTrue(control("应用预设 极光冥想").isSelected)
        assertFalse(control("删除预设").isEnabled)
        snapshot("presets")
        session.setLevel(Track.RAIN, .33f)
        val name = control("预设名称") as EditText
        name.setText("  海边\n ")
        control("存为预设").performClick()
        layout()
        assertTrue(control("应用预设 海边").isSelected)
        name.setText("夜航")
        control("重命名预设").performClick()
        layout()
        session.applySoundPreset("rain-focus")
        control("应用预设 夜航").performClick()
        layout()
        assertEquals(Scene.AURORA, session.state.scene)
        assertEquals(.33f, session.state.levels[Track.RAIN])
        control("删除预设").performClick()
        layout()
        assertTrue(session.state.customPresets.isEmpty())
        assertTrue(window.descendants.none { it.contentDescription == "应用预设 夜航" })
    }

    @Test fun theBellRingsAtBothTurnsAndOneTapSilencesIt() {
        session.showFocus(true)
        session.setControlsPinned(true)
        session.setDurations(1, 1)
        fun finish() {
            session.toggleFocus()
            idle(60_000)
        }
        finish()
        finish()
        assertEquals(listOf(true, false), output.bells)
        tapLabel("提示音")
        assertFalse(session.state.focusChime)
        assertEquals("已静音", control("提示音").stateDescription)
        finish()
        assertEquals(2, output.chimes)
        tapLabel("提示音")
        session.toggleMute()
        finish()
        assertEquals(2, output.chimes)
        session.toggleMute()
        finish()
        assertEquals(3, output.chimes)
    }

    @Test fun collectedPhotosTurnWithoutFallingBackBetweenThem() {
        val owner = activity.get()
        val photos = listOf("one", "two", "three").map { Uri.parse("content://documents/$it.webp") }
        for (photo in photos) {
            shadowOf(owner.contentResolver).registerInputStreamSupplier(photo) {
                owner.assets.open("scenery/alps_train.webp")
            }
            session.importMedia(Scene.PHOTO, photo)
            session.toggleCollected()
        }
        layout()
        tapLabel("场景")
        val landscape = window.descendants.filterIsInstance<LandscapeView>().single()
        assertTrue(landscape.scenery is LocalPhoto)
        control("3 / 3 · three.webp")
        snapshot("gallery")
        tapLabel("下一张收藏")
        assertEquals(photos[0], session.state.media?.uri)
        assertTrue(landscape.scenery is LocalPhoto)
        // The second file breaks. The next step passes over it.
        shadowOf(owner.contentResolver).registerInputStreamSupplier(photos[1]) { "broken".byteInputStream() }
        tapLabel("下一张收藏")
        layout()
        assertEquals(photos[2], session.state.media?.uri)
        assertTrue(landscape.scenery is LocalPhoto)
        tapLabel("轮播 5 分钟")
        idle(300_000)
        layout()
        assertEquals(photos[0], session.state.media?.uri)
        // Nothing readable is left: the built-in view returns, and the list survives.
        for (photo in photos) shadowOf(owner.contentResolver)
            .registerInputStreamSupplier(photo) { "broken".byteInputStream() }
        tapLabel("上一张收藏")
        repeat(3) { layout() }
        assertEquals(Scene.TOKYO, session.state.scene)
        assertFalse(landscape.scenery is LocalPhoto)
        assertEquals(3, session.state.gallery.size)
    }

    @Test fun sleepFadeMatchesOutputAndWakeRestoresForegroundPlayback() {
        session.setDurations(1, 1)
        session.showFocus(true)
        session.toggleFocus()
        session.setSleep(15)
        elapsed = 60_001
        session.tick()
        assertEquals(1, output.chimes)
        elapsed = 892_500
        session.tick()
        assertEquals(0.5f, output.volume)
        val fading = snapshot("sleep")
        assertTrue(fading.maxOf { Color.green(it) } in 120..130)
        elapsed = 900_000
        session.tick()
        layout()
        assertFalse(output.audible)
        assertEquals(0f, output.volume)
        assertFalse(window.keepScreenOn)
        val blank = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        window.draw(Canvas(blank))
        assertEquals(Color.BLACK, blank.getPixel(width / 2, height / 2))
        blank.recycle()
        tap(640f, 400f)
        assertTrue(output.audible)
        assertEquals(1f, output.volume)
        activity.pause()
        assertFalse(output.audible)
        activity.resume()
        assertTrue(output.audible)
    }

    /** Runs what the window sends to its worker only when told to, and never on the main thread. */
    private class HeldWorker : kotlinx.coroutines.CoroutineDispatcher() {
        private val queue = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
        fun run() = Thread { while (true) (queue.poll() ?: break).run() }.run { start(); join() }
    }

    @Test fun builtInScenesDecodeOffTheMainThreadAndOnlyTheLastChoiceIsShown() {
        val worker = HeldWorker()
        val next = WindowSession(activity.get(), ::sceneMix, testDocuments(worker), localTime = { LocalTime.NOON }) { elapsed }
        next.selectScene(Scene.TOKYO)
        window = VibeWindow(activity.get(), session = next, soundFactory = { _, _ -> RecordingOutput() })
        activity.get().setContentView(window)
        worker.run()
        layout()
        val landscape = window.descendants.filterIsInstance<LandscapeView>().single()
        val before = landscape.scenery
        assertTrue(before is dev.lethewind.vibewindow.scenery.TokyoScenery)
        next.selectScene(Scene.CABIN)
        layout()
        assertSame(before, landscape.scenery)
        next.selectScene(Scene.AURORA)
        layout()
        assertSame(before, landscape.scenery)
        worker.run()
        layout()
        assertTrue(landscape.scenery is dev.lethewind.vibewindow.scenery.AuroraScenery)
    }

    @Test fun leavingAPlayingVideoShowsTheNextSceneryAtOnce() {
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(900, 5) }
        ShadowMediaPlayer.setCreateListener { _, decoder ->
            ReflectionHelpers.setField(decoder, "videoWidth", 1280)
            ReflectionHelpers.setField(decoder, "videoHeight", 720)
        }
        val landscape = window.descendants.filterIsInstance<LandscapeView>().single()
        for (scene in listOf(Scene.CABIN, Scene.CABIN, Scene.AURORA)) {
            session.importMedia(Scene.VIDEO, Uri.parse("content://documents/rain.webm"))
            layout()
            val video = window.descendants.filterIsInstance<VideoPane>().single()
            val texture = SurfaceTexture(0)
            video.setSurfaceTexture(texture)
            video.onSurfaceTextureAvailable(texture, width, height)
            layout()
            video.onSurfaceTextureUpdated(texture)
            assertFalse(landscape.visibility == View.VISIBLE)
            assertNull(landscape.scenery)
            session.selectScene(scene)
            layout()
            assertTrue(landscape.visibility == View.VISIBLE)
            assertNotNull("$scene is black", landscape.scenery)
            assertTrue(window.descendants.none { it is VideoPane })
            texture.release()
        }
    }

    @Test fun resumingKeepsTheDecodedPhotoInsteadOfDecodingItAgain() {
        val owner = activity.get()
        val photo = Uri.parse("content://documents/kept.webp")
        shadowOf(owner.contentResolver).registerInputStreamSupplier(photo) { owner.assets.open("scenery/alps_train.webp") }
        session.importMedia(Scene.PHOTO, photo)
        layout()
        val landscape = window.descendants.filterIsInstance<LandscapeView>().single()
        val shown = landscape.scenery
        assertTrue(shown is LocalPhoto)
        activity.pause()
        activity.resume()
        layout()
        assertSame(shown, landscape.scenery)
        assertEquals(Scene.PHOTO, session.state.scene)
    }

    @Test fun lengthDateAndDayTotalsWorkFromThePanelAndShowOnTheCard() {
        session.setControlsPinned(true)
        session.showFocus(true)
        session.setDurations(1, 1)
        tapLabel("开始")
        elapsed = 60_000
        session.tick()
        val card = window.descendants.first { it.contentDescription?.startsWith("休息，剩余") == true }
        assertEquals("今日 1 轮 · 1 分钟", card.stateDescription)
        tapLabel("小组件")
        for ((work, rest) in FocusTimer.CHOICES) {
            tapLabel("专注 $work 分钟，休息 $rest 分钟")
            assertEquals(work to rest, session.state.focus.workMinutes to session.state.focus.breakMinutes)
        }
        tapLabel("日期与星期")
        assertTrue(session.state.clockDate)
        tapLabel("清零今日专注统计")
        assertEquals(0, session.state.focusDay.rounds)
        assertEquals("今日 0 轮 · 0 分钟", card.stateDescription)
        assertFalse(control("清零今日专注统计").isEnabled)
        snapshot("focus-day")
    }

    @Test fun theClockDateFollowsMidnightAndTheSwitch() {
        var date = LocalDate.of(2026, 12, 31)
        var now = LocalTime.of(23, 59)
        val clock = FlipClock(activity.get(), currentDate = { date }) { now }
        clock.bind(true, 1f, showDate = true)
        assertEquals("23:59 12月31日 周四", clock.contentDescription)
        date = date.plusDays(1)
        now = LocalTime.MIDNIGHT
        clock.bind(false, 1f, showDate = true)
        assertEquals("12:00 AM 1月1日 周五", clock.contentDescription)
        clock.bind(true, 1f)
        assertEquals("00:00", clock.contentDescription)
    }

    @Test fun theRestoreButtonBringsBackABuiltInPresetFromThePanel() {
        tapLabel("混音")
        assertFalse(control("恢复内置预设").isEnabled)
        session.saveSoundPreset("海边")
        val own = session.state.customPresets
        session.applySoundPreset("rain-focus")
        session.setLevel(Track.RAIL, .6f)
        session.saveSoundPreset("雨夜专注")
        tapLabel("恢复内置预设")
        assertEquals(builtInPresets + own, session.state.soundPresets)
        assertEquals(0f, session.state.levels[Track.RAIL])
        assertEquals("rain-focus", session.state.presetId)
        assertFalse(control("恢复内置预设").isEnabled)
    }
}
