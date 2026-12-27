package dev.lethewind.vibewindow

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Shader
import kotlin.math.roundToInt

/**
 * A small, softened copy of the landscape, shared by every pane of glass above it.
 * Sampling it costs a few thousand pixels, on any API level and on software canvases too.
 */
internal class Backdrop {
    private val listeners = mutableListOf<() -> Unit>()
    private val matrix = Matrix()
    private val canvas = Canvas()
    private var scratch: Bitmap? = null
    private var pixels = IntArray(0)
    private var buffer = IntArray(0)
    private var light = FloatArray(0)
    private var settled = false
    private var scaleX = 1f
    private var scaleY = 1f

    /** Null until a landscape was sampled, and while a video is playing. */
    var shader: BitmapShader? = null
        private set

    /** Black laid over the landscape by the brightness control, 0..1. */
    var dim = 0f
        set(value) {
            if (field == value) return
            field = value
            notifyPanes()
        }

    fun onChange(listener: () -> Unit) {
        listeners.add(listener)
    }

    private fun notifyPanes() = listeners.forEach { it() }

    fun clear() {
        settled = false
        if (shader == null) return
        shader = null
        notifyPanes()
    }

    /** The next sample replaces the old light at once instead of easing into it. */
    fun reset() {
        settled = false
    }

    fun capture(width: Int, height: Int, density: Int, paint: (Canvas) -> Unit) {
        if (width <= 0 || height <= 0) return
        val ratio = LONG_SIDE / maxOf(width, height)
        val w = (width * ratio).roundToInt().coerceAtLeast(2)
        val h = (height * ratio).roundToInt().coerceAtLeast(2)
        val target = scratch?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                scratch = it
                pixels = IntArray(w * h)
                buffer = IntArray(w * h)
                light = FloatArray(w * h * 3)
                settled = false
            }
        canvas.setBitmap(target)
        // Sceneries cache their layers per density. Keep the one of the window.
        canvas.density = density
        val checkpoint = canvas.save()
        canvas.scale(w.toFloat() / width, h.toFloat() / height)
        paint(canvas)
        canvas.restoreToCount(checkpoint)
        target.getPixels(pixels, 0, w, 0, 0, w, h)
        repeat(2) {
            blur(pixels, buffer, w, h)
            blur(buffer, pixels, h, w)
        }
        // Ease between samples, so that flames and snow glow through the glass without stepping.
        val mix = if (settled) .4f else 1f
        for (i in pixels.indices) {
            var color = 0xff
            for (c in 0..2) {
                val k = i * 3 + c
                val value = ((pixels[i] shr (16 - 8 * c)) and 255).toFloat()
                light[k] += (value - light[k]) * mix
                color = (color shl 8) or light[k].roundToInt().coerceIn(0, 255)
            }
            pixels[i] = color
        }
        settled = true
        scaleX = width.toFloat() / w
        scaleY = height.toFloat() / h
        shader = BitmapShader(
            Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP
        )
        notifyPanes()
    }

    /** Aligns the light with a pane whose top left corner sits at x, y in the window. */
    fun shaderAt(x: Float, y: Float): BitmapShader? = shader?.also {
        matrix.setScale(scaleX, scaleY)
        matrix.postTranslate(-x, -y)
        it.setLocalMatrix(matrix)
    }

    // One box pass over the rows, written transposed. Two calls restore the orientation.
    private fun blur(source: IntArray, target: IntArray, w: Int, h: Int) {
        val size = 2 * RADIUS + 1
        for (y in 0 until h) {
            val row = y * w
            var r = 0
            var g = 0
            var b = 0
            for (i in -RADIUS..RADIUS) {
                val p = source[row + i.coerceIn(0, w - 1)]
                r += (p shr 16) and 255
                g += (p shr 8) and 255
                b += p and 255
            }
            for (x in 0 until w) {
                target[x * h + y] = (0xff shl 24) or (r / size shl 16) or (g / size shl 8) or (b / size)
                val add = source[row + (x + RADIUS + 1).coerceAtMost(w - 1)]
                val drop = source[row + (x - RADIUS).coerceAtLeast(0)]
                r += ((add shr 16) and 255) - ((drop shr 16) and 255)
                g += ((add shr 8) and 255) - ((drop shr 8) and 255)
                b += (add and 255) - (drop and 255)
            }
        }
    }

    private companion object {
        const val LONG_SIDE = 128f
        const val RADIUS = 3
    }
}
