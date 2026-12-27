package dev.lethewind.vibewindow

import android.app.Application
import android.content.Intent
import android.net.Uri
import dev.lethewind.vibewindow.audio.sceneMix
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalTime
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SessionTest {
    private var time = 0L
    private var wall = LocalTime.NOON
    private var picked = false
    private var flashes = 0
    private lateinit var session: WindowSession
    private val host = object : WindowSession.Host {
        override fun render() = Unit
        override fun deactivate() = Unit
        override fun pickMedia(scene: Scene) { picked = true }
        override fun notifyUser(message: String) = Unit
        override fun intervalFinished() { flashes++ }
    }

    private fun load() = WindowSession(RuntimeEnvironment.getApplication(), { scene ->
        Track.entries.associateWith { if (scene == Scene.TOKYO) 0.2f else 0.4f }
    }, documents = testDocuments(), localTime = { wall }, now = { time })

    @Before fun start() {
        session = load()
        session.attach(host)
    }

    @Test fun scenePresetsAreIndependentAndSurviveRecreation() {
        session.setLevel(Track.RAIN, 0.8f)
        session.savePreset()
        session.selectScene(Scene.ALPS)
        assertFalse(session.state.hasPreset)
        assertEquals(0.4f, session.state.levels[Track.RAIN])
        assertEquals(FrameStyle.TRAIN, session.state.frame)
        session.selectFrame(FrameStyle.WOOD)
        session.selectScene(Scene.TOKYO)
        assertTrue(session.state.hasPreset)
        assertEquals(0.2f, session.state.levels[Track.RAIN])
        val restored = load()
        restored.loadPreset()
        assertEquals(FrameStyle.PORTAL, restored.state.frame)
        assertEquals(0.8f, restored.state.levels[Track.RAIN])
        restored.resetMix()
        assertEquals(0.2f, restored.state.levels[Track.RAIN])
    }

    @Test fun aLegacyFrameAppliesOnlyUntilTheNextSceneChange() {
        val preferences = RuntimeEnvironment.getApplication().getSharedPreferences("window", 0)
        preferences.edit().putString("scene", "TOKYO").putString("frame", "WOOD").apply()
        val restored = load()
        assertEquals(FrameStyle.WOOD, restored.state.frame)
        restored.selectScene(Scene.TOKYO)
        assertEquals(FrameStyle.WOOD, restored.state.frame)
        restored.selectScene(Scene.ALPS)
        assertEquals(FrameStyle.TRAIN, restored.state.frame)
        assertFalse(preferences.contains("frame"))
        restored.selectFrame(FrameStyle.FROST)
        val reopened = load()
        assertEquals(FrameStyle.FROST, reopened.state.frame)
        reopened.selectScene(Scene.CABIN)
        assertEquals(FrameStyle.WOOD, reopened.state.frame)
        reopened.selectScene(Scene.AURORA)
        assertEquals(FrameStyle.FROST, reopened.state.frame)
        reopened.selectScene(Scene.TOKYO)
        assertEquals(FrameStyle.PORTAL, load().state.frame)
    }

    @Test fun documentOverridesFollowTheFileAndNeverLeakIntoFallbackScenery() {
        val clip = Uri.parse("content://documents/one.mp4")
        val other = Uri.parse("content://documents/two.webm")
        session.selectScene(Scene.ALPS)
        session.importMedia(Scene.VIDEO, clip)
        session.selectFrame(FrameStyle.WOOD)
        session.importMedia(Scene.VIDEO, clip)
        assertEquals(FrameStyle.WOOD, load().state.frame)
        session.importMedia(Scene.VIDEO, other)
        assertEquals(FrameStyle.PORTAL, session.state.frame)
        session.selectFrame(FrameStyle.FROST)
        session.mediaFailed(other)
        assertEquals(FrameStyle.TRAIN, load().state.frame)
    }

    @Test fun focusStatsPersistAfterDelayedTickAndDoNotDoubleCount() {
        session.setDurations(1, 2)
        session.toggleFocus()
        time = 100_000L
        session.tick()
        session.tick()
        assertTrue(session.state.focus.resting)
        assertEquals(1, flashes)
        assertEquals(1, load().state.focus.completed)
        session.toggleFocus()
        time += 120_000L
        session.tick()
        assertEquals(2, flashes)
        assertEquals(1, load().state.focus.completed)
    }

    @Test fun cancellationAndStaleVideoFailurePreserveSelection() {
        session.selectScene(Scene.CABIN)
        session.selectScene(Scene.VIDEO)
        assertTrue(picked)
        assertEquals(Scene.CABIN, session.state.scene)
        session.importMedia(Scene.VIDEO, Uri.parse("https://example.org/a.mp4"))
        assertEquals(Scene.CABIN, session.state.scene)
        val clip = Uri.parse("content://documents/one")
        val next = Uri.parse("content://documents/two")
        session.importMedia(Scene.VIDEO, clip)
        session.importMedia(Scene.VIDEO, next)
        session.mediaFailed(clip)
        assertEquals(next, session.video)
        assertEquals(Scene.VIDEO, session.state.scene)
        session.mediaFailed(next)
        assertEquals(Scene.CABIN, session.state.scene)
        assertNull(session.video)
    }

    @Test fun invalidRadioAndOfflineFallbackNeverPersistAnEndpoint() {
        session.setRadio("file:///local", true)
        assertFalse(session.state.radioOn)
        session.setRadio("https://example.org/stream", true)
        assertTrue(session.state.radioOn)
        assertTrue(load().state.radioUrl.isEmpty())
        session.radioFailed()
        assertFalse(session.state.radioOn)
    }

    @Test fun localMediaRetainsJustTheSelectedGrantAndFallsBackAfterRevocation() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val clip = Uri.parse("content://documents/rain.webm")
        val photo = Uri.parse("content://documents/snow.webp")
        session.selectScene(Scene.AURORA)
        session.importMedia(Scene.VIDEO, clip)
        assertTrue(session.state.soundtrackMuted)
        session.setSoundtrackMuted(false)
        session.setSoundtrackLevel(.37f)
        session.setSoundtrackLevel(Float.NaN)
        session.setCoexist(true)
        val restored = load()
        assertEquals(clip, restored.video)
        assertEquals("video/webm", restored.state.media?.mime)
        assertEquals("rain.webm", restored.state.media?.title)
        assertEquals(.37f, restored.state.soundtrackGain)
        assertTrue(restored.state.coexist)
        restored.importMedia(Scene.PHOTO, photo)
        assertEquals(0f, restored.state.soundtrackGain)
        assertEquals(photo, resolver.persistedUriPermissions.single().uri)
        assertTrue(resolver.persistedUriPermissions.single().isReadPermission)
        assertFalse(resolver.persistedUriPermissions.single().isWritePermission)
        assertEquals(Scene.PHOTO, load().state.scene)
        restored.selectFrame(FrameStyle.TRAIN)
        resolver.releasePersistableUriPermission(photo, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val fallback = load()
        assertEquals(Scene.AURORA, fallback.state.scene)
        assertEquals(FrameStyle.FROST, fallback.state.frame)
        assertNull(fallback.state.media)
        assertFalse(RuntimeEnvironment.getApplication().getSharedPreferences("window", 0).contains("mediaUri"))
    }

    @Test fun pendingSelectionFollowsAHandoffButCannotReplaceANewerScene() {
        val queued = ArrayDeque<Runnable>()
        val documents = testDocuments(Executor { queued.addLast(it) }.asCoroutineDispatcher())
        val shared = WindowSession(RuntimeEnvironment.getApplication(), ::sceneMix, documents)
        val first = object : WindowSession.Host by host {
            override fun deactivate() = shared.detach(this)
        }
        val clip = Uri.parse("content://documents/rain.mp4")
        val other = Uri.parse("content://documents/late.webm")
        shared.attach(first)
        shared.importMedia(Scene.VIDEO, clip)
        shared.attach(host)
        queued.removeFirst().run()
        assertEquals(clip, shared.video)
        shared.importMedia(Scene.VIDEO, other)
        shared.selectScene(Scene.CABIN)
        queued.removeFirst().run()
        assertEquals(Scene.CABIN, shared.state.scene)
        assertFalse(documents.retained(clip) || documents.retained(other))
    }

    @Test fun wrongTypesDeniedDocumentsAndInvalidAddressesKeepTheCurrentSelection() {
        val clip = Uri.parse("content://documents/rain.mp4")
        session.importMedia(Scene.VIDEO, clip)
        for (candidate in listOf("file:///movie.mp4", "content:///no-authority", "content://documents",
            "content://documents/denied", "content://documents/bad.bin", "content://documents/photo.webp")) {
            session.importMedia(Scene.VIDEO, Uri.parse(candidate))
            assertEquals(candidate, clip, session.video)
        }
        session.importMedia(Scene.PHOTO, clip)
        assertEquals(Scene.VIDEO, load().state.scene)
        session.selectScene(Scene.ALPS)
        assertFalse(session.documents.retained(clip))
        assertEquals(Scene.ALPS, load().state.scene)
    }

    @Test fun previewAndAutomaticClockBlendWithoutChangingBaseLevelsOrTimerDeadlines() {
        session.setSleep(15)
        session.setBrightness(.76f)
        session.setLevel(Track.WIND, .81f)
        val mix = session.state.levels
        session.previewPeriod(DayPeriod.DUSK)
        time = 500
        session.tick()
        assertEquals(DayPeriod.DAY.ambience.blend(DayPeriod.DUSK.ambience, .5f), session.ambience)
        wall = LocalTime.of(2, 3)
        time = 1000
        session.tick()
        assertEquals(DayPeriod.DUSK.ambience, session.ambience)
        assertEquals(DayPeriod.DUSK, load().state.preview)
        session.previewPeriod(null)
        time += 1000
        session.tick()
        assertNull(load().state.preview)
        assertEquals(DayPeriod.NIGHT, session.state.period)
        assertEquals(DayPeriod.NIGHT.ambience, session.ambience)
        wall = LocalTime.of(5, 0)
        session.tick()
        assertEquals(DayPeriod.DAWN, session.state.period)
        assertEquals(daylight(wall), session.ambience)
        assertEquals(898, session.state.sleepRemainingSeconds)
        assertEquals(.76f, session.state.brightness)
        assertEquals(mix, session.state.levels)
    }

    @Test fun sleepAndWakeDoNotAlterUserMixOrBrightness() {
        session.setLevel(Track.WIND, 0.13f)
        session.setBrightness(0.46f)
        session.setSleep(15)
        time = 870_000
        session.tick()
        assertEquals(0.5f, session.gain)
        assertEquals(30, session.state.sleepRemainingSeconds)
        time = 901_000
        session.tick()
        assertTrue(session.asleep)
        session.setSleep(0)
        assertEquals(1f, session.gain)
        assertEquals(0.46f, session.state.brightness)
        assertEquals(0.13f, session.state.levels[Track.WIND])
    }

    @Test fun widgetOptionsSurviveRestartAndControlsAreRecoverable() {
        session.showFocus(true)
        session.showClock(false)
        session.setPlacement(Placement.LEFT)
        session.setHour24(false)
        session.setClockBrightness(0.22f)
        session.toggleControls()
        assertFalse(session.state.controlsVisible)
        val state = load().state
        assertTrue(state.controlsVisible && state.focusVisible)
        assertFalse(state.clockVisible || state.hour24)
        assertEquals(Placement.LEFT, state.placement)
        assertEquals(0.22f, state.clockBrightness)
    }
}
