package dev.lethewind.vibewindow.scenery

import android.content.res.AssetManager
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.sqrt
import kotlin.random.Random

/** A machiya lane after dark, seen through a window with rain on it. */
internal class TokyoScenery(assets: AssetManager) : Photograph(assets, "tokyo_rain") {
    private val lanterns by lazy(LazyThreadSafetyMode.NONE) {
        listOf(
            Light(316f, 235f, 190f, 210f, 0xFFE2B8),
            Light(531f, 292f, 130f, 150f, 0xFFE2B8),
            // What the stones return: the near lantern, then the street lamps further up.
            Light(560f, 640f, 230f, 130f, 0xFFDCB0),
            Light(800f, 560f, 130f, 190f, 0xFFE4C4)
        )
    }
    private val rain = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val streaks = Random(20).let { rng -> FloatArray(STREAKS * 4) { rng.nextFloat() } }
    private val far = FloatArray(STREAKS / 3 * 2 * 4)
    private val near = FloatArray(STREAKS / 3 * 4)

    private inner class Bead(val x: Float, val y: Float, val radius: Float, val slide: Float) {
        // A drop is a tiny wide-angle lens: it holds the street around it upside down.
        val lens = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            // The finest drops are almost clear, or they would read as dust on the lanterns.
            alpha = if (radius > 3f) 215 else 90
            shader = BitmapShader(photo, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(WIDTH / photo.width, HEIGHT / photo.height)
                    postTranslate(-x, -y)
                    postScale(-1f / FIELD, -1f / FIELD)
                })
            }
        }
    }

    private val beads by lazy(LazyThreadSafetyMode.NONE) {
        val rng = Random(7)
        // A few large drops in clear view, the first two on their way down. The rest is fine mist.
        List(PLACES.size / 3) { i ->
            Bead(PLACES[i * 3], PLACES[i * 3 + 1], PLACES[i * 3 + 2], if (i < 2) 4f + 3f * i else 0f)
        } + List(30) { Bead(WIDTH * rng.nextFloat(), HEIGHT * rng.nextFloat(), 1.2f + 1.7f * rng.nextFloat(), 0f) }
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -1f, 0f, 1f,
            intArrayOf(0x3A000000, 0x08000000, 0x0CFFFFFF, 0x5CFFFFFF), floatArrayOf(0f, .4f, .6f, 1f),
            Shader.TileMode.CLAMP)
    }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xA8FFFFFF.toInt() }

    override fun atmosphere(canvas: Canvas, time: Float) {
        lanterns.forEachIndexed { i, light -> light.draw(canvas, .05f + .2f * swell(time, 7.5f + i % 2, i * .11f)) }
        rain(canvas, time)
        for (bead in beads) {
            canvas.save()
            canvas.translate(bead.x, (bead.y + bead.slide * time).mod(HEIGHT + 24f) - 12f)
            canvas.scale(bead.radius * .88f, bead.radius)
            canvas.drawCircle(0f, 0f, 1f, bead.lens)
            if (bead.radius > 3f) {
                canvas.drawCircle(0f, 0f, 1f, rim)
                canvas.drawCircle(-.32f, -.42f, .15f, glint)
            }
            canvas.restore()
        }
    }

    private fun rain(canvas: Canvas, time: Float) {
        for (i in 0 until STREAKS) {
            val close = i % 3 == 0
            val k = i * 4
            val length = (if (close) 34f else 15f) * (.7f + .6f * streaks[k + 2])
            val fall = (if (close) 1150f else 720f) * (.85f + .3f * streaks[k + 3])
            // The square root crowds the streaks towards the open sky above the lane.
            val side = streaks[k] * 2f - 1f
            val x = WIDTH * (.58f + .62f * side * sqrt(kotlin.math.abs(side)))
            val y = (streaks[k + 1] * 900f + fall * time).mod(HEIGHT + 120f) - 60f
            val target = if (close) near else far
            val at = if (close) i / 3 * 4 else (i - i / 3 - 1) * 4
            target[at] = x
            target[at + 1] = y
            target[at + 2] = x - length * .05f
            target[at + 3] = y + length
        }
        rain.color = 0x2EDCE6F2
        rain.strokeWidth = .7f
        canvas.drawLines(far, rain)
        rain.color = 0x28DCE6F2
        rain.strokeWidth = 1.15f
        canvas.drawLines(near, rain)
    }

    private companion object {
        const val STREAKS = 132
        const val FIELD = 105f
        val PLACES = floatArrayOf(704f, 66f, 6.4f, 1012f, 118f, 5.2f, 852f, 212f, 7.4f, 938f, 58f, 4.2f,
            1192f, 356f, 6.2f, 96f, 452f, 5.6f, 622f, 604f, 5f, 1078f, 640f, 7f, 772f, 128f, 3.6f)
    }
}
