package dev.lethewind.vibewindow.widgets

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import dev.lethewind.vibewindow.Backdrop
import dev.lethewind.vibewindow.CHAMPAGNE
import dev.lethewind.vibewindow.FocusDay
import dev.lethewind.vibewindow.FocusState
import dev.lethewind.vibewindow.Glass
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.SILVER
import dev.lethewind.vibewindow.WindowActions
import dev.lethewind.vibewindow.controls.Glyph
import dev.lethewind.vibewindow.controls.LineIcon
import dev.lethewind.vibewindow.controls.hoverRing
import dev.lethewind.vibewindow.fade
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal class FocusPanel(context: Context, actions: WindowActions, backdrop: Backdrop?) : FrameLayout(context) {
    private val toggle = button("开始", 0x33F5F5F7, PEARL) { actions.toggleFocus() }
    private val reset = button("重置", 0x12F5F5F7, PEARL.fade(.8f)) { actions.resetFocus() }
    private var chime = true
    private val bell = button("", 0x12F5F5F7, PEARL) { actions.setFocusChime(!chime) }.apply {
        contentDescription = "提示音"
        showBell()
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val time = Paint(label).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        color = PEARL
        fontFeatureSettings = "tnum"
    }
    private var lastState: FocusState? = null
    private var lastDay: FocusDay? = null
    private var phase = ""
    private var remaining = ""
    private var rounds = ""
    private var today = ""
    private var sweep = 0f
    private var accent = PEARL
    private val pane = Glass(this, backdrop, 30, clarity = .8f)
    private val disc = Glass(this, backdrop, BARE_SIZE / 2, clarity = .74f)

    /** A round pane with a slender ring and the time. The buttons return with the dock. */
    var bare = false
        set(value) {
            if (field == value) return
            field = value
            background = if (value) disc else pane
            toggle.visibility = if (value) GONE else VISIBLE
            reset.visibility = toggle.visibility
            bell.visibility = toggle.visibility
            requestLayout()
            invalidate()
        }

    init {
        setWillNotDraw(false)
        background = pane
        addView(toggle)
        addView(reset)
        addView(bell)
    }

    private fun Button.showBell() {
        val icon = LineIcon(if (chime) Glyph.BELL else Glyph.BELL_OFF)
        val face = GradientDrawable().apply {
            setColor(0x12F5F5F7)
            cornerRadius = dp(24).toFloat()
        }
        val layers = LayerDrawable(arrayOf(face, icon)).apply {
            setLayerGravity(1, Gravity.CENTER)
            setLayerSize(1, dp(20), dp(20))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x47FFFFFF), layers, null)
        stateDescription = if (chime) "已开启" else "已静音"
    }

    private fun button(title: String, fill: Int, textColor: Int, action: () -> Unit) =
        Button(context, null, 0).apply {
            text = title
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(textColor)
            setPadding(0, 0, 0, 0)
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(9, 16, 1, TypedValue.COMPLEX_UNIT_SP)
            val surface = GradientDrawable().apply {
                setColor(fill)
                cornerRadius = dp(24).toFloat()
            }
            background = RippleDrawable(ColorStateList.valueOf(0x47FFFFFF), surface, null)
            foreground = hoverRing(24)
            setOnClickListener { action() }
        }

    fun bind(state: FocusState, day: FocusDay, chime: Boolean = true) {
        if (this.chime != chime) {
            this.chime = chime
            bell.showBell()
        }
        if (lastDay != day) {
            lastDay = day
            today = "今日 ${day.rounds} 轮 · ${day.minutes} 分钟"
            stateDescription = today
            invalidate()
        }
        if (lastState == state) return
        if (lastState?.running != state.running) toggle.text = if (state.running) "暂停" else "开始"
        if (lastState?.completed != state.completed) rounds = "${state.completed} 轮"
        lastState = state
        phase = if (state.resting) "休息" else "专注"
        accent = if (state.resting) CHAMPAGNE else PEARL
        val seconds = state.remainingSeconds.coerceAtLeast(0)
        remaining = String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        contentDescription = "$phase，剩余 $remaining，已完成 $rounds"
        sweep = 360f * (seconds.toFloat() / state.durationSeconds.coerceAtLeast(1)).coerceIn(0f, 1f)
        time.textSize = 44f
        val textWidth = time.measureText(remaining)
        if (textWidth > 130f) time.textSize *= 130f / textWidth
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        if (bare) return
        val gap = minOf(dp(8), measuredWidth / 24, measuredHeight / 12)
        val rowHeight = minOf(dp(56), measuredHeight / 2)
        // A narrow card keeps its two words. The widget panel has the same switch.
        val side = if (measuredWidth < dp(200)) 0 else dp(56)
        bell.measureExactly(side, if (side == 0) 0 else rowHeight)
        val space = measuredWidth - gap * 3 - if (side == 0) 0 else side + gap
        val primaryWidth = space * 55 / 100
        toggle.measureExactly(primaryWidth, rowHeight)
        reset.measureExactly(space - primaryWidth, rowHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (bare) return
        val gap = (width - toggle.measuredWidth - reset.measuredWidth - bell.measuredWidth) /
            if (bell.measuredWidth == 0) 3 else 4
        val y = height - gap - toggle.measuredHeight
        toggle.layout(gap, y, gap + toggle.measuredWidth, height - gap)
        reset.layout(toggle.right + gap, y, toggle.right + gap + reset.measuredWidth, height - gap)
        bell.layout(width - gap - bell.measuredWidth, y, width - gap, y + bell.measuredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        if (bare) {
            drawBare(canvas)
            return
        }
        val compact = toggle.top < dp(40)
        val header = if (compact) 40 else DIAL_HEIGHT
        val scale = minOf(width.toFloat() / FACE_WIDTH, toggle.top.toFloat() / header)
        canvas.save()
        canvas.translate((width - FACE_WIDTH * scale) / 2, (toggle.top - header * scale) / 2)
        canvas.scale(scale, scale)
        if (compact) drawSummary(canvas) else drawDial(canvas)
        canvas.restore()
    }

    private fun drawSummary(canvas: Canvas) {
        label.color = accent
        label.textSize = 19f
        canvas.drawText(phase, 32f, 27f, label)
        label.color = PEARL
        canvas.drawText(rounds, 200f, 27f, label)
        canvas.translate(116f, 20f)
        canvas.scale(0.75f, 0.75f)
        canvas.drawText(remaining, 0f, 16f, time)
    }

    private fun drawDial(canvas: Canvas) {
        val narrow = width < dp(200)
        drawRing(canvas, 47f, 42f, 28f)
        label.color = accent
        label.textSize = if (narrow) 18f else 14f
        canvas.drawText(phase, 47f, if (narrow) 48f else 46.5f, label)
        canvas.drawText(remaining, 154f, 46f, time)
        label.color = SILVER
        label.textSize = if (narrow) 18f else 13f
        val textWidth = label.measureText(today)
        if (textWidth > 140f) label.textSize *= 140f / textWidth
        canvas.drawText(today, 154f, 68f, label)
    }

    // A hairline orbit, then the time left as pure white light with a bead where it is passing.
    private fun drawRing(canvas: Canvas, x: Float, y: Float, radius: Float) {
        ring.strokeWidth = 1f
        ring.color = PEARL.fade(.16f)
        canvas.drawCircle(x, y, radius, ring)
        val running = lastState?.running == true
        for (halo in 3 downTo 0) {
            ring.strokeWidth = STROKE + halo * 2.2f
            ring.color = accent.fade(if (halo == 0) 1f else if (running) .075f else .04f)
            canvas.drawArc(x - radius, y - radius, x + radius, y + radius, -90f, sweep, false, ring)
        }
        if (!running) return
        val angle = (sweep - 90f) * PI.toFloat() / 180f
        val tipX = x + radius * cos(angle)
        val tipY = y + radius * sin(angle)
        ring.style = Paint.Style.FILL
        for (halo in 3 downTo 0) {
            ring.color = accent.fade(if (halo == 0) 1f else .14f)
            canvas.drawCircle(tipX, tipY, 2.3f + halo * 1.5f, ring)
        }
        ring.style = Paint.Style.STROKE
    }

    private fun drawBare(canvas: Canvas) {
        val scale = minOf(width, height) / BARE_SIZE.toFloat()
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale, scale)
        drawRing(canvas, 0f, 0f, 53f)
        val size = time.textSize
        time.textSize = size * 0.74f
        canvas.drawText(remaining, 0f, 8f, time)
        time.textSize = size
        label.color = SILVER
        label.textSize = 12f
        canvas.drawText(phase, 0f, 28f, label)
        canvas.restore()
    }

    private companion object {
        /** In dp at full size. */
        const val STROKE = 2f
    }
}
