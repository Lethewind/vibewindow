package dev.lethewind.vibewindow

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit

internal class WindowStore(context: Context) {
    private val prefs = context.getSharedPreferences("window", Context.MODE_PRIVATE)

    private fun SharedPreferences.level(key: String, fallback: Float) =
        getFloat(key, fallback).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: fallback

    private inline fun <reified T : Enum<T>> enum(key: String, fallback: T) =
        enumValues<T>().firstOrNull { it.name == prefs.getString(key, null) } ?: fallback

    val backdrop: Scene get() = enum("scene", Scene.TOKYO).takeUnless { it.local } ?: Scene.TOKYO

    private fun readMedia(documents: LocalDocuments): LocalMedia? {
        val raw = prefs.getString("mediaUri", null) ?: return null
        val uri = Uri.parse(raw)
        val media = LocalMedia.from(uri, prefs.getString("mediaType", null), prefs.getString("mediaTitle", null))
        if (media != null && documents.retained(uri)) return media
        prefs.edit { remove("mediaUri").remove("mediaType").remove("mediaTitle").remove("frame") }
        if (LocalMedia.validUri(uri)) documents.release(uri)
        return null
    }

    fun read(documents: LocalDocuments): WindowState {
        val media = readMedia(documents)
        val scene = media?.scene ?: backdrop
        val work = prefs.getInt("work", 25).coerceIn(1, 120)
        return WindowState(
            scene = scene,
            media = media,
            soundtrackMuted = prefs.getBoolean("soundtrackMuted", true),
            soundtrackLevel = prefs.level("soundtrackLevel", .5f),
            coexist = prefs.getBoolean("coexist", false),
            spatialAudio = prefs.getBoolean("spatialAudio", false),
            preview = DayPeriod.entries.firstOrNull { it.name == prefs.getString("preview", null) },
            frame = enum("frame", scene.defaultFrame),
            brightness = prefs.level("brightness", 1f),
            clockVisible = prefs.getBoolean("clock", true),
            focusVisible = prefs.getBoolean("focus", false),
            hour24 = prefs.getBoolean("24h", true),
            clockDate = prefs.getBoolean("clockDate", false),
            placement = enum("placement", Placement.SPLIT),
            clockBrightness = prefs.level("clockBrightness", 0.85f),
            muted = prefs.getBoolean("muted", false),
            focus = FocusState(
                workMinutes = work,
                breakMinutes = prefs.getInt("rest", 5).coerceIn(1, 60),
                remainingSeconds = work * 60,
                completed = prefs.getInt("completed", 0).coerceAtLeast(0)
            ),
            focusDay = FocusDay(
                day = prefs.getLong("focusDay", 0),
                rounds = prefs.getInt("focusDayRounds", 0).coerceAtLeast(0),
                minutes = prefs.getInt("focusDayMinutes", 0).coerceAtLeast(0)
            ),
            hasPreset = preset(scene) != null,
            controlsPinned = prefs.getBoolean("controlsPinned", false),
            focusChime = prefs.getBoolean("focusChime", true),
            customPresets = decodePresets(prefs.getString("soundPresets", null)),
            changedPresets = decodeChangedPresets(prefs.getString("changedPresets", null)),
            // A grant revoked while the app was closed never comes back by itself.
            gallery = decodeGallery(prefs.getString("gallery", null)).filter { documents.retained(it.uri) },
            rotationMinutes = prefs.getInt("rotation", 0).takeIf { it in rotationChoices } ?: 0
        )
    }

    fun write(state: WindowState) = prefs.edit {
        if (!state.scene.local) putString("scene", state.scene.name)
        // The frame override belongs to the current selection, including a restored v1.1 choice.
        val temporary = state.media?.temporary == true
        if (temporary || state.frame == state.scene.defaultFrame) remove("frame") else putString("frame", state.frame.name)
        // A FileProvider grant is scoped to the receiving task, including on later settings writes.
        val media = state.media?.takeUnless { it.temporary }
        putString("mediaUri", media?.uri?.toString())
        putString("mediaType", media?.mime)
        putString("mediaTitle", media?.title)
        putBoolean("soundtrackMuted", state.soundtrackMuted)
        putFloat("soundtrackLevel", state.soundtrackLevel)
        putBoolean("coexist", state.coexist)
        putBoolean("spatialAudio", state.spatialAudio)
        putString("preview", state.preview?.name)
        putFloat("brightness", state.brightness)
        putBoolean("muted", state.muted)
        putBoolean("clock", state.clockVisible)
        putBoolean("focus", state.focusVisible)
        putBoolean("24h", state.hour24)
        putBoolean("clockDate", state.clockDate)
        putString("placement", state.placement.name)
        putFloat("clockBrightness", state.clockBrightness)
        putInt("work", state.focus.workMinutes)
        putInt("rest", state.focus.breakMinutes)
        putInt("completed", state.focus.completed)
        putLong("focusDay", state.focusDay.day)
        putInt("focusDayRounds", state.focusDay.rounds)
        putInt("focusDayMinutes", state.focusDay.minutes)
        putBoolean("controlsPinned", state.controlsPinned)
        putBoolean("focusChime", state.focusChime)
        putString("soundPresets", encodePresets(state.customPresets))
        putString("changedPresets", encodePresets(state.changedPresets))
        putString("gallery", encodeGallery(state.gallery))
        putInt("rotation", state.rotationMinutes)
    }

    fun savePreset(scene: Scene, levels: Map<Track, Float>) = prefs.edit {
        Track.entries.forEach { putFloat("${scene.name}.${it.name}", levels.getValue(it)) }
    }

    fun preset(scene: Scene): Map<Track, Float>? {
        if (!prefs.contains("${scene.name}.${Track.RAIN.name}")) return null
        return Track.entries.associateWith { prefs.level("${scene.name}.${it.name}", 0f) }
    }
}

internal val Scene.defaultFrame: FrameStyle
    get() = when (this) {
        Scene.ALPS -> FrameStyle.TRAIN
        Scene.CABIN -> FrameStyle.WOOD
        Scene.AURORA -> FrameStyle.FROST
        else -> FrameStyle.PORTAL
    }
