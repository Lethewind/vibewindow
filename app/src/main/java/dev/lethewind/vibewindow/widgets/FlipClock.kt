package dev.lethewind.vibewindow.widgets

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import dev.lethewind.vibewindow.Backdrop
import dev.lethewind.vibewindow.Glass
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.fade
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Slender numerals on smoked glass. A hairline seam is all that remains of the split flap. */
internal class FlipClock(
    context: Context,
    backdrop: Backdrop? = null,
    private val currentDate: () -> LocalDate = { LocalDate.now() },
    private val currentTime: () -> LocalTime = { LocalTime.now() }
) : View(context) {
    private val number = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        textSize = 64f
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }
    private val baseline = Rect().let {
        number.getTextBounds("0", 0, 1, it)
        -it.exactCenterY()
    }
    // Bare numerals have no pane to stand on. A wide, faint shadow holds them against snow.
    private val shadow = Paint(number).apply {
        color = 0x10000000
        setShadowLayer(11f, 0f, 0f, 0x66000000)
    }
    private val period = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(14f, 0f, FACE_WIDTH - 14f, 0f,
            intArrayOf(0x00FFFFFF, 0x20FFFFFF, 0x20FFFFFF, 0x00FFFFFF), floatArrayOf(0f, .25f, .75f, 1f),
            Shader.TileMode.CLAMP)
    }
    private val housing = Glass(this, backdrop, 30, clarity = .8f)
    private val projection = Matrix()
    private val transform = FloatArray(9).apply {
        this[Matrix.MSCALE_X] = 1f
        this[Matrix.MPERSP_2] = 1f
    }
    private var numeral = PEARL
    private var glow = 1f
    private var hour24 = true
    private var level = -1f
    private var displayed = -1
    private var digits = ""
    private var previous = ""
    private var meridiem = ""
    private var dated = false
    private var date = ""
    private var turn = 1f
    private val flip = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 480L
        addUpdateListener {
            turn = it.animatedValue as Float
            invalidate()
        }
    }

    /** In the unadorned view the numerals float on their own, without a pane. */
    fun bind(use24Hour: Boolean, brightness: Float, bare: Boolean = false, showDate: Boolean = false) {
        hour24 = use24Hour
        dated = showDate
        val housed = if (bare) null else housing
        if (background !== housed) background = housed
        val bright = brightness.coerceIn(0f, 1f)
        if (bright != level) {
            level = bright
            // Dimmed numerals drift towards candlelight, which is easier on dark-adapted eyes.
            numeral = blend(PEARL, 0xFFE9B684.toInt(), 1f - bright)
            glow = (1f - (1f - bright).pow(1.6f)).coerceAtLeast(.12f)
            invalidate()
        }
        updateTime()
    }

    // Let the system wake a visible wall clock even when the host has no timer running.
    private val timeChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateTime()
    }
    private var listening = false

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible == listening) return
        listening = isVisible
        if (isVisible) {
            context.registerReceiver(timeChanges, IntentFilter(Intent.ACTION_TIME_TICK).apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_DATE_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            })
            updateTime(animate = false)
        } else {
            context.unregisterReceiver(timeChanges)
            flip.cancel()
            turn = 1f
        }
    }

    private fun updateTime(animate: Boolean = listening && isLaidOut) {
        val now = currentTime()
        val hour = if (hour24) now.hour else (now.hour + 11) % 12 + 1
        val suffix = when {
            hour24 -> ""
            now.hour < 12 -> "AM"
            else -> "PM"
        }
        val next = hour * 100 + now.minute
        val day = if (dated) currentDate().let {
            "${it.monthValue}月${it.dayOfMonth}日 周${WEEKDAYS[it.dayOfWeek.value - 1]}"
        } else ""
        if (displayed == next && suffix == meridiem && day == date) return
        val sameTime = displayed == next && suffix == meridiem
        date = day
        meridiem = suffix
        contentDescription = listOf(String.format(Locale.ROOT, "%02d:%02d", hour, now.minute), suffix, day)
            .filter { it.isNotEmpty() }.joinToString(" ")
        invalidate()
        // A new date never interrupts the turn of the numerals.
        if (sameTime) return
        flip.cancel()
        displayed = next
        previous = digits
        digits = String.format(Locale.ROOT, "%04d", next)
        turn = 1f
        if (animate && previous.isNotEmpty() && previous != digits) {
            turn = 0f
            flip.start()
        }
    }

    private fun blend(from: Int, to: Int, share: Float): Int {
        var color = 0xFF
        for (shift in intArrayOf(16, 8, 0)) {
            val a = (from shr shift) and 255
            val b = (to shr shift) and 255
            color = (color shl 8) or (a + (b - a) * share).roundToInt()
        }
        return color
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width.toFloat() / FACE_WIDTH, height.toFloat() / CLOCK_HEIGHT)
        val bare = background == null
        if (!bare) canvas.drawRect(14f, 47.6f, FACE_WIDTH - 14f, 48.4f, seam)
        canvas.translate(if (meridiem.isEmpty()) 0f else -13f, CLOCK_HEIGHT / 2f)
        for (index in digits.indices) {
            canvas.save()
            canvas.translate(116f + (index - 1.5f) * PITCH + if (index < 2) -COLON else COLON, 0f)
            if (bare) canvas.drawText(digits, index, index + 1, 0f, baseline, shadow)
            if (turn < 1f && digits[index] != previous[index]) {
                drawTurn(canvas, index)
            } else {
                drawHalf(canvas, digits, index, upper = true)
                drawHalf(canvas, digits, index, upper = false)
            }
            canvas.restore()
        }
        for (side in -1..1 step 2) {
            if (bare) {
                ink.color = 0x40000000
                canvas.drawCircle(116f, side * 9.5f + .6f, 3f, ink)
            }
            ink.color = numeral.fade(glow * .8f)
            canvas.drawCircle(116f, side * 9.5f, 1.9f, ink)
        }
        canvas.restore()
        if (meridiem.isEmpty() && date.isEmpty()) return
        canvas.save()
        canvas.scale(width.toFloat() / FACE_WIDTH, height.toFloat() / CLOCK_HEIGHT)
        period.color = numeral.fade(glow)
        if (bare) period.setShadowLayer(7f, 0f, 0f, 0xE0000000.toInt()) else period.clearShadowLayer()
        period.textSize = 12f
        // Small print needs a denser shadow than the numerals. Repeated passes deepen it over snow.
        repeat(if (bare) 3 else 1) {
            if (meridiem.isNotEmpty()) canvas.drawText(meridiem, 204f, CLOCK_HEIGHT / 2f + 22.5f, period)
            if (date.isNotEmpty()) canvas.drawText(date, FACE_WIDTH / 2f, 88f, period)
        }
        canvas.restore()
    }

    /** Without cards to hide behind, the resting halves cross-fade while the leaf turns over them. */
    private fun drawTurn(canvas: Canvas, index: Int) {
        drawHalf(canvas, digits, index, upper = true, opacity = turn)
        drawHalf(canvas, previous, index, upper = false, opacity = 1f - turn)
        val upper = turn < 0.5f
        val tilt = if (upper) turn else 1f - turn
        val angle = PI * tilt
        // Rotate about the seam at y = 0. Both free edges move toward the viewer.
        transform[Matrix.MSCALE_Y] = cos(angle).toFloat()
        transform[Matrix.MPERSP_1] = sin(angle).toFloat() / if (upper) 500f else -500f
        projection.setValues(transform)
        canvas.save()
        canvas.concat(projection)
        drawHalf(canvas, if (upper) previous else digits, index, upper, opacity = 1f - tilt)
        canvas.restore()
    }

    // Each half stops short of the seam, so a fine slit runs through the numeral itself.
    private fun drawHalf(canvas: Canvas, value: String, index: Int, upper: Boolean, opacity: Float = 1f) {
        canvas.save()
        canvas.clipRect(-20f, if (upper) -36f else SLIT, 20f, if (upper) -SLIT else 36f)
        number.color = numeral.fade(glow * opacity * if (upper) 1f else .94f)
        canvas.drawText(value, index, index + 1, 0f, baseline, number)
        canvas.restore()
    }

    private companion object {
        const val PITCH = 39f
        const val COLON = 8.5f
        const val SLIT = .5f
        const val WEEKDAYS = "一二三四五六日"
    }
}
