package dev.lethewind.vibewindow.scenery

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.lang.ref.SoftReference
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Decoded once and shared while a window hands over to the mixed stage. Any thread. */
private object Darkroom {
    private class Print(val name: String, bitmap: Bitmap) : SoftReference<Bitmap>(bitmap)
    @Volatile private var held: Print? = null

    fun held(file: String): Bitmap? = held?.takeIf { it.name == file }?.get()

    fun develop(assets: AssetManager, file: String): Bitmap {
        held(file)?.let { return it }
        val options = BitmapFactory.Options().apply { inScaled = false }
        val photo = assets.open("scenery/$file.webp").use { BitmapFactory.decodeStream(it, null, options) }
        return checkNotNull(photo) { "Unreadable photograph $file" }.also {
            // Small windows minify the picture. Without mipmaps its fine grain would crawl.
            it.setHasMipMap(true)
            held = Print(file, it)
        }
    }
}

/**
 * One photograph, cropped to the window from its centre. Weather and light are placed on the
 * picture's own 1344 x 756 grid, so they stay attached to it at any size and proportion.
 */
internal abstract class Photograph(private val assets: AssetManager, private val file: String) : Scenery {
    @Volatile private var plate: Bitmap? = Darkroom.held(file)
    protected val photo: Bitmap by lazy(LazyThreadSafetyMode.NONE) { plate ?: Darkroom.develop(assets, file) }

    val developed get() = plate != null

    /** Decodes ahead of the first draw, away from the UI thread. */
    fun develop() {
        if (plate == null) plate = Darkroom.develop(assets, file)
    }

    private val area = RectF(0f, 0f, WIDTH, HEIGHT)
    private val print = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    /** Slightly above one where the picture itself moves and must not uncover its edges. */
    protected open val overscan = 1.002f

    final override fun draw(canvas: Canvas, width: Int, height: Int, time: Float) {
        if (width <= 0 || height <= 0) return
        val checkpoint = canvas.save()
        val cover = max(width / WIDTH, height / HEIGHT) * overscan
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(cover, cover)
        canvas.translate(-WIDTH / 2f, -HEIGHT / 2f)
        expose(canvas, time, print)
        atmosphere(canvas, time)
        canvas.restoreToCount(checkpoint)
    }

    protected open fun expose(canvas: Canvas, time: Float, paint: Paint) =
        canvas.drawBitmap(photo, null, area, paint)

    protected abstract fun atmosphere(canvas: Canvas, time: Float)

    /**
     * More light on a part of the scene. It adds the photograph to itself through a soft mask, so
     * wood, stone and water brighten by what they reflect and black stays black.
     */
    protected inner class Light(x: Float, y: Float, rx: Float, ry: Float, tint: Int = 0xFFFFFF) {
        private val reach = RectF(x - rx, y - ry, x + rx, y + ry)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
            val surface = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            surface.setLocalMatrix(Matrix().apply { setScale(WIDTH / photo.width, HEIGHT / photo.height) })
            val falloff = floatArrayOf(1f, .8f, .5f, .22f, .06f, 0f)
            val mask = RadialGradient(0f, 0f, 1f,
                IntArray(falloff.size) { ((falloff[it] * 255).toInt() shl 24) or tint }, null, Shader.TileMode.CLAMP)
            mask.setLocalMatrix(Matrix().apply {
                setScale(rx, ry)
                postTranslate(x, y)
            })
            shader = ComposeShader(surface, mask, PorterDuff.Mode.MULTIPLY)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
        }

        fun draw(canvas: Canvas, strength: Float) {
            paint.alpha = (strength * 255).toInt().coerceIn(0, 255)
            if (paint.alpha > 0) canvas.drawRect(reach, paint)
        }
    }

    companion object {
        const val WIDTH = 1344f
        const val HEIGHT = 756f

        /** A slow swell between 0 and 1. */
        fun swell(time: Float, period: Float, phase: Float = 0f) =
            .5f + .5f * sin((time / period + phase) * 2f * PI.toFloat())
    }
}

/** A round, defocused point of light. Shared by snow, stars and glints. */
internal class Mote(color: Int) {
    private val sprite = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also {
        val half = SIZE / 2f
        val rgb = color and 0xFFFFFF
        Canvas(it).drawCircle(half, half, half, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(half, half, half,
                intArrayOf(rgb or (0xFF shl 24), rgb or (0xC8 shl 24), rgb or (0x46 shl 24), rgb),
                floatArrayOf(0f, .34f, .68f, 1f), Shader.TileMode.CLAMP)
        })
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val spot = RectF()

    fun draw(canvas: Canvas, x: Float, y: Float, rx: Float, ry: Float, opacity: Float) {
        paint.alpha = (opacity * 255).toInt().coerceIn(0, 255)
        if (paint.alpha == 0) return
        spot.set(x - rx, y - ry, x + rx, y + ry)
        canvas.drawBitmap(sprite, null, spot, paint)
    }

    private companion object {
        const val SIZE = 48
    }
}

/** One depth of falling snow. Nearer layers are larger, softer, fainter and faster. */
internal class Snowfall(
    seed: Int,
    count: Int,
    private val size: Float,
    private val speed: Float,
    private val opacity: Float,
    private val wind: Float
) {
    private val flakes = Random(seed).let { rng -> FloatArray(count * 4) { rng.nextFloat() } }

    fun draw(canvas: Canvas, mote: Mote, time: Float) {
        for (i in flakes.indices step 4) {
            val own = .75f + .5f * flakes[i + 2]
            val radius = size * own
            val spanX = Photograph.WIDTH + 80f
            val spanY = Photograph.HEIGHT + 40f
            val drift = 9f * sin(time * .5f * own + flakes[i + 3] * 6.28f)
            val x = (flakes[i] * spanX + wind * own * time + drift).mod(spanX) - 40f
            val y = (flakes[i + 1] * spanY + speed * own * time).mod(spanY) - 20f
            mote.draw(canvas, x, y, radius, radius, opacity * (.6f + .4f * flakes[i + 3]))
        }
    }
}
