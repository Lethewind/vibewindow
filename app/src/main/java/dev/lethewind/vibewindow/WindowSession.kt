package dev.lethewind.vibewindow

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.URI
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

/** The same session follows the window into the mixed reality stage. It never owns an Activity. */
internal class WindowSession(
    context: Context,
    private val defaults: (Scene) -> Map<Track, Float>,
    val documents: LocalDocuments = LocalDocuments(context.applicationContext.contentResolver),
    private val localTime: () -> LocalTime = { LocalTime.now() },
    private val compactChanged: (Boolean) -> Unit = {},
    private val localDate: () -> LocalDate = { LocalDate.now() },
    private val now: () -> Long = SystemClock::elapsedRealtime
) : WindowActions {
    interface Host {
        fun render()
        fun deactivate()
        fun pickMedia(scene: Scene)
        fun notifyUser(message: String)
        fun intervalFinished()
    }

    private val store = WindowStore(context)
    private val timer = SleepTimer()
    private var selection: Job? = null
    private var previousScene = store.backdrop
    val backdrop get() = if (state.scene.local) previousScene else state.scene
    private val initialTime = localTime()
    var state = store.read(documents).let {
        it.copy(levels = defaults(it.scene), period = it.preview ?: DayPeriod.at(initialTime),
            focusDay = it.focusDay.on(localDate().toEpochDay()))
    }
        private set
    private val focus = FocusTimer(state.focus)
    val video: Uri? get() = state.media?.takeIf { it.scene == Scene.VIDEO }?.uri
    var ambience = state.preview?.ambience ?: daylight(initialTime)
        private set
    private var transitionFrom: Ambience? = null
    private var transitionStart = 0L
    val changingLight get() = transitionFrom != null
    var gain = 1f
        private set
    val asleep get() = gain == 0f
    val masterGain get() = when {
        state.muted -> 0f
        state.coexist -> gain * .32f
        else -> gain
    }
    private val dock = DockIdle(now())
    // Files that failed since the last explicit retry. The list itself keeps them.
    private val unavailable = mutableSetOf<Uri>()
    private var galleryDirection = 1
    private var shownSince = now()
    private var host: Host? = null
    val playback = WindowPlayback(context.applicationContext, this)

    fun attach(target: Host) {
        // Hand off an in-flight document lookup before the old host unregisters its picker.
        val previous = host
        host = target
        if (previous !== target) previous?.deactivate()
        dock.restart(now())
        target.render()
    }

    fun detach(target: Host) {
        if (host === target) {
            selection?.cancel()
            host = null
        }
    }

    private fun update(value: WindowState, persist: Boolean = true, requestPlayback: Boolean = false) {
        state = value
        if (persist) store.write(value)
        host?.render()
        playback.sync(requestPlayback && !value.muted)
    }

    /** A round belongs to the day it was due, even when the tick that notices it comes after midnight. */
    private fun focusDay(ended: Boolean): FocusDay {
        val today = localDate()
        val current = state.focusDay.on(today.toEpochDay())
        if (!ended || !focus.state.resting) return current
        val due = today.atTime(localTime()).minus(Duration.ofMillis(focus.overdueMs)).toLocalDate()
        return if (due == today) current.plus(focus.finishedMinutes) else current
    }

    fun tick() {
        val time = now()
        val ended = focus.tick(time)
        val day = focusDay(ended)
        rotateGallery(time)
        timer.tick(time)
        val remaining = timer.seconds(time)
        val volume = timer.gain(time)
        val local = localTime()
        val period = state.preview ?: DayPeriod.at(local)
        val target = state.preview?.ambience ?: daylight(local)
        val fraction = (time - transitionStart) / 1000f
        val light = transitionFrom?.blend(target, fraction) ?: target
        if (fraction >= 1f) transitionFrom = null
        val rest = state.controlsVisible && !state.controlsPinned && !state.compact &&
            volume > 0f && dock.due(time)
        if (state.focus == focus.state && state.focusDay == day && state.sleepMinutes == timer.minutes &&
            state.sleepRemainingSeconds == remaining && gain == volume &&
            state.period == period && light == ambience && !rest) return
        ambience = light
        gain = volume
        val persist = ended || state.focusDay != day
        update(state.copy(period = period, focus = focus.state, focusDay = day, sleepMinutes = timer.minutes,
            sleepRemainingSeconds = remaining, controlsVisible = state.controlsVisible && !rest,
            controlsResting = state.controlsResting || rest), persist = persist)
        if (ended && !asleep) host?.intervalFinished()
    }

    override fun selectScene(scene: Scene) {
        selection?.cancel()
        if (scene.local) host?.pickMedia(scene) else switchTo(scene, requestPlayback = true)
    }

    fun importMedia(scene: Scene, uri: Uri, sharedVideoType: String? = null) {
        selection?.cancel()
        selection = CoroutineScope(Dispatchers.Main.immediate).launch {
            val media = documents.inspect(uri, sharedVideoType)
            if (media == null || media.scene != scene) {
                host?.notifyUser("无法打开此文件，请选择支持的本地视频或照片")
                return@launch
            }
            if (!media.temporary && !documents.retain(uri)) {
                host?.notifyUser("未获得持续读取权限，请重新选择本地文件")
                return@launch
            }
            if (media.temporary && asleep) setSleep(0)
            unavailable -= uri
            switchTo(scene, requestPlayback = true, media = media)
        }
    }

    fun mediaFailed(uri: Uri) {
        if (state.media?.uri != uri) return
        if (state.galleryIndex >= 0) {
            unavailable += uri
            if (advance(galleryDirection, requested = false)) {
                host?.notifyUser("文件不可用，已切换到下一个收藏")
                return
            }
        }
        switchTo(previousScene, requestPlayback = false)
        host?.notifyUser("文件不可用，已恢复风景窗")
    }

    /** The next collected file that can still be read, in either direction. */
    private fun advance(direction: Int, requested: Boolean): Boolean {
        val items = state.gallery
        val index = state.galleryIndex
        val start = if (index < 0 && direction < 0) 0 else index
        val order = (1..items.size).map { items[(start + direction * it).mod(items.size)] }
            .filter { it.uri != state.media?.uri && documents.retained(it.uri) }
        var next = order.firstOrNull { it.uri !in unavailable }
        if (next == null && requested) {
            // Removable storage can return. An explicit step tries everything once more.
            unavailable.clear()
            next = order.firstOrNull()
        }
        if (next == null) return false
        galleryDirection = direction
        // Turning a page keeps the frame and the mix. Only the picture changes.
        val turning = state.scene.local
        switchTo(next.scene, requested, next, levels = if (turning) state.levels else defaults(next.scene),
            presetId = state.presetId.takeIf { turning }, keepFrame = turning)
        return true
    }

    private fun rotateGallery(time: Long) {
        if (state.rotationMinutes == 0 || asleep || state.galleryIndex < 0 ||
            time - shownSince < state.rotationMinutes * 60_000L) return
        shownSince = time
        advance(1, requested = false)
    }

    private fun switchTo(
        scene: Scene,
        requestPlayback: Boolean,
        media: LocalMedia? = null,
        base: WindowState = state,
        levels: Map<Track, Float> = defaults(scene),
        presetId: String? = null,
        keepFrame: Boolean = false
    ) {
        shownSince = now()
        previousScene = backdrop
        val old = state.media
        // Keep a hand-picked frame on reselect/restart only. A new scene or document
        // always starts with its recommendation, including fallback after a decode error.
        val sameScenery = keepFrame || state.scene == scene && old?.uri == media?.uri
        update(base.copy(
            scene = scene,
            media = media,
            soundtrackMuted = media?.temporary == true || state.soundtrackMuted,
            levels = levels,
            presetId = presetId,
            hasPreset = store.preset(scene) != null,
            frame = if (sameScenery) state.frame else scene.defaultFrame
        ), requestPlayback = requestPlayback)
        val retained = media?.takeUnless { it.temporary }?.uri
        if (old != null && !old.temporary && old.uri != retained &&
            state.gallery.none { it.uri == old.uri }) documents.release(old.uri)
    }

    override fun selectFrame(frame: FrameStyle) = update(state.copy(frame = frame))

    override fun setBrightness(value: Float) {
        if (value.isFinite()) update(state.copy(brightness = value.coerceIn(0f, 1f)))
    }

    override fun previewPeriod(period: DayPeriod?) {
        if (period == state.preview) return
        transitionFrom = ambience
        transitionStart = now()
        update(state.copy(preview = period, period = period ?: DayPeriod.at(localTime())))
    }

    override fun setSoundtrackMuted(muted: Boolean) =
        update(state.copy(soundtrackMuted = muted), requestPlayback = !muted)

    override fun setSoundtrackLevel(value: Float) {
        if (value.isFinite()) update(state.copy(soundtrackLevel = value.coerceIn(0f, 1f)),
            requestPlayback = !state.soundtrackMuted && value > 0)
    }

    override fun setSpatialAudio(enabled: Boolean) =
        update(state.copy(spatialAudio = enabled))

    override fun setCoexist(enabled: Boolean) =
        update(state.copy(coexist = enabled), requestPlayback = true)

    override fun setLevel(track: Track, value: Float) {
        if (value.isFinite()) {
            val levels = state.levels + (track to value.coerceIn(0f, 1f))
            update(state.copy(levels = levels), persist = false, requestPlayback = true)
        }
    }

    override fun toggleMute() = update(state.copy(muted = !state.muted), requestPlayback = state.muted)

    override fun savePreset() {
        store.savePreset(state.scene, state.levels)
        update(state.copy(hasPreset = true), persist = false)
        host?.notifyUser("已保存「${state.scene.title}」混音")
    }

    override fun loadPreset() {
        val levels = store.preset(state.scene) ?: return
        update(state.copy(levels = levels, presetId = null), persist = false, requestPlayback = true)
    }

    override fun resetMix() = update(state.copy(levels = defaults(state.scene), presetId = null),
        persist = false, requestPlayback = true)

    /** Saving under the name of an own preset replaces it. A built-in one can be restored later. */
    override fun saveSoundPreset(name: String) {
        val own = state.customPresets
        val title = presetName(name) ?: generateSequence(1) { it + 1 }.map { "我的声场 $it" }
            .first { candidate -> state.soundPresets.none { it.name == candidate } }
        val original = builtInPresets.firstOrNull { it.name == title }
        if (original != null) {
            val changed = original.copy(scene = state.scene.takeUnless { it.local }, period = state.preview,
                levels = Track.entries.associateWith { state.levels[it] ?: 0f })
            val others = state.changedPresets.filterNot { it.id == original.id }
            update(state.copy(changedPresets = if (changed == original) others else others + changed,
                presetId = original.id))
            host?.notifyUser("已修改内置预设「$title」，可用「恢复内置」还原")
            return
        }
        val existing = own.firstOrNull { it.name == title }
        if (existing == null && own.size >= MAX_PRESETS) {
            host?.notifyUser("最多保存 $MAX_PRESETS 个预设，请先删除一个")
            return
        }
        val preset = SoundPreset(existing?.id ?: UUID.randomUUID().toString(), title,
            state.scene.takeUnless { it.local }, state.preview,
            Track.entries.associateWith { state.levels[it] ?: 0f })
        update(state.copy(
            customPresets = if (existing == null) own + preset else own.map { if (it.id == preset.id) preset else it },
            presetId = preset.id
        ))
        host?.notifyUser("已保存预设「$title」")
    }

    /** View, light and all six faders change in one step, so the engine hears a single crossfade. */
    override fun applySoundPreset(id: String) {
        val preset = state.soundPresets.firstOrNull { it.id == id } ?: return
        selection?.cancel()
        if (preset.period != state.preview) {
            transitionFrom = ambience
            transitionStart = now()
        }
        val base = state.copy(preview = preset.period, period = preset.period ?: DayPeriod.at(localTime()))
        val scene = preset.scene
        if (scene == null) update(base.copy(levels = preset.levels, presetId = id), requestPlayback = true)
        else switchTo(scene, requestPlayback = true, base = base, levels = preset.levels, presetId = id)
    }

    override fun renameSoundPreset(id: String, name: String) {
        val title = presetName(name)
        if (title == null || state.customPresets.none { it.id == id }) return
        if (state.soundPresets.any { it.name == title && it.id != id }) {
            host?.notifyUser("已有同名预设「$title」")
            return
        }
        update(state.copy(customPresets = state.customPresets.map { if (it.id == id) it.copy(name = title) else it }))
    }

    override fun deleteSoundPreset(id: String) {
        if (state.customPresets.none { it.id == id }) return
        update(state.copy(customPresets = state.customPresets.filterNot { it.id == id },
            presetId = state.presetId.takeUnless { it == id }))
    }

    override fun restoreBuiltInPresets() {
        if (!state.canRestorePresets) return
        val current = state.presetId?.takeIf { id -> builtInPresets.any { it.id == id } }
        update(state.copy(changedPresets = emptyList()))
        // The preset in use returns to its original as well, so the change can be heard at once.
        if (current != null) applySoundPreset(current)
        host?.notifyUser("已恢复内置预设，自定义预设未改动")
    }

    override fun toggleCollected() {
        val media = state.media ?: return
        val collected = state.galleryIndex >= 0
        if (!collected && media.temporary) {
            host?.notifyUser("分享来的视频只有临时权限，请用「本地视频」导入后再收藏")
            return
        }
        if (!collected && state.gallery.size >= MAX_GALLERY) {
            host?.notifyUser("最多收藏 $MAX_GALLERY 个文件")
            return
        }
        shownSince = now()
        // The current file keeps its grant until another view replaces it.
        update(state.copy(gallery = if (collected) state.gallery.filterNot { it.uri == media.uri }
            else state.gallery + media))
    }

    override fun stepGallery(direction: Int) {
        if (state.gallery.isEmpty() || direction == 0) return
        selection?.cancel()
        if (!advance(if (direction > 0) 1 else -1, requested = true)) host?.notifyUser("没有其他可用的收藏")
    }

    override fun setRotation(minutes: Int) {
        if (minutes !in rotationChoices) return
        shownSince = now()
        update(state.copy(rotationMinutes = minutes))
    }

    override fun setRadio(url: String, enabled: Boolean) {
        val address = url.trim()
        if (enabled && !validRadioUri(address)) {
            host?.notifyUser("请输入有效的 HTTPS 音频地址")
            return
        }
        update(state.copy(radioUrl = address, radioOn = enabled), persist = false, requestPlayback = enabled)
    }

    fun radioFailed() {
        if (state.radioOn) {
            update(state.copy(radioOn = false), persist = false)
            host?.notifyUser("电台暂不可用，已切回本地音景")
        }
    }

    override fun showClock(visible: Boolean) = update(state.copy(clockVisible = visible))
    override fun showFocus(visible: Boolean) = update(state.copy(focusVisible = visible))
    override fun setPlacement(placement: Placement) = update(state.copy(placement = placement))
    override fun setHour24(enabled: Boolean) = update(state.copy(hour24 = enabled))
    override fun setClockDate(visible: Boolean) = update(state.copy(clockDate = visible))
    override fun setClockBrightness(value: Float) {
        if (value.isFinite()) update(state.copy(clockBrightness = value.coerceIn(0f, 1f)))
    }

    override fun setDurations(workMinutes: Int, breakMinutes: Int) {
        focus.configure(workMinutes, breakMinutes)
        update(state.copy(focus = focus.state))
    }

    override fun toggleFocus() {
        val ended = focus.toggle(now())
        update(state.copy(focus = focus.state, focusDay = focusDay(ended)), persist = ended)
        if (ended && !asleep) host?.intervalFinished()
    }

    override fun resetFocus() {
        focus.reset()
        update(state.copy(focus = focus.state))
    }

    override fun clearFocusDay() = update(state.copy(focusDay = FocusDay(localDate().toEpochDay())))

    override fun setFocusChime(enabled: Boolean) = update(state.copy(focusChime = enabled))

    override fun setSleep(minutes: Int) {
        timer.set(minutes, now())
        tick()
    }

    override fun extendSleep() {
        timer.extend(SleepTimer.EXTENSION, now())
        tick()
    }

    override fun toggleControls() {
        if (state.compact) toggleCompact()
        else {
            val visible = !state.controlsVisible
            if (visible) dock.touch(now()) else dock.dismissed()
            update(state.copy(controlsVisible = visible, controlsResting = false), persist = false)
        }
    }

    override fun setControlsPinned(pinned: Boolean) {
        dock.touch(now())
        update(state.copy(controlsPinned = pinned))
    }

    /** Any touch, key or resume postpones the rest. None of these three renders by itself. */
    fun touchControls() = dock.touch(now())

    fun holdControls(active: Boolean) = dock.hold(active, now())

    fun controlsTimeout(millis: Long) {
        dock.timeoutMs = millis
    }

    fun hoverControls(inside: Boolean) {
        if (dock.hover(inside, now()) && !state.controlsVisible && !state.compact && !asleep) toggleControls()
    }

    override fun toggleCompact() {
        val compact = !state.compact
        dock.touch(now())
        update(state.copy(compact = compact, controlsVisible = !compact, controlsResting = false), persist = false)
        compactChanged(compact)
    }
}

internal fun validRadioUri(raw: String): Boolean = runCatching {
    val uri = URI(raw)
    uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.rawFragment == null && uri.port in -1..65535
}.getOrDefault(false)
