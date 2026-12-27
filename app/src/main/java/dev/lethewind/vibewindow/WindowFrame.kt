package dev.lethewind.vibewindow

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.View
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.random.Random

/**
 * Four slender window frames, lit from the upper left and measured in dp. Re-recorded only on a
 * style or size change, or when frosted glass takes new light.
 */
internal class WindowFrame(context: Context, private val backdrop: Backdrop? = null) : View(context) {
    private val unit = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val bounds = RectF()
    private val path = Path()
    private val grain = List(GRAIN_ROWS) { Path() }
    private val flat = Matrix()
    var compact = false
        set(value) {
            if (field == value) return
            field = value
            updateProfile()
            requestLayout()
            invalidate()
        }

    var style = FrameStyle.PORTAL
        set(value) {
            if (field == value) return
            field = value
            updateProfile()
            requestLayout()
            invalidate()
        }

    init {
        backdrop?.onChange { if (!compact && style == FrameStyle.FROST) invalidate() }
        updateProfile()
    }

    val radius: Float get() = unit * if (compact) 16f else when (style) {
        FrameStyle.PORTAL -> 28f
        FrameStyle.WOOD -> 10f
        FrameStyle.TRAIN -> 60f
        FrameStyle.FROST -> 34f
    }

    private val rim: Float get() = if (compact) 2f else when (style) {
        FrameStyle.PORTAL -> 0f
        FrameStyle.WOOD -> 16f
        FrameStyle.TRAIN -> 12f
        FrameStyle.FROST -> 14f
    }

    /** Scenery ends halfway beneath an opaque rim, so no light can fringe its outer edge. */
    val aperture: Float get() = if (compact) 0f else when (style) {
        FrameStyle.WOOD, FrameStyle.TRAIN -> rim * unit * .5f
        else -> 0f
    }
    val apertureRadius: Float get() = (radius - aperture).coerceAtLeast(0f)

    /** Width of the frame itself. Everything further inside is the view. */
    val rimWidth: Float get() = rim * unit

