package dev.lethewind.vibewindow

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.roundToInt
import kotlin.random.Random

/** The tooth of ground glass: a tile of black and white specks averaging two percent. */
internal object Grain {
    private const val SIZE = 128
    private val tile by lazy(LazyThreadSafetyMode.NONE) {
        val rng = Random(97)
        val specks = IntArray(SIZE * SIZE) {
            val alpha = (rng.nextFloat() * 9f).toInt()
            (alpha shl 24) or if (rng.nextBoolean()) 0xFFFFFF else 0
        }
        Bitmap.createBitmap(specks, SIZE, SIZE, Bitmap.Config.ARGB_8888)
    }

    /** One speck per dp or less, so that it stays a texture and never becomes a pattern. */
    fun shader(density: Float) = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
        val scale = (density * .75f).coerceAtLeast(1f)
        setLocalMatrix(Matrix().apply { setScale(scale, scale) })
    }
}

/** Obsidian smoked glass: softened scenery, warm charcoal and an edge lit only from the upper left. */
internal class Glass(
    private val view: View,
    private val backdrop: Backdrop?,
    radius: Int,
    private val clarity: Float = 1f
) : Drawable() {
    private val density = view.resources.displayMetrics.density
    private val corner = radius * density
    private val light = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Grain.shader(density) }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var opacity = 255
    private var tinted = true

    init {
        backdrop?.onChange { if (view.isShown) invalidateSelf() }
    }

    private fun prepare(seen: Boolean) {
        tinted = seen
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        // Without scenery to soften, the pane turns nearly opaque so that labels stay legible.
        val body = if (seen) .61f * clarity else .9f
        // Both gradients run at 45 degrees, whatever the proportions of the pane.
        val reach = (bounds.width() + bounds.height()) / 2f
        tint.shader = LinearGradient(left, top, left + reach, top + reach,
            intArrayOf(0x1B1D23.fade(body - .05f), OBSIDIAN.fade(body), OBSIDIAN.fade(body + .05f)),
            floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        rim.shader = LinearGradient(left, top, left + reach, top + reach,
            intArrayOf(0x8CFFFFFF.toInt(), 0x30FFFFFF, 0x08FFFFFF, 0x04FFFFFF, 0x20FFFFFF),
            floatArrayOf(0f, .18f, .42f, .8f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onBoundsChange(bounds: Rect) = prepare(tinted)

    override fun draw(canvas: Canvas) {
        val pane = bounds
        if (pane.isEmpty) return
        var x = 0f
        var y = 0f
        var node: View? = view
        while (node != null && node !is VibeWindow) {
            x += node.x
            y += node.y
            node = (node.parent as? View)?.also {
                x -= it.scrollX
                y -= it.scrollY
            }
        }
        val scenery = backdrop?.shaderAt(x, y)
        if (tinted != (scenery != null) || tint.shader == null) prepare(scenery != null)
        val l = pane.left.toFloat()
        val t = pane.top.toFloat()
        val r = pane.right.toFloat()
        val b = pane.bottom.toFloat()
        val radius = minOf(corner, (r - l) / 2, (b - t) / 2)
        if (scenery != null) {
            light.shader = scenery
            light.alpha = opacity
            canvas.drawRoundRect(l, t, r, b, radius, radius, light)
            val dim = backdrop.dim
            if (dim > 0f) {
                light.shader = null
                light.color = (dim * opacity).roundToInt() shl 24
                canvas.drawRoundRect(l, t, r, b, radius, radius, light)
            }
        }
        tint.alpha = opacity
        canvas.drawRoundRect(l, t, r, b, radius, radius, tint)
        grain.alpha = opacity
        canvas.drawRoundRect(l, t, r, b, radius, radius, grain)
        val stroke = density
        rim.strokeWidth = stroke
        rim.alpha = opacity
        canvas.drawRoundRect(l + stroke / 2, t + stroke / 2, r - stroke / 2, b - stroke / 2,
            radius - stroke / 2, radius - stroke / 2, rim)
    }

    override fun getOutline(outline: Outline) {
        val radius = minOf(corner, bounds.width() / 2f, bounds.height() / 2f)
        outline.setRoundRect(bounds, radius)
        outline.alpha = 1f
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha
        invalidateSelf()
    }

    override fun getAlpha() = opacity

    override fun setColorFilter(colorFilter: ColorFilter?) {
        light.colorFilter = colorFilter
        tint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
