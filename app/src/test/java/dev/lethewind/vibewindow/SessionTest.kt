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
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SessionTest {
    private var time = 0L
    private var wall = LocalTime.NOON
    private var date = LocalDate.of(2026, 12, 31)
    private var picked = false
    private var flashes = 0
    private val notices = mutableListOf<String>()
    private lateinit var session: WindowSession
    private val host = object : WindowSession.Host {
        override fun render() = Unit
        override fun deactivate() = Unit
        override fun pickMedia(scene: Scene) { picked = true }
        override fun notifyUser(message: String) { notices += message }
        override fun intervalFinished() { flashes++ }
    }

    private fun load() = WindowSession(RuntimeEnvironment.getApplication(), { scene ->
        Track.entries.associateWith { if (scene == Scene.TOKYO) 0.2f else 0.4f }
    }, documents = testDocuments(), localTime = { wall }, localDate = { date }, now = { time })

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
        time = 892_500
        session.tick()
        assertEquals(0.5f, session.gain)
        assertEquals(8, session.state.sleepRemainingSeconds)
        time = 901_000
        session.tick()
        assertTrue(session.asleep)
        assertEquals(0, session.state.sleepMinutes)
        assertEquals(0, session.state.sleepRemainingSeconds)
        session.setSleep(0)
        assertEquals(1f, session.gain)
        assertEquals(0.46f, session.state.brightness)
        assertEquals(0.13f, session.state.levels[Track.WIND])
    }

    @Test fun extendingDuringTheFadeKeepsPlayingAndEasesBack() {
        session.setSleep(15)
        time = 892_500
        session.tick()
        session.extendSleep()
        assertEquals(.5f, session.gain, .001f)
        assertEquals(15 * 60 + 8, session.state.sleepRemainingSeconds)
        time += 300
        session.tick()
        assertTrue(session.gain in .7f..<1f)
        time += 300
        session.tick()
        assertEquals(1f, session.gain)
        assertFalse(session.asleep)
        assertFalse(session.state.spatialAudio)
    }

    @Test fun soundPresetsAreCreatedAppliedRenamedReplacedAndDeletedAcrossRestarts() {
        assertEquals(listOf("雨夜专注", "极光冥想", "林间午休"), session.state.soundPresets.map { it.name })
        session.selectScene(Scene.ALPS)
        session.previewPeriod(DayPeriod.DUSK)
        session.setLevel(Track.RAIL, .61f)
        session.saveSoundPreset("  归途\u0007 ")
        val id = checkNotNull(session.state.presetId)
        session.applySoundPreset("aurora-calm")
        assertEquals(Scene.AURORA, session.state.scene)
        assertEquals(FrameStyle.FROST, session.state.frame)
        assertEquals(DayPeriod.NIGHT, session.state.preview)
        assertEquals(.68f, session.state.levels[Track.LOFI])

        var restored = load()
        restored.applySoundPreset(id)
        assertEquals("归途", restored.state.soundPreset?.name)
        assertEquals(Scene.ALPS, restored.state.scene)
        assertEquals(DayPeriod.DUSK, restored.state.preview)
        assertEquals(.61f, restored.state.levels[Track.RAIL])
        restored.setLevel(Track.RAIL, .2f)
        restored.saveSoundPreset("归途")
        assertEquals(id, restored.state.customPresets.single().id)
        assertEquals(.2f, restored.state.customPresets.single().levels[Track.RAIL])
        restored.renameSoundPreset(id, "雨夜专注")
        restored.renameSoundPreset(id, "   ")
        restored.renameSoundPreset("rain-focus", "改名")
        assertEquals("归途", restored.state.customPresets.single().name)
        restored.renameSoundPreset(id, "夜车")
        assertEquals("夜车", load().state.customPresets.single().name)
        restored.saveSoundPreset("")
        restored.saveSoundPreset("")
        assertEquals(listOf("夜车", "我的声场 1", "我的声场 2"), load().state.customPresets.map { it.name })
        restored.deleteSoundPreset("rain-focus")
        restored.deleteSoundPreset(id)
        restored = load()
        assertEquals(5, restored.state.soundPresets.size)
        restored.applySoundPreset(id)
        assertNull(restored.state.presetId)
    }

    @Test fun aPresetSavedOverAFileKeepsWhateverViewIsOpen() {
        session.attach(host)
        session.importMedia(Scene.PHOTO, Uri.parse("content://documents/lake.webp"))
        session.setLevel(Track.FIRE, .7f)
        session.saveSoundPreset("湖边")
        val id = checkNotNull(session.state.presetId)
        assertNull(session.state.soundPreset?.scene)
        session.applySoundPreset("forest-nap")
        assertEquals(Scene.CABIN, session.state.scene)
        session.applySoundPreset(id)
        assertEquals(Scene.CABIN, session.state.scene)
        assertEquals(.7f, session.state.levels[Track.FIRE])
    }

    @Test fun damagedPresetsAndGalleryEntriesAreDroppedOneByOne() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("window", 0)
        prefs.edit().putString("soundPresets", """[{"id":"a","name":"好","scene":"VIDEO","period":"NOPE",
            |"levels":{"RAIN":7,"WIND":"NaN","FIRE":-1}},{"id":"b"},3,{"id":"rain-focus","name":"x","levels":{}}]"""
            .trimMargin()).putString("gallery", """[{"uri":"file:///x","type":"image/png"},{}]""")
            .putInt("rotation", 7).apply()
        val preset = load().state.customPresets.single()
        assertNull(preset.scene)
        assertNull(preset.period)
        assertEquals(listOf(1f, 0f, 0f, 0f, 0f, 0f), Track.entries.map { preset.levels[it] })
        assertTrue(load().state.gallery.isEmpty())
        assertEquals(0, load().state.rotationMinutes)
        prefs.edit().putString("soundPresets", "not json").putString("gallery", "{").apply()
        assertTrue(load().state.customPresets.isEmpty())
    }

    private fun collect(vararg names: String) = names.map { name ->
        Uri.parse("content://documents/$name").also {
            session.importMedia(if (name.endsWith("webp")) Scene.PHOTO else Scene.VIDEO, it)
            session.toggleCollected()
        }
    }

    @Test fun theGalleryStepsBothWaysAcrossPhotosAndVideosAndKeepsEveryGrant() {
        session.selectScene(Scene.CABIN)
        val (rain, snow, sea) = collect("rain.mp4", "snow.webp", "sea.webm")
        session.selectFrame(FrameStyle.WOOD)
        session.setLevel(Track.WIND, .77f)
        session.stepGallery(1)
        assertEquals(rain, session.video)
        session.stepGallery(-1)
        session.stepGallery(-1)
        assertEquals(snow, session.state.media?.uri)
        assertEquals(Scene.PHOTO, session.state.scene)
        assertEquals(FrameStyle.WOOD, session.state.frame)
        assertEquals(.77f, session.state.levels[Track.WIND])
        session.selectScene(Scene.ALPS)
        val restored = load()
        assertEquals(listOf(rain, snow, sea), restored.state.gallery.map { it.uri })
        assertTrue(listOf(rain, snow, sea).all(restored.documents::retained))
        restored.stepGallery(-1)
        assertEquals(sea, restored.video)
        // Leaving the list gives the grant back as soon as the file is no longer shown.
        restored.toggleCollected()
        assertTrue(restored.documents.retained(sea))
        restored.stepGallery(1)
        assertEquals(rain, restored.video)
        assertFalse(restored.documents.retained(sea))
        assertEquals(2, load().state.gallery.size)
    }

    @Test fun rotationWaitsAFullIntervalAndOnlyTurnsCollectedFiles() {
        val (rain, snow) = collect("rain.mp4", "snow.webp")
        session.setRotation(3)
        assertEquals(0, session.state.rotationMinutes)
        session.setRotation(5)
        time += 299_999
        session.tick()
        assertEquals(snow, session.state.media?.uri)
        time += 1
        session.tick()
        assertEquals(rain, session.video)
        time += 200_000
        session.stepGallery(1)
        time += 200_000
        session.tick()
        assertEquals("A manual step restarts the interval", snow, session.state.media?.uri)
        time += 100_000
        session.tick()
        assertEquals(rain, session.video)
        assertEquals(5, load().state.rotationMinutes)
        session.selectScene(Scene.AURORA)
        time += 3_600_000
        session.tick()
        assertEquals(Scene.AURORA, session.state.scene)
        session.stepGallery(1)
        session.setRotation(0)
        time += 3_600_000
        session.tick()
        assertEquals(rain, session.video)
    }

    @Test fun lostFilesAreSkippedAndTheBuiltInViewReturnsWhenNoneIsLeft() {
        session.selectScene(Scene.CABIN)
        val (rain, snow, sea) = collect("rain.mp4", "snow.webp", "sea.webm")
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        resolver.releasePersistableUriPermission(rain, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        session.stepGallery(1)
        assertEquals("A revoked grant is passed over", snow, session.state.media?.uri)
        session.mediaFailed(snow)
        assertEquals(sea, session.video)
        notices.clear()
        session.mediaFailed(sea)
        assertEquals(Scene.CABIN, session.state.scene)
        assertEquals(FrameStyle.WOOD, session.state.frame)
        assertEquals(listOf("文件不可用，已恢复风景窗"), notices)
        // An explicit step gives a remounted file another chance.
        session.stepGallery(1)
        assertEquals(snow, session.state.media?.uri)
        assertEquals(listOf(snow, sea), load().state.gallery.map { it.uri })
        resolver.releasePersistableUriPermission(snow, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        resolver.releasePersistableUriPermission(sea, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(Scene.CABIN, load().state.scene)
        assertTrue(load().state.gallery.isEmpty())
    }

    @Test fun aSharedVideoCannotBeCollectedAndPinAndBellPersist() {
        session.importMedia(Scene.VIDEO, videoIntent("shared.mp4").data!!, sharedVideoType = "video/mp4")
        session.toggleCollected()
        assertTrue(session.state.gallery.isEmpty())
        assertTrue(notices.single().contains("临时"))
        assertFalse(load().state.controlsPinned)
        assertTrue(load().state.focusChime)
        session.setControlsPinned(true)
        session.setFocusChime(false)
        assertTrue(load().state.controlsPinned)
        assertFalse(load().state.focusChime)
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

    private fun finishInterval() {
        session.toggleFocus()
        time += session.state.focus.durationSeconds * 1000L
        session.tick()
    }

    @Test fun todayCountsFinishedWorkWithItsRealLengthAndSurvivesRestart() {
        session.toggleFocus()
        session.setDurations(50, 10)
        time += 25 * 60_000L
        session.tick()
        session.tick()
        val day = date.toEpochDay()
        assertEquals(FocusDay(day, 1, 25), session.state.focusDay)
        finishInterval()
        assertEquals("A break is not work", FocusDay(day, 1, 25), session.state.focusDay)
        finishInterval()
        assertEquals(FocusDay(day, 2, 75), load().state.focusDay)
        session.resetFocus()
        assertEquals("Reset belongs to the timer", FocusDay(day, 2, 75), load().state.focusDay)
    }

    @Test fun clearingTodayLeavesTheRunningTimerAlone() {
        session.setDurations(1, 1)
        finishInterval()
        finishInterval()
        session.toggleFocus()
        val focus = session.state.focus
        session.clearFocusDay()
        assertEquals(focus, session.state.focus)
        assertEquals(FocusDay(date.toEpochDay()), load().state.focusDay)
        assertEquals(1, load().state.focus.completed)
    }

    @Test fun aNewLocalDayStartsFromZeroWhileOpenAndAfterReopening() {
        session.setDurations(1, 1)
        finishInterval()
        assertEquals(1, session.state.focusDay.rounds)
        date = date.plusDays(1)
        assertEquals(FocusDay(date.toEpochDay()), load().state.focusDay)
        session.tick()
        assertEquals(FocusDay(date.toEpochDay()), session.state.focusDay)
        // The reset is stored, so turning the date back cannot revive old numbers.
        date = date.minusDays(1)
        assertEquals(0, load().state.focusDay.rounds)
    }

    @Test fun aRoundCountsForTheDayItWasDue() {
        session.setDurations(25, 5)
        session.toggleFocus()
        // Due at 23:59:50, noticed twenty seconds later.
        time += 25 * 60_000L + 20_000L
        date = date.plusDays(1)
        wall = LocalTime.of(0, 0, 10)
        session.tick()
        assertEquals(1, session.state.focus.completed)
        assertEquals(FocusDay(date.toEpochDay()), session.state.focusDay)
        finishInterval()
        // Begun yesterday, finished ten seconds into today.
        session.toggleFocus()
        time += 25 * 60_000L
        session.tick()
        assertEquals(FocusDay(date.toEpochDay(), 1, 25), session.state.focusDay)
    }

    @Test fun damagedDayTotalsNeverGoNegativeAndTheDateSwitchPersists() {
        RuntimeEnvironment.getApplication().getSharedPreferences("window", 0).edit()
            .putLong("focusDay", date.toEpochDay()).putInt("focusDayRounds", -4).putInt("focusDayMinutes", -9).apply()
        assertEquals(FocusDay(date.toEpochDay()), load().state.focusDay)
        assertFalse(session.state.clockDate)
        session.setClockDate(true)
        assertTrue(load().state.clockDate)
    }

    @Test fun changedBuiltInPresetsReturnToTheirOriginalsWithoutTouchingOwnOnes() {
        assertFalse(session.state.canRestorePresets)
        session.setLevel(Track.FIRE, .9f)
        session.saveSoundPreset("归途")
        val own = session.state.customPresets
        for (original in builtInPresets) {
            session.applySoundPreset(original.id)
            // Only changes saved in earlier rounds count. Applying a preset is not a change.
            assertEquals(session.state.changedPresets.isNotEmpty(), session.state.canRestorePresets)
            session.previewPeriod(DayPeriod.DUSK)
            session.setLevel(Track.RAIL, .77f)
            assertTrue(session.state.canRestorePresets)
            session.saveSoundPreset(original.name)
            session.applySoundPreset(own.single().id)
        }
        session = load()
        session.attach(host)
        assertEquals(3, session.state.changedPresets.size)
        assertEquals(builtInPresets.map { it.name } + "归途", session.state.soundPresets.map { it.name })
        session.applySoundPreset("rain-focus")
        assertEquals(.77f, session.state.levels[Track.RAIL])
        session.restoreBuiltInPresets()
        assertEquals(builtInPresets.first().levels, session.state.levels)
        assertEquals(DayPeriod.NIGHT, session.state.preview)
        assertFalse(session.state.canRestorePresets)
        assertEquals(builtInPresets + own, load().state.soundPresets)
    }

    @Test fun restoringWhileAnOwnPresetPlaysKeepsItPlaying() {
        session.applySoundPreset("forest-nap")
        session.setLevel(Track.RAIL, .5f)
        session.saveSoundPreset("林间午休")
        session.selectScene(Scene.ALPS)
        session.setLevel(Track.WIND, .31f)
        session.saveSoundPreset("山风")
        val before = session.state
        session.restoreBuiltInPresets()
        assertEquals(before.copy(changedPresets = emptyList()), session.state)
        // Saving the untouched original is not a change.
        session.applySoundPreset("forest-nap")
        session.saveSoundPreset("林间午休")
        assertFalse(session.state.canRestorePresets)
    }

    @Test fun damagedChangesFallBackToTheOriginalPresets() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("window", 0)
        prefs.edit().putString("changedPresets", """[{"id":"rain-focus","name":"x","levels":{"RAIN":1}},
            |{"id":"aurora-calm"},{"id":"mine","name":"我的","levels":{}}]""".trimMargin()).apply()
        val changed = load().state.changedPresets.single()
        assertEquals("雨夜专注", changed.name)
        assertTrue(changed.builtIn)
        prefs.edit().putString("changedPresets", "{").apply()
        assertEquals(builtInPresets, load().state.soundPresets)
    }
}
