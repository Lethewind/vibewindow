package dev.lethewind.vibewindow.controls

import android.R.attr
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import androidx.core.graphics.PathParser
import dev.lethewind.vibewindow.CHAMPAGNE
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.fade
import kotlin.math.roundToInt

internal fun View.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

private val disabled = intArrayOf(-attr.state_enabled)
private val pressed = intArrayOf(attr.state_pressed)
private val hovered = intArrayOf(attr.state_hovered)
private val selectedHovered = intArrayOf(attr.state_selected, attr.state_hovered)
private val focused = intArrayOf(attr.state_focused)
private val selected = intArrayOf(attr.state_selected)
private val normal = intArrayOf()

internal val ink = ColorStateList(
    arrayOf(disabled, selected, normal),
    intArrayOf(PEARL.fade(.36f), PEARL, PEARL.fade(.8f))
)

/** Surfaces are told apart by how much light they hold. Only keyboard focus draws an outline. */
private fun View.states(radius: Int, rest: Float, chosen: Float) = StateListDrawable().apply {
    fun face(light: Float, outline: Float = 0f) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(PEARL.fade(light))
        if (outline > 0f) setStroke(dp(2), PEARL.fade(outline))
    }
    addState(pressed, face(chosen + .1f))
    addState(focused, face(chosen, .7f))
    // A headset ray hovers before it pinches. Lift the target under it.
    addState(selectedHovered, face(chosen + .06f))
    addState(selected, face(chosen))
    addState(hovered, face(rest + .08f))
    addState(normal, face(rest))
}

internal fun View.surface(quiet: Boolean = false, radius: Int = 22): Drawable =
    states(radius, rest = if (quiet) 0f else .055f, chosen = .2f)

/** An overlay for targets which bring their own background. */
internal fun View.hoverRing(radius: Int): Drawable = states(radius, rest = 0f, chosen = .1f)

/** A slender groove holding white light, and a small round knob whose halo appears while it is held. */
internal fun View.faderTrack(): Drawable {
    fun capsule(vararg colors: Int) = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors).apply {
        cornerRadius = dp(2).toFloat()
    }
    val groove = capsule(PEARL.fade(.13f), PEARL.fade(.13f))
    val lit = ClipDrawable(capsule(PEARL.fade(.62f), PEARL), Gravity.START, ClipDrawable.HORIZONTAL)
    return LayerDrawable(arrayOf(groove, lit)).apply {
        setId(0, android.R.id.background)
        setId(1, android.R.id.progress)
    }
}

internal fun View.faderKnob(): Drawable {
    fun disc(size: Int, fill: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setSize(dp(size), dp(size))
    }
    fun knob(halo: Float) =
        LayerDrawable(arrayOf(disc(28, PEARL.fade(halo)), disc(16, 0x40000000), disc(14, PEARL))).apply {
            setLayerInset(1, dp(6), dp(6), dp(6), dp(6))
            setLayerInset(2, dp(7), dp(7), dp(7), dp(7))
        }
    return StateListDrawable().apply {
        addState(pressed, knob(.3f))
        addState(focused, knob(.3f))
        addState(hovered, knob(.18f))
        addState(normal, knob(0f))
    }
}

// All strokes share a 24 × 24 coordinate system. The second stroke is a quieter detail.
internal enum class Glyph(lines: String, light: String = "") {
    SCENE("M2 18L9 8 15 16 18 12 22 18Z", "M17 4a2.5 2.5 0 1 0 .01 0"),
    MIX("M5 3V7M5 12V21M12 3V13M12 18V21M19 3V5M19 10V21M2.5 9.5H7.5M16.5 7.5H21.5", "M9.5 15.5H14.5"),
    WIDGETS("M3 4H12V12H3ZM16 4H21V12H16ZM3 16H8V21H3Z", "M12 16H21V21H12Z"),
    MOON("M19.5 15.2A8.7 8.7 0 0 1 9 3.5A9 9 0 1 0 19.5 15.2Z", "M17 3V9M14 6H20"),
    COMPACT("M3 5H21V19H3ZM14 5V19", "M6 12H11M9 10L11 12 9 14"),
    CLEAR("M3 9V5Q3 3 5 3H9M15 3H19Q21 3 21 5V9M21 15V19Q21 21 19 21H15M9 21H5Q3 21 3 19V15",
        "M12 8Q12 12 16 12Q12 12 12 16Q12 12 8 12Q12 12 12 8Z"),
    CLOSE("M6 6L18 18M18 6L6 18"),
    CITY("M2 20H22M4 20V10H9V20M9 14H15V20M15 20V6H20V20M4 5L5 3M10 8L11 6", "M17.5 10V11M17.5 15V16"),
    PEAKS("M1 19L10 4 19 19ZM6 11L9 12 11 10 14 11M14 10L17 7 23 19H19", "M2 22H22"),
    CABIN("M2 12L12 4 22 12M5 10V20H19V10M15 6V3H18V8", "M10 20V13H14V20"),
    SKY("M2 9C8 16 14 2 22 5M2 13C11 20 15 6 22 9M3 18C10 23 15 13 21 14", "M7 2V6M5 4H9"),
    VIDEO("M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3Z", "M10 8L16 12 10 16Z"),
    PHOTO("M3 5H21V19H3ZM3 16L9 10 14 15 17 12 21 16", "M16 7.5a1.5 1.5 0 1 0 .01 0"),
    PORTAL("M4 9V7Q4 4 7 4H9M15 4H17Q20 4 20 7V9M20 15V17Q20 20 17 20H15M9 20H7Q4 20 4 17V15"),
    WALNUT("M3 3H21V21H3ZM7 7H17V17H7Z", "M3 3L7 7M21 3L17 7M21 21L17 17M3 21L7 17"),
    PORTHOLE("M9 3H15Q21 3 21 9V15Q21 21 15 21H9Q3 21 3 15V9Q3 3 9 3Z",
        "M10 7H14Q17 7 17 10V14Q17 17 14 17H10Q7 17 7 14V10Q7 7 10 7Z"),
    FROSTED("M7 3H17Q21 3 21 7V17Q21 21 17 21H7Q3 21 3 17V7Q3 3 7 3Z", "M7 12L12 7M8 17L17 8M13 17L17 13"),
    PIN("M9 3H15L14.2 10L17.5 13.5H6.5L9.8 10Z", "M12 13.5V21"),
    BELL("M5.5 17H18.5L17 14.5V10.5A5 5 0 0 0 7 10.5V14.5ZM12 3V5.5", "M10 20A2.2 2.2 0 0 0 14 20"),
    BELL_OFF("M5.5 17H18.5L17 14.5V10.5A5 5 0 0 0 7 10.5V14.5ZM12 3V5.5", "M4 4L20 20.5"),
    MUTE("M3 9H7L12 5V19L7 15H3ZM16 10L21 15M21 10L16 15");

    val outline: Path = PathParser.createPathFromPathData(lines)
    val accent: Path? = if (light.isEmpty()) null else PathParser.createPathFromPathData(light)
}

internal class LineIcon(private val glyph: Glyph) : Drawable() {
    private var iconAlpha = 255
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val save = canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f)
        paint.color = if (attr.state_activated in state) CHAMPAGNE else ink.getColorForState(state, PEARL)
        val strength = paint.alpha * iconAlpha / 255
        paint.alpha = strength
        canvas.drawPath(glyph.outline, paint)
        glyph.accent?.let {
            paint.alpha = strength * 3 / 5
            canvas.drawPath(it, paint)
        }
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        iconAlpha = alpha
        invalidateSelf()
    }

    override fun getAlpha() = iconAlpha

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
