package dev.lethewind.vibewindow.controls

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import dev.lethewind.vibewindow.Backdrop
import dev.lethewind.vibewindow.CHAMPAGNE
import dev.lethewind.vibewindow.DayPeriod
import dev.lethewind.vibewindow.FocusState
import dev.lethewind.vibewindow.FocusTimer
import dev.lethewind.vibewindow.FrameStyle
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.Placement
import dev.lethewind.vibewindow.SILVER
import dev.lethewind.vibewindow.Scene
import dev.lethewind.vibewindow.SleepTimer
import dev.lethewind.vibewindow.SoundPreset
import dev.lethewind.vibewindow.Track
import dev.lethewind.vibewindow.WindowActions
import dev.lethewind.vibewindow.WindowState
import dev.lethewind.vibewindow.fade
import dev.lethewind.vibewindow.rotationChoices
import dev.lethewind.vibewindow.validRadioUri
import java.util.Locale

internal class ScenePanel(context: Context, actions: WindowActions, backdrop: Backdrop?, close: () -> Unit) :
    DeckPanel(context, "窗景与光线", backdrop, close) {
    override val preferredWidth = 608
    private val scenes = Scene.entries.associateWith { scene ->
        val glyph = when (scene) {
            Scene.TOKYO -> Glyph.CITY
            Scene.ALPS -> Glyph.PEAKS
            Scene.CABIN -> Glyph.CABIN
            Scene.AURORA -> Glyph.SKY
            Scene.VIDEO -> Glyph.VIDEO
            Scene.PHOTO -> Glyph.PHOTO
        }
        val description = if (scene.local) "导入${scene.title}" else scene.title
        button(scene.title, description) { actions.selectScene(scene) }.apply {
            icon(glyph, 25, above = true)
            minHeight = dp(78)
        }
    }
    private val document = label("", 13, SILVER).apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.MIDDLE
    }
    private val originalMute = DeckSwitch(context, "原声静音", actions::setSoundtrackMuted)
    private val originalLevel = Slider(context, "原声音量") { actions.setSoundtrackLevel(it / 100f) }
    private val previous = button("上一张", "上一张收藏") { actions.stepGallery(-1) }
    private val next = button("下一张", "下一张收藏") { actions.stepGallery(1) }
    private val collect = button("收藏当前", "收藏当前文件") { actions.toggleCollected() }
    private val rotation = rotationChoices.associateWith { minutes ->
        val title = if (minutes == 0) "关闭" else "$minutes 分钟"
        button(title, "轮播 $title") { actions.setRotation(minutes) }
    }
    private val steps: View
    private val intervals: View
    private val automatic = button("自动", "自动时段") { actions.previewPeriod(null) }
    private val periods = DayPeriod.entries.associateWith { period ->
        button(period.title) { actions.previewPeriod(period) }
    }
    private val daylight = label("", 13, SILVER)
    private val frames = FrameStyle.entries.associateWith { frame ->
        val glyph = when (frame) {
            FrameStyle.PORTAL -> Glyph.PORTAL
            FrameStyle.WOOD -> Glyph.WALNUT
            FrameStyle.TRAIN -> Glyph.PORTHOLE
            FrameStyle.FROST -> Glyph.FROSTED
        }
        button(frame.title) { actions.selectFrame(frame) }.apply {
            icon(glyph, 21, above = true)
            minHeight = dp(64)
        }
    }
    private val brightness = Slider(context, "景观亮度") { actions.setBrightness(it / 100f) }

    init {
        choices(scenes.values)
        row(document, 8)
        row(originalMute, 6)
        row(originalLevel)
        steps = choices(listOf(previous, collect, next), space = 6)
        intervals = choices(rotation.values, space = 6, title = "轮播")
        row(daylight, 12)
        choices(listOf(automatic) + periods.values, space = 6)
        section("窗框")
        choices(frames.values)
        row(brightness, 8)
    }

    override fun bind(state: WindowState) {
        scenes.forEach { (scene, button) -> button.isSelected = state.scene == scene }
        val collected = state.galleryIndex >= 0
        document.text = listOfNotNull(
            if (collected) "${state.galleryIndex + 1} / ${state.gallery.size}" else null,
            state.media?.title?.ifBlank { null }
        ).joinToString(" · ")
        document.isVisible = !document.text.isNullOrBlank()
        steps.isVisible = state.media != null || state.gallery.isNotEmpty()
        intervals.isVisible = state.gallery.isNotEmpty()
        val others = state.gallery.size - if (collected) 1 else 0
        previous.isEnabled = others > 0
        next.isEnabled = others > 0
        collect.isEnabled = state.media != null
        collect.isSelected = collected
        collect.text = if (collected) "移出收藏" else "收藏当前"
        rotation.forEach { (minutes, button) -> button.isSelected = state.rotationMinutes == minutes }
        originalMute.isVisible = state.scene == Scene.VIDEO
        originalLevel.isVisible = state.scene == Scene.VIDEO
        originalMute.bind(state.soundtrackMuted)
        originalLevel.bind(state.soundtrackLevel)
        automatic.isSelected = state.preview == null
        periods.forEach { (period, button) -> button.isSelected = state.preview == period }
        daylight.text = if (state.preview == null) "随当地时间 · ${state.period.title}" else "时段预览 · ${state.period.title}"
        frames.forEach { (frame, button) -> button.isSelected = state.frame == frame }
        brightness.bind(state.brightness)
    }
}

