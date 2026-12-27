package dev.lethewind.vibewindow

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.net.URI
import java.time.LocalTime

/** The same session follows the window into the mixed reality stage. It never owns an Activity. */
internal class WindowSession(
    context: Context,
    private val defaults: (Scene) -> Map<Track, Float>,
    val documents: LocalDocuments = LocalDocuments(context.applicationContext.contentResolver),
    private val localTime: () -> LocalTime = { LocalTime.now() },
    private val compactChanged: (Boolean) -> Unit = {},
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
        it.copy(levels = defaults(it.scene), period = it.preview ?: DayPeriod.at(initialTime))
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
    private var host: Host? = null
    val playback = WindowPlayback(context.applicationContext, this)

    fun attach(target: Host) {
        // Hand off an in-flight document lookup before the old host unregisters its picker.
        val previous = host
        host = target
        if (previous !== target) previous?.deactivate()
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

    fun tick() {
        val time = now()
        val ended = focus.tick(time)
        val remaining = timer.seconds(time)
        val volume = timer.gain(time)
        val local = localTime()
        val period = state.preview ?: DayPeriod.at(local)
        val target = state.preview?.ambience ?: daylight(local)
        val fraction = (time - transitionStart) / 1000f
        val light = transitionFrom?.blend(target, fraction) ?: target
        if (fraction >= 1f) transitionFrom = null
        if (state.focus == focus.state && state.sleepMinutes == timer.minutes &&
            state.sleepRemainingSeconds == remaining && gain == volume &&
            state.period == period && light == ambience) return
        ambience = light
        gain = volume
        update(state.copy(period = period, focus = focus.state, sleepMinutes = timer.minutes,
            sleepRemainingSeconds = remaining), persist = ended)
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
            switchTo(scene, requestPlayback = true, media = media)
        }
    }

    fun mediaFailed(uri: Uri) {
        if (state.media?.uri != uri) return
        switchTo(previousScene, requestPlayback = false)
        host?.notifyUser("文件不可用，已恢复风景窗")
    }

    private fun switchTo(scene: Scene, requestPlayback: Boolean, media: LocalMedia? = null) {
        previousScene = backdrop
        val old = state.media
        // Keep a hand-picked frame on reselect/restart only. A new scene or document
        // always starts with its recommendation, including fallback after a decode error.
        val sameScenery = state.scene == scene && old?.uri == media?.uri
        update(state.copy(
            scene = scene,
            media = media,
            soundtrackMuted = media?.temporary == true || state.soundtrackMuted,
            levels = defaults(scene),
            hasPreset = store.preset(scene) != null,
            frame = if (sameScenery) state.frame else scene.defaultFrame
        ), requestPlayback = requestPlayback)
        val retained = media?.takeUnless { it.temporary }?.uri
        if (old != null && !old.temporary && old.uri != retained) documents.release(old.uri)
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
        update(state.copy(levels = levels), persist = false, requestPlayback = true)
    }

    override fun resetMix() =
        update(state.copy(levels = defaults(state.scene)), persist = false, requestPlayback = true)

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
    override fun setClockBrightness(value: Float) {
        if (value.isFinite()) update(state.copy(clockBrightness = value.coerceIn(0f, 1f)))
    }

    override fun setDurations(workMinutes: Int, breakMinutes: Int) {
        focus.configure(workMinutes, breakMinutes)
        update(state.copy(focus = focus.state))
    }

    override fun toggleFocus() {
        val ended = focus.toggle(now())
        update(state.copy(focus = focus.state), persist = ended)
        if (ended && !asleep) host?.intervalFinished()
    }

    override fun resetFocus() {
        focus.reset()
        update(state.copy(focus = focus.state))
    }

    override fun setSleep(minutes: Int) {
        timer.set(minutes, now())
        tick()
    }

    override fun toggleControls() {
        if (state.compact) toggleCompact()
        else update(state.copy(controlsVisible = !state.controlsVisible), persist = false)
    }

    override fun toggleCompact() {
        val compact = !state.compact
        update(state.copy(compact = compact, controlsVisible = !compact), persist = false)
        compactChanged(compact)
    }
}

internal fun validRadioUri(raw: String): Boolean = runCatching {
    val uri = URI(raw)
    uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
        uri.rawUserInfo == null && uri.rawFragment == null && uri.port in -1..65535
}.getOrDefault(false)
