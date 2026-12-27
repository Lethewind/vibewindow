package dev.lethewind.vibewindow

/** Neutral by design: colour belongs to the photograph, never to the controls above it. */
internal const val PEARL = 0xFFF5F5F7.toInt()
internal const val SILVER = 0xFFB6B6BD.toInt()
/** The only warm note, for rest, sleep and notices. */
internal const val CHAMPAGNE = 0xFFEAD9C2.toInt()
internal const val OBSIDIAN = 0x0D0E12

/** The same colour at another opacity, 0..1. */
internal fun Int.fade(opacity: Float) =
    ((opacity.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24) or (this and 0xFFFFFF)
