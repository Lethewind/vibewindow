package dev.lethewind.vibewindow.controls

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.SILVER
import dev.lethewind.vibewindow.Track
import dev.lethewind.vibewindow.fade

/**
 * Where the six voices stand on a sphere around the listener, seen from behind and slightly above.
 * The far half of the horizon is the front. Overhead and underfoot are the poles.
 */
internal class SoundField(context: Context) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f,
            intArrayOf(PEARL.fade(.62f), PEARL.fade(.22f), PEARL.fade(.06f), PEARL.fade(0f)),
            floatArrayOf(0f, .24f, .58f, 1f), Shader.TileMode.CLAMP)
    }
    // Hairlines dissolve towards the lower right, like every lit edge of the glass.
    private val shell = LinearGradient(-R, -R, R, R,
        intArrayOf(PEARL.fade(.34f), PEARL.fade(.1f), PEARL.fade(.16f)), null, Shader.TileMode.CLAMP)
    private var levels = emptyMap<Track, Float>()
    private var muted = false

    init {
        // The faders announce the same positions and amounts.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(levels: Map<Track, Float>, muted: Boolean) {
        if (this.levels == levels && this.muted == muted) return
        this.levels = levels
        this.muted = muted
        invalidate()
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        val scale = minOf(this@SoundField.width / WIDTH, this@SoundField.height / HEIGHT)
        if (scale <= 0f) return@with
        save()
        translate(this@SoundField.width / 2f, this@SoundField.height / 2f)
        scale(scale, scale)
        sphere()
        text.textSize = 10f
        text.color = SILVER.fade(.75f)
        drawText("前", 0f, -RY - 7f, text)
        // Painter's order: the far voices, the listener, then the near ones.
        voice(Track.FIRE, -.62f * R, -.78f * RY, -.62f * R, -.78f * RY - 13f)
        voice(Track.WIND, -R, 0f, -R - 5f, 24f)
        voice(Track.WIND, R, 0f, null, 0f)
        listener()
        voice(Track.THUNDER, .66f * R, .75f * RY, .66f * R + 9f, .75f * RY + 25f)
        voice(Track.RAIN, 0f, -R, 0f, -R - 14f)
        voice(Track.RAIL, 0f, R, 0f, R + 23f)
        restore()
    }

    private fun level(track: Track) = if (muted) 0f else (levels[track] ?: 0f)

    private fun Canvas.sphere() {
        line.strokeWidth = .8f
        line.shader = shell
        line.color = PEARL
        drawCircle(0f, 0f, R, line)
        drawOval(-RY, -R, RY, R, line)
        line.shader = null
        line.color = PEARL.fade(.1f)
        for (share in floatArrayOf(.34f, .67f)) drawOval(-R * share, -RY * share, R * share, RY * share, line)
        // Lo-Fi comes from everywhere: it lights the whole horizon.
        val level = level(Track.LOFI)
        if (level > 0f) for (i in 3 downTo 1) {
            line.strokeWidth = 1f + i * (1.4f + 2.2f * level)
            line.color = PEARL.fade(.035f + .05f * level)
            drawOval(-R, -RY, R, RY, line)
        }
        line.strokeWidth = 1.1f
        line.color = PEARL.fade(.24f + .66f * level)
        drawOval(-R, -RY, R, RY, line)
        label(Track.LOFI, -.6f * R, RY + 14f, level)
    }

    /** Two fine rings and a point of light. The open arc faces the front. */
    private fun Canvas.listener() {
        save()
        scale(18f, 18f)
        halo.alpha = 105
        drawCircle(0f, 0f, 1f, halo)
        restore()
        line.strokeWidth = .9f
        line.color = PEARL.fade(.42f)
        drawCircle(0f, 0f, 7f, line)
        line.strokeWidth = 1.3f
        line.color = PEARL.fade(.9f)
        drawArc(-11.5f, -11.5f, 11.5f, 11.5f, -122f, 64f, false, line)
        fill.color = PEARL
        drawCircle(0f, 0f, 2.1f, fill)
    }

    private fun Canvas.voice(track: Track, x: Float, y: Float, labelX: Float?, labelY: Float) {
        val level = level(track)
        if (level > 0f) {
            save()
            translate(x, y)
            val reach = 9f + 20f * level
            scale(reach, reach)
            halo.alpha = (130 + 125 * level).toInt()
            drawCircle(0f, 0f, 1f, halo)
            restore()
            fill.color = PEARL
            drawCircle(x, y, 1.9f + 2.3f * level, fill)
        } else {
            fill.color = 0xFF17181C.toInt()
            drawCircle(x, y, 2.8f, fill)
            line.strokeWidth = .9f
            line.color = PEARL.fade(.5f)
            drawCircle(x, y, 2.8f, line)
        }
        if (labelX != null) label(track, labelX, labelY, level)
    }

    private fun Canvas.label(track: Track, x: Float, y: Float, level: Float) {
        text.textSize = 11.5f
        text.color = if (level > 0f) PEARL.fade(.92f) else SILVER.fade(.8f)
        drawText(track.title, x, y, text)
    }

    private companion object {
        const val WIDTH = 248f
        const val HEIGHT = 264f
        const val R = 94f
        const val RY = 32f
    }
}