    // The dock brings its own margin. Keep at least 8 dp of it clear of the bevel.
    val contentInset: Int get() = ((rim - 8f) * unit).toInt().coerceAtLeast(0)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val length = maxOf(w, h).toFloat()
        val rng = Random(1187)
        // Straight, quarter-sawn fibres. At this width a knot would only look like a stain.
        grain.forEachIndexed { row, fibre ->
            fibre.rewind()
            val base = (row + rng.nextFloat() * .8f) / GRAIN_ROWS
            val phase = rng.nextFloat() * 6f
            val step = 24f * unit
            var x = -step
            while (x < length + step) {
                val y = base + .022f * sin(x / (190f * unit) + phase) + .008f * sin(x / (47f * unit) + row)
                if (fibre.isEmpty) fibre.moveTo(x, y) else fibre.lineTo(x, y)
                x += step
            }
        }
    }

    private fun updateProfile() {
        // A static frame is one textured quad per frame of animation. Frost changes too often.
        val layer = if (!compact && style == FrameStyle.FROST) LAYER_TYPE_NONE else LAYER_TYPE_HARDWARE
        if (layerType != layer) setLayerType(layer, null)
        parent?.let { (it as? View)?.invalidateOutline() }
    }

    private fun fill(color: Long, shader: Shader? = null): Paint {
        paint.style = Paint.Style.FILL
        paint.color = if (shader == null) color.toInt() else 0xff000000.toInt()
        paint.shader = shader
        return paint
    }

    private fun gradient(x: Float, y: Float, x2: Float, y2: Float, stops: FloatArray?, vararg colors: Long) =
        LinearGradient(x, y, x2, y2, IntArray(colors.size) { colors[it].toInt() }, stops, Shader.TileMode.CLAMP)

    /** Light grazing an edge at exactly 45 degrees, whatever the proportions of the window. */
    private fun glint(stops: FloatArray, vararg colors: Long): Shader {
        val reach = (width + height) / 2f
        return gradient(0f, 0f, reach, reach, stops, *colors)
    }

    private fun Canvas.ring(edge: Float, thickness: Float, color: Long, finish: Shader? = null, drop: Float = 0f) {
        val inset = (edge + thickness / 2f) * unit
        bounds.set(inset, inset, this@WindowFrame.width - inset, this@WindowFrame.height - inset)
        bounds.offset(0f, drop * unit)
        val corner = (this@WindowFrame.radius - inset).coerceAtLeast(0f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = thickness * unit
        paint.color = if (finish == null) color.toInt() else 0xff000000.toInt()
        paint.shader = finish
        drawRoundRect(bounds, corner, corner, paint)
    }

    // The path of the opening at a given depth, or of the ring between two depths.
    private fun outline(edge: Float, inner: Float? = null) {
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        for (inset in listOfNotNull(edge, inner)) {
            val d = inset * unit
            val r = (radius - d).coerceAtLeast(0f)
            path.addRoundRect(d, d, width - d, height - d, r, r, Path.Direction.CW)
        }
    }

    // Many faint strokes, each a little wider, add up to a smooth falloff towards the view.
    private fun Canvas.falloff(edge: Float, depth: Float, strength: Float, rgb: Long = 0x050507, drop: Float = .14f) {
        val checkpoint = save()
        outline(edge)
        clipPath(path)
        val steps = 24
        val alpha = (255 * (1f - (1f - strength).pow(1f / steps))).roundToLong().coerceIn(1, 255)
        for (i in 0 until steps) {
            val t = (i + 1f) / steps
            // Extend outwards too: the falling shadow must not lift off the lower edge.
            ring(edge - depth, depth + depth * t * t, (alpha shl 24) or rgb, drop = depth * drop)
        }
        restoreToCount(checkpoint)
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        if (this@WindowFrame.width == 0 || this@WindowFrame.height == 0) return@with
        if (compact) {
            falloff(0f, 5f, .12f)
            ring(0f, 2f, 0xb5141416)
            ring(0f, .7f, 0, glint(floatArrayOf(0f, .45f, 1f), 0x62ffffff, 0x12ffffff, 0x38ffffff))
        } else when (style) {
            FrameStyle.PORTAL -> portal()
            FrameStyle.WOOD -> walnut()
            FrameStyle.TRAIN -> titanium()
            FrameStyle.FROST -> frost()
        }
        paint.shader = null
    }

    /** No frame at all: the room ends, and one hairline catches the light. */
    private fun Canvas.portal() {
        falloff(0f, 9f, .16f)
        ring(0f, 3f, 0, glint(floatArrayOf(0f, .22f, .5f, .85f, 1f),
            0x24ffffff, 0x0affffff, 0x00ffffff, 0x04ffffff, 0x14ffffff))
        ring(0f, 1f, 0, glint(floatArrayOf(0f, .2f, .5f, .82f, 1f),
            0xb0ffffff, 0x48ffffff, 0x12ffffff, 0x1effffff, 0x62ffffff))
    }

    /** Black walnut, oiled and matt: a flat face, a fine chamfer, then the shadow it casts. */
    private fun Canvas.walnut() {
        val w = this@WindowFrame.width.toFloat()
        val h = this@WindowFrame.height.toFloat()
        val t = 16f * unit
        falloff(16f, 15f, .56f)
        // Antialiased mitres are translucent. Back them, or the scenery glints through the joints.
        ring(0f, 16f, 0xff1c130e)
        // Local y runs from the wall side to the glass. Each board faces the light differently.
        repeat(4) { edge ->
            val checkpoint = save()
            if (edge == 1 || edge == 2) translate(w, 0f)
            if (edge == 2 || edge == 3) translate(0f, h)
            rotate(90f * edge)
            val length = if (edge % 2 == 0) w else h
            path.rewind()
            path.moveTo(0f, 0f)
            path.lineTo(length, 0f)
            path.lineTo(length - t, t)
            path.lineTo(t, t)
            path.close()
            clipPath(path)
            val face = when (edge) {
                0 -> gradient(0f, 0f, 0f, t, PROFILE, 0xff4a3629, 0xff3b2a20, 0xff33241b, 0xff1a110c, 0xff120b08)
                2 -> gradient(0f, 0f, 0f, t, PROFILE, 0xff2a1d15, 0xff35251b, 0xff3a291e, 0xff6b4f3b, 0xff493427)
                1 -> gradient(0f, 0f, 0f, t, PROFILE, 0xff2e2018, 0xff32231a, 0xff30221a, 0xff543d2e, 0xff33241a)
                else -> gradient(0f, 0f, 0f, t, PROFILE, 0xff45332a, 0xff38281e, 0xff31231a, 0xff20160f, 0xff150e0a)
            }
            drawRect(0f, 0f, length, t, fill(0, face))
            clipRect(0f, 0f, length, t * CHAMFER)
            fibres(t * CHAMFER)
            // Light pools slowly along the boards rather than sitting on them evenly.
            drawRect(0f, 0f, length, t, fill(0, gradient(0f, 0f, length, 0f, floatArrayOf(0f, .24f, .6f, 1f),
                0x24000000, 0x12ffe2c4, 0x1c000000, 0x00000000)))
            restoreToCount(checkpoint)
        }
        ring(0f, .7f, 0, glint(floatArrayOf(0f, .4f, 1f), 0x70ffe6cc, 0x1affe6cc, 0x10ffe6cc))
        ring(15.3f, .7f, 0xe0080504)
    }

    // Paths are stored with the row in 0..1. A canvas scale would thin the strokes.
    private fun Canvas.fibres(depth: Float) {
        flat.setScale(1f, depth)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        grain.forEachIndexed { i, fibre ->
            fibre.transform(flat, path)
            val dark = i % 4 != 1
            paint.strokeWidth = unit * (.25f + .1f * (i * 7 % 5))
            paint.color = ((if (dark) 40 + 14 * (i * 5 % 4) else 20) shl 24) or if (dark) 0x0c0705 else 0xc99f7c
            drawPath(path, paint)
        }
    }

    /** A machined porthole: satin titanium, one fine groove and a polished chamfer. */
    private fun Canvas.titanium() {
        val w = this@WindowFrame.width.toFloat()
        val h = this@WindowFrame.height.toFloat()
        falloff(12f, 13f, .46f)
        // The sweep of a brushed ring, brightest where it faces the light and faintly opposite.
        val near = (1.5f * PI.toFloat() - atan2(w, h)) / (2f * PI.toFloat())
        val far = near - .5f
        fun sweep(low: Long, mid: Long, high: Long, echo: Long) = SweepGradient(w / 2f, h / 2f,
            longArrayOf(mid, echo, low, mid, high, mid, low, mid).map { it.toInt() }.toIntArray(),
            floatArrayOf(0f, far, .25f, near - .09f, near, near + .09f, near + .2f, 1f))
        ring(0f, 12f, 0, sweep(0xff202226, 0xff33363b, 0xff6d7178, 0xff4a4d53))
        ring(0f, .8f, 0, glint(floatArrayOf(0f, .35f, .7f, 1f), 0xc8ffffff, 0x38ffffff, 0x18ffffff, 0x58ffffff))
        ring(.8f, 2.2f, 0, glint(floatArrayOf(0f, .5f, 1f), 0x1effffff, 0x00ffffff, 0x2a000000))
        ring(6.6f, .6f, 0x8c050608)
        ring(7.2f, .5f, 0, glint(floatArrayOf(0f, .5f, 1f), 0x14ffffff, 0x1cffffff, 0x52ffffff))
        ring(9f, 2f, 0, sweep(0xff141519, 0xff24262a, 0xff17181b, 0xff9a9ea6))
        ring(11f, 1f, 0xff060709)
    }

    /** A wide margin of the same pane, ground matt. It glows with whatever lies behind it. */
    private fun Canvas.frost() {
        val w = this@WindowFrame.width.toFloat()
        val h = this@WindowFrame.height.toFloat()
        falloff(14f, 10f, .09f, 0xffffff, drop = 0f)
        val slab = save()
        outline(-1f, 14f)
        clipPath(path)
        val light = backdrop?.shaderAt(0f, 0f)
        if (light != null) {
            paint.isFilterBitmap = true
            drawRect(0f, 0f, w, h, fill(0, light))
        } else {
            drawRect(0f, 0f, w, h, fill(0xff5d666e))
        }
        drawRect(0f, 0f, w, h, fill(0, glint(floatArrayOf(0f, .3f, .7f, 1f),
            0x42ffffff, 0x20ffffff, 0x14ffffff, 0x2affffff)))
        drawRect(0f, 0f, w, h, fill(0, Grain.shader(unit)).apply { alpha = 200 })
        restoreToCount(slab)
        ring(0f, 1f, 0, glint(floatArrayOf(0f, .3f, .7f, 1f), 0xc0ffffff, 0x4cffffff, 0x24ffffff, 0x70ffffff))
        ring(13.2f, .8f, 0, glint(floatArrayOf(0f, .5f, 1f), 0x28ffffff, 0x34ffffff, 0x90ffffff))
    }

    private companion object {
        const val GRAIN_ROWS = 22
        const val CHAMFER = .8f
        val PROFILE = floatArrayOf(0f, .12f, .79f, .82f, 1f)
    }
}