/** The sound field beside the faders, or the faders alone where a window is too narrow for both. */
private class FieldAndFaders(context: Context, private val field: View, private val faders: Collection<View>) :
    ViewGroup(context) {
    private val gap = dp(18)

    init {
        addView(field)
        faders.forEach { addView(it) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val side = if (width >= dp(560)) minOf(dp(260), width * 38 / 100) else 0
        val room = if (side == 0) width else width - side - gap
        var height = 0
        for (fader in faders) {
            fader.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            height += fader.measuredHeight
        }
        field.measure(MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(if (side == 0) 0 else height, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        field.layout(0, 0, field.measuredWidth, field.measuredHeight)
        val x = if (field.measuredWidth == 0) 0 else field.measuredWidth + gap
        var y = 0
        for (fader in faders) {
            fader.layout(x, y, x + fader.measuredWidth, y + fader.measuredHeight)
            y += fader.measuredHeight
        }
    }
}

private fun View.editor(description: String, prompt: String) = EditText(context).apply {
    contentDescription = description
    hint = prompt
    setHintTextColor(PEARL.fade(.5f))
    setTextColor(PEARL)
    textSize = 14f
    isSingleLine = true
    isSaveEnabled = false
    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    background = surface()
    minHeight = dp(TARGET)
    setPadding(dp(12), 0, dp(12), 0)
}

internal class MixPanel(context: Context, private val actions: WindowActions, backdrop: Backdrop?, close: () -> Unit) :
    DeckPanel(context, "空间混音", backdrop, close) {
    private val mute = button("静音") { actions.toggleMute() }.apply {
        icon(Glyph.MUTE, 18)
        // Wide enough for both labels, so it stays under the ray that pressed it.
        minWidth = dp(104)
        stateDescription = "有声"
    }
    private val tracks = Track.entries.associateWith { track ->
        Slider(context, track.title, track.position) { actions.setLevel(track, it / 100f) }
    }
    private val field = SoundField(context)
    private val coexist = DeckSwitch(context, "与视频 / 阅读共存", actions::setCoexist)
    private val spatial = DeckSwitch(context, "PICO 原生空间声", actions::setSpatialAudio)
    override val preferredWidth = 768
    private val load = button("载入", "载入混音") { actions.loadPreset() }
    private val addressError = label("请输入有效的 HTTPS 电台地址", 13, CHAMPAGNE).apply {
        visibility = GONE
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var presets = emptyList<SoundPreset>()
    private var presetButtons = emptyMap<String, Button>()
    private val presetGrid = Choices(context, emptyList())
    private var chosen: SoundPreset? = null
    private val presetField = editor("预设名称", "预设名称").apply {
        inputType = InputType.TYPE_CLASS_TEXT
        filters = arrayOf(InputFilter.LengthFilter(16))
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    private val store = button("存为预设") { finishNaming { actions.saveSoundPreset(it) } }
    private val rename = button("重命名", "重命名预设") {
        chosen?.let { preset -> finishNaming { actions.renameSoundPreset(preset.id, it) } }
    }
    private val delete = button("删除", "删除预设") {
        chosen?.let { preset ->
            presetField.text.clear()
            actions.deleteSoundPreset(preset.id)
        }
    }
    private val restore = button("恢复内置", "恢复内置预设") { actions.restoreBuiltInPresets() }
    private val url = editor("HTTPS 电台地址", "https://…").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        doAfterTextChanged { addressError.visibility = GONE }
        setOnEditorActionListener { _, action, key ->
            if (action == EditorInfo.IME_ACTION_GO ||
                (key?.keyCode == KeyEvent.KEYCODE_ENTER && key.action == KeyEvent.ACTION_DOWN)) {
                startRadio()
                true
            } else false
        }
    }
    private var appliedUrl = ""
    private var radioOn = false
    private val radio = button("开启电台", "电台开关") {
        if (radioOn) actions.setRadio(appliedUrl, false) else startRadio()
    }.apply { stateDescription = "已关闭" }

    init {
        header.addView(mute, 1, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        row(FieldAndFaders(context, field, tracks.values))
        val save = button("保存", "保存混音") { actions.savePreset() }
        val reset = button("重置", "重置混音") { actions.resetMix() }
        choices(listOf(save, load, reset), space = 8)
        row(coexist, 8)
        section("声场预设")
        row(presetGrid)
        row(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(presetField, LayoutParams(0, WRAP_CONTENT, 1f))
            for (action in listOf(store, rename, delete)) {
                addView(action, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
            }
        }, 6)
        choices(listOf(restore), space = 6)
        section("网络电台 · HTTPS")
        row(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(url, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(radio, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        })
        row(addressError, 6)
        section("头部追踪")
        row(spatial)
    }

    private fun finishNaming(action: (String) -> Unit) {
        windowInsetsController?.hide(WindowInsets.Type.ime())
        presetField.clearFocus()
        action(presetField.text.toString())
    }

    private fun bindPresets(state: WindowState) {
        if (presets != state.soundPresets) {
            presets = state.soundPresets
            presetButtons = presets.associate { preset ->
                preset.id to button(preset.name, "应用预设 ${preset.name}") { actions.applySoundPreset(preset.id) }
            }
            presetGrid.show(presetButtons.values)
        }
        presetButtons.forEach { (id, button) -> button.isSelected = id == state.presetId }
        val preset = state.soundPreset
        if (chosen != preset) {
            chosen = preset
            // The name of an own preset is ready to be edited or saved over.
            if (preset != null && !presetField.hasFocus()) presetField.setText(if (preset.builtIn) "" else preset.name)
        }
        rename.isEnabled = preset?.builtIn == false
        delete.isEnabled = rename.isEnabled
        restore.isEnabled = state.canRestorePresets
    }

    private fun startRadio() {
        val address = url.text.toString().trim()
        if (!validRadioUri(address)) {
            addressError.visibility = VISIBLE
            url.requestFocus()
            addressError.doOnLayout { it.requestRectangleOnScreen(Rect(0, 0, it.width, it.height)) }
            return
        }
        windowInsetsController?.hide(WindowInsets.Type.ime())
        url.clearFocus()
        if (url.text.toString() != address) url.setText(address)
        actions.setRadio(address, true)
    }

    override fun bind(state: WindowState) {
        field.bind(state.levels, state.muted)
        coexist.bind(state.coexist)
        spatial.bind(state.spatialAudio)
        tracks.forEach { (track, slider) -> slider.bind(state.levels[track] ?: 0f) }
        if (mute.isSelected != state.muted) {
            mute.isSelected = state.muted
            mute.text = if (state.muted) "已静音" else "静音"
            mute.stateDescription = if (state.muted) "已静音" else "有声"
        }
        load.isEnabled = state.hasPreset
        bindPresets(state)
        // A clock tick or a focus move onto the switch must not replace an unsubmitted draft.
        if (state.radioUrl != appliedUrl) {
            if (!url.hasFocus() && url.text.toString() == appliedUrl) url.setText(state.radioUrl)
            appliedUrl = state.radioUrl
        }
        if (radioOn != state.radioOn) {
            radioOn = state.radioOn
            radio.isSelected = radioOn
            radio.text = if (radioOn) "关闭电台" else "开启电台"
            radio.stateDescription = if (radioOn) "已开启" else "已关闭"
        }
    }
}

internal class WidgetPanel(context: Context, actions: WindowActions, backdrop: Backdrop?, close: () -> Unit) :
    DeckPanel(context, "小组件", backdrop, close) {
    private val clock = DeckSwitch(context, "时钟组件", actions::showClock)
    private val focus = DeckSwitch(context, "专注组件", actions::showFocus)
    private val chime = DeckSwitch(context, "专注提示音", actions::setFocusChime)
    private val positions = Placement.entries.associateWith { placement ->
        button(placement.title) { actions.setPlacement(placement) }
    }
    private val hour12 = button("12 小时", "12 小时制") { actions.setHour24(false) }
    private val hour24 = button("24 小时", "24 小时制") { actions.setHour24(true) }
    private val date = DeckSwitch(context, "日期与星期", actions::setClockDate)
    private val dimmer = Slider(context, "时钟亮度") { actions.setClockBrightness(it / 100f) }
    private var durations = FocusState()
    private val work = Slider(context, "专注时长", minutes = 120) {
        actions.setDurations(it, durations.breakMinutes)
    }
    private val rest = Slider(context, "休息时长", minutes = 60) {
        actions.setDurations(durations.workMinutes, it)
    }
    private val lengths = FocusTimer.CHOICES.associateWith { (work, rest) ->
        button("$work / $rest", "专注 $work 分钟，休息 $rest 分钟") { actions.setDurations(work, rest) }
    }
    // Always takes up its line, so nothing moves under the ray when an interval is held.
    private val hint = label("", 13, SILVER)
    private val today = label("", 14, SILVER)
    private val clear = button("清零今日", "清零今日专注统计") { actions.clearFocusDay() }

    init {
        choices(listOf(clock, focus, chime))
        choices(positions.values, space = 6, title = "排布")
        choices(listOf(hour12, hour24), space = 6, title = "时制")
        row(date, 6)
        row(dimmer)
        choices(lengths.values, space = 6, title = "档位")
        row(hint, 6)
        row(work)
        row(rest)
        row(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(today, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(clear, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        }, 6)
    }

    override fun bind(state: WindowState) {
        clock.bind(state.clockVisible)
        focus.bind(state.focusVisible)
        chime.bind(state.focusChime)
        positions.forEach { (position, button) -> button.isSelected = state.placement == position }
        hour12.isSelected = !state.hour24
        hour24.isSelected = state.hour24
        dimmer.bind(state.clockBrightness)
        durations = state.focus
        work.bind(durations.workMinutes)
        rest.bind(durations.breakMinutes)
        lengths.forEach { (length, button) ->
            button.isSelected = length == durations.workMinutes to durations.breakMinutes
        }
        date.bind(state.clockDate)
        val note = if (durations.heldMinutes > 0) "本轮仍为 ${durations.heldMinutes} 分钟，新时长下次生效"
            else "专注 / 休息，单位为分钟"
        if (hint.text.toString() != note) hint.text = note
        val day = state.focusDay
        val total = "今日 ${day.rounds} 轮 · ${day.minutes} 分钟"
        if (today.text.toString() != total) today.text = total
        clear.isEnabled = day.rounds > 0
    }
}

internal val WindowState.hasSleepTimer: Boolean
    get() = sleepMinutes > 0 || sleepRemainingSeconds > 0

internal class SleepPanel(context: Context, actions: WindowActions, backdrop: Backdrop?, close: () -> Unit) :
    DeckPanel(context, "睡眠定时", backdrop, close) {
    private val remaining = label("未开启", 30, PEARL).apply {
        gravity = Gravity.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
        setPadding(0, dp(6), 0, dp(18))
    }
    private val presets = SleepTimer.CHOICES.associateWith { minutes ->
        button("$minutes 分钟", "睡眠 $minutes 分钟") { actions.setSleep(minutes) }
    }
    private val extend = button("延长 15 分钟", "延长睡眠定时 15 分钟") { actions.extendSleep() }
    private val cancel = button("取消定时", "取消睡眠定时", quiet = true) { actions.setSleep(0) }
    private var lastSeconds: Int? = null

    init {
        row(remaining)
        choices(presets.values)
        choices(listOf(extend, cancel), space = 6)
    }

    override fun bind(state: WindowState) {
        presets.forEach { (minutes, button) -> button.isSelected = minutes == state.sleepMinutes }
        val seconds = if (state.hasSleepTimer) state.sleepRemainingSeconds.coerceAtLeast(0) else null
        cancel.isEnabled = state.hasSleepTimer
        extend.isEnabled = state.hasSleepTimer
        if (lastSeconds == seconds) return
        lastSeconds = seconds
        remaining.text = if (seconds != null) {
            SpannableString(String.format(Locale.ROOT, "剩余 %02d:%02d", seconds / 60, seconds % 60)).apply {
                setSpan(RelativeSizeSpan(.5f), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(SILVER), 0, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else "未开启"
    }
}
