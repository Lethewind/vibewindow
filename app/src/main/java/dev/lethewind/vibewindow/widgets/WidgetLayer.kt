package dev.lethewind.vibewindow.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.widget.FrameLayout
import dev.lethewind.vibewindow.Backdrop
import dev.lethewind.vibewindow.Placement
import dev.lethewind.vibewindow.WindowActions
import dev.lethewind.vibewindow.WindowState
import kotlin.math.roundToInt

internal const val FACE_WIDTH = 232
internal const val CLOCK_HEIGHT = 96
internal const val DIAL_HEIGHT = 80
internal const val BARE_SIZE = 128

internal fun View.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

internal fun View.measureExactly(w: Int, h: Int) {
    measure(
        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
    )
}

class WidgetLayer internal constructor(
    context: Context,
    actions: WindowActions,
    backdrop: Backdrop? = null
) : FrameLayout(context) {
    private val clock = FlipClock(context, backdrop)
    private val focus = FocusPanel(context, actions, backdrop)
    private var placement = Placement.SPLIT
    private val glow = Paint().apply {
        shader = RadialGradient(
            0.5f, 0f, 1f, intArrayOf(0x70FFF1DD, 0x2CF5F5F7, 0x00F5F5F7),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP
        )
        alpha = 0
    }
    private val pulse = ValueAnimator.ofInt(0, 255, 0).apply {
        duration = 1400L
        addUpdateListener {
            glow.alpha = it.animatedValue as Int
            invalidate()
        }
    }

    init {
        setWillNotDraw(false)
        addView(clock)
        addView(focus)
        clock.visibility = GONE
        focus.visibility = GONE
    }

    fun bind(state: WindowState) {
        if (placement != state.placement) {
            placement = state.placement
            requestLayout()
        }
        if (state.clockVisible) clock.bind(state.hour24, state.clockBrightness,
            bare = !state.controlsVisible, showDate = state.clockDate)
        if (state.focusVisible) focus.bind(state.focus, state.focusDay, state.focusChime)
        focus.bare = !state.controlsVisible
        clock.visibility = if (state.clockVisible) VISIBLE else GONE
        focus.visibility = if (state.focusVisible) VISIBLE else GONE
    }

    fun flash() {
        pulse.cancel()
        pulse.start()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) {
            pulse.cancel()
            glow.alpha = 0
        }
    }

    override fun onDraw(canvas: Canvas) {
        val safeHeight = height - dp(98)
        if (glow.alpha == 0 || safeHeight <= 0) return
        canvas.save()
        canvas.scale(width.toFloat(), safeHeight.toFloat())
        canvas.drawRect(0f, 0f, 1f, 1f, glow)
        canvas.restore()
    }

    private val bothVisible: Boolean
        get() = clock.visibility == VISIBLE && focus.visibility == VISIBLE
    private val stacked: Boolean
        get() = bothVisible && placement != Placement.SPLIT

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(0, widthMeasureSpec), getDefaultSize(0, heightMeasureSpec))
        val availableWidth = (measuredWidth - 2 * dp(36)).coerceAtLeast(0)
        val availableHeight = (measuredHeight - dp(36) - dp(98)).coerceAtLeast(0)
        val split = bothVisible && placement == Placement.SPLIT
        val column = if (split) ((availableWidth - dp(12)) / 2).coerceAtLeast(0) else availableWidth
        val room = (availableHeight - if (stacked) dp(12) else 0).coerceAtLeast(0)

        // At full size the two faces are 232 x (96 + 144) dp. In a short window
        // keep enough width for the buttons and compress the faces vertically.
        val widthLimit = if (stacked) room.coerceIn(dp(144), dp(FACE_WIDTH)) else dp(FACE_WIDTH)
        val panelWidth = minOf(column, widthLimit)
        val clockRoom = if (stacked) room * CLOCK_HEIGHT / FACE_WIDTH else room
        val clockHeight = minOf(clockRoom, panelWidth * CLOCK_HEIGHT / FACE_WIDTH)
        val focusRoom = if (stacked) room - clockHeight else room
        val focusHeight = minOf(focusRoom, panelWidth * DIAL_HEIGHT / FACE_WIDTH + dp(64))
        if (clock.visibility == VISIBLE) clock.measureExactly(panelWidth, clockHeight)
        if (focus.visibility != VISIBLE) return
        if (focus.bare) {
            val size = minOf(dp(BARE_SIZE), focusRoom, column)
            focus.measureExactly(size, size)
        } else {
            focus.measureExactly(panelWidth, focusHeight)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val inset = dp(36)
        if (clock.visibility == VISIBLE) {
            val x = if (placement == Placement.RIGHT) width - inset - clock.measuredWidth else inset
            clock.layout(x, inset, x + clock.measuredWidth, inset + clock.measuredHeight)
        }
        if (focus.visibility == VISIBLE) {
            val x = if (placement == Placement.LEFT) inset else width - inset - focus.measuredWidth
            val y = if (stacked) clock.bottom + dp(12) else inset
            focus.layout(x, y, x + focus.measuredWidth, y + focus.measuredHeight)
        }
    }
}
