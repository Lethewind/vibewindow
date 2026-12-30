package dev.lethewind.vibewindow

import org.json.JSONArray
import org.json.JSONObject

/** Six faders with the view and time of day they belong to. A null scene keeps the current view. */
data class SoundPreset(
    val id: String,
    val name: String,
    val scene: Scene?,
    val period: DayPeriod?,
    val levels: Map<Track, Float>,
    val builtIn: Boolean = false
)

private fun builtIn(id: String, name: String, scene: Scene, period: DayPeriod, vararg levels: Pair<Track, Float>) =
    SoundPreset(id, name, scene, period, Track.entries.associateWith { 0f } + levels, builtIn = true)

internal val builtInPresets = listOf(
    builtIn("rain-focus", "雨夜专注", Scene.TOKYO, DayPeriod.NIGHT,
        Track.RAIN to .86f, Track.THUNDER to .16f, Track.WIND to .14f, Track.LOFI to .42f),
    builtIn("aurora-calm", "极光冥想", Scene.AURORA, DayPeriod.NIGHT,
        Track.WIND to .46f, Track.LOFI to .68f),
    builtIn("forest-nap", "林间午休", Scene.CABIN, DayPeriod.DAY,
        Track.RAIN to .20f, Track.FIRE to .46f, Track.WIND to .36f, Track.LOFI to .12f)
)

internal const val MAX_PRESETS = 24

/** Null when nothing readable is left. */
internal fun presetName(raw: String): String? =
    raw.filterNot { it.isISOControl() }.trim().take(16).trim().ifEmpty { null }

internal fun encodePresets(presets: List<SoundPreset>): String = JSONArray().apply {
    for (preset in presets) put(JSONObject().apply {
        put("id", preset.id)
        put("name", preset.name)
        put("scene", preset.scene?.name)
        put("period", preset.period?.name)
        put("levels", JSONObject().apply {
            Track.entries.forEach { put(it.name, (preset.levels[it] ?: 0f).toDouble()) }
        })
    })
}.toString()

internal fun decodePresets(raw: String?): List<SoundPreset> =
    readPresets(raw).filter { saved -> builtInPresets.none { it.id == saved.id } }.take(MAX_PRESETS)

/** Only the view, the period and the faders of a built-in preset can change. Its name cannot. */
internal fun decodeChangedPresets(raw: String?): List<SoundPreset> = readPresets(raw).mapNotNull { saved ->
    builtInPresets.firstOrNull { it.id == saved.id }?.let { saved.copy(name = it.name, builtIn = true) }
}

/** One damaged entry never costs the others. */
private fun readPresets(raw: String?): List<SoundPreset> = decodeEach(raw) decode@{ item ->
    val levels = item.getJSONObject("levels")
    val scene = item.optString("scene")
    SoundPreset(
        id = item.getString("id").ifEmpty { return@decode null },
        name = presetName(item.getString("name")) ?: return@decode null,
        scene = Scene.entries.firstOrNull { it.name == scene && !it.local },
        period = DayPeriod.entries.firstOrNull { it.name == item.optString("period") },
        levels = Track.entries.associateWith { track ->
            levels.optDouble(track.name, 0.0).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        }
    )
}.distinctBy { it.id }

internal inline fun <T : Any> decodeEach(raw: String?, read: (JSONObject) -> T?): List<T> {
    val items = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        runCatching { read(items.getJSONObject(index)) }.getOrNull()
    }
}
