package dev.lethewind.vibewindow

enum class Scene(val title: String) {
    TOKYO("东京雨夜"), ALPS("雪山列车"), CABIN("北欧木屋"), AURORA("极光星空"),
    VIDEO("本地视频"), PHOTO("本地照片");

    val local get() = this == VIDEO || this == PHOTO
}

enum class FrameStyle(val title: String) {
    PORTAL("任意门"), WOOD("暖木"), TRAIN("列车舷窗"), FROST("磨砂玻璃")
}

enum class Track(val title: String, val position: String) {
    RAIN("雨声", "上方"), THUNDER("远雷", "右后"), FIRE("柴火", "左前"),
    RAIL("铁轨", "下方"), WIND("夜风", "两侧"), LOFI("Lo-Fi", "环绕")
}

enum class Placement(val title: String) {
    LEFT("左侧"), SPLIT("分列"), RIGHT("右侧")
}

data class FocusState(
    val workMinutes: Int = 25,
    val breakMinutes: Int = 5,
    val resting: Boolean = false,
    val running: Boolean = false,
    val remainingSeconds: Int = 25 * 60,
    val completed: Int = 0
) {
    val durationSeconds: Int get() = (if (resting) breakMinutes else workMinutes) * 60
}

data class WindowState(
    val scene: Scene = Scene.TOKYO,
    val media: LocalMedia? = null,
    val soundtrackMuted: Boolean = true,
    val soundtrackLevel: Float = .5f,
    val coexist: Boolean = false,
    val preview: DayPeriod? = null,
    val period: DayPeriod = DayPeriod.DAY,
    val frame: FrameStyle = FrameStyle.PORTAL,
    val brightness: Float = 1f,
    val levels: Map<Track, Float> = emptyMap(),
    val hasPreset: Boolean = false,
    val muted: Boolean = false,
    val radioUrl: String = "",
    val radioOn: Boolean = false,
    val clockVisible: Boolean = true,
    val focusVisible: Boolean = false,
    val placement: Placement = Placement.SPLIT,
    val hour24: Boolean = true,
    val clockBrightness: Float = 0.85f,
    val focus: FocusState = FocusState(),
    val sleepMinutes: Int = 0,
    val sleepRemainingSeconds: Int = 0,
    val controlsVisible: Boolean = true,
    val compact: Boolean = false
) {
    val soundtrackGain: Float
        get() = if (scene == Scene.VIDEO && !soundtrackMuted) soundtrackLevel else 0f
}

/** Each action is dispatched on the UI thread. Brightness and levels are linear, 0..1. */
interface WindowActions {
    fun selectScene(scene: Scene)
    fun selectFrame(frame: FrameStyle)
    fun setBrightness(value: Float)
    fun previewPeriod(period: DayPeriod?)
    fun setSoundtrackMuted(muted: Boolean)
    fun setSoundtrackLevel(value: Float)
    fun setCoexist(enabled: Boolean)
    fun setLevel(track: Track, value: Float)
    fun toggleMute()
    fun savePreset()
    fun loadPreset()
    fun resetMix()
    fun setRadio(url: String, enabled: Boolean)
    fun showClock(visible: Boolean)
    fun showFocus(visible: Boolean)
    fun setPlacement(placement: Placement)
    fun setHour24(enabled: Boolean)
    fun setClockBrightness(value: Float)
    fun setDurations(workMinutes: Int, breakMinutes: Int)
    fun toggleFocus()
    fun resetFocus()
    fun setSleep(minutes: Int)
    fun toggleControls()
    fun toggleCompact()
}
