package dev.lethewind.vibewindow.controls

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import dev.lethewind.vibewindow.Backdrop
import dev.lethewind.vibewindow.Glass
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.WindowActions
import dev.lethewind.vibewindow.WindowState
import dev.lethewind.vibewindow.fade

class ControlDeck internal constructor(
    context: Context,
    private val actions: WindowActions,
    private val backdrop: Backdrop? = null,
    private val panelChanged: (Boolean) -> Unit = {}
) : FrameLayout(context) {
    private var state = WindowState()
    private var panel: DeckPanel? = null
    internal val hasPanel get() = panel != null
    private var opener: Button? = null
    private val scenery by lazy { ScenePanel(context, actions, backdrop, ::dismissPanel) }
    private val mixer by lazy { MixPanel(context, actions, backdrop, ::dismissPanel) }
    private val widgets by lazy { WidgetPanel(context, actions, backdrop, ::dismissPanel) }
    private val timer by lazy { SleepPanel(context, actions, backdrop, ::dismissPanel) }

    private val dock = HorizontalScrollView(context)
    private val tabs = LinearLayout(context)
    private val sleep: Button
    private val pin: Button

    init {
        // Only the painted surfaces consume touches. The rest belongs to the window below.
        dock.apply {
            background = Glass(this, backdrop, 32)
            clipToOutline = true
            elevation = dp(8).toFloat()
            isClickable = true
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            setPadding(dp(7), dp(6), dp(7), dp(6))
            addView(tabs, WRAP_CONTENT, MATCH_PARENT)
        }
        tab("场景", Glyph.SCENE) { toggle(it, scenery) }
        tab("混音", Glyph.MIX) { toggle(it, mixer) }
        tab("小组件", Glyph.WIDGETS) { toggle(it, widgets) }
        sleep = tab("睡眠", Glyph.MOON) { toggle(it, timer) }.apply {
            stateDescription = "未开启"
        }
        tabs.addView(
            View(context).apply { setBackgroundColor(PEARL.fade(.14f)) },
            LinearLayout.LayoutParams(dp(1), dp(22)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = dp(5)
                marginEnd = dp(5)
            }
        )
        tab("纯净", Glyph.CLEAR, "一键纯净") {
            dismissPanel()
            actions.toggleControls()
        }
        pin = tab("常驻", Glyph.PIN, "常驻控制栏") {
            actions.setControlsPinned(!state.controlsPinned)
        }.apply { stateDescription = "自动隐藏" }
        tab("挂窗", Glyph.COMPACT, "并排挂窗") {
            dismissPanel()
            actions.toggleCompact()
        }
        addView(dock, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
    }

    private fun tab(title: String, glyph: Glyph, description: String = title, click: (Button) -> Unit): Button {
        val tab = button(title, description, quiet = true, click = click).apply {
            textSize = 11f
            background = surface(quiet = true, radius = 26)
            setPadding(dp(3), dp(4), dp(3), dp(4))
            icon(glyph, 20, above = true)
        }
        tabs.addView(tab, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT, 1f))
        return tab
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val viewport = MeasureSpec.getSize(widthMeasureSpec)
        val available = (viewport - dp(if (viewport < dp(320)) 8 else 24)).coerceAtLeast(0)
        val compact = MeasureSpec.getSize(heightMeasureSpec) < dp(280)
        val dockHeight = maxOf(dp(if (compact) 68 else 72), dp(45) + sleep.lineHeight)
        val inset = dp(if (compact) 4 else 20)
        (dock.layoutParams as LayoutParams).apply {
            width = minOf(available, dp(480))
            height = dockHeight
            bottomMargin = inset
        }
        (panel?.layoutParams as? LayoutParams)?.apply {
            width = minOf(available, dp(panel?.preferredWidth ?: 0))
            bottomMargin = inset + dockHeight + dp(if (compact) 4 else 12)
            topMargin = inset
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun bind(state: WindowState) {
        this.state = state
        if (!state.controlsVisible) dismissPanel()
        val timed = state.hasSleepTimer
        if (sleep.isActivated != timed) {
            sleep.isActivated = timed
            if (!timed) {
                sleep.text = "睡眠"
                sleep.stateDescription = "未开启"
            }
        }
        if (timed) {
            val seconds = state.sleepRemainingSeconds
            val left = if (seconds > 60) "${(seconds + 59) / 60} 分钟" else "$seconds 秒"
            if (sleep.text.toString() != left) {
                sleep.text = left
                sleep.stateDescription = "定时中，剩余 $left"
            }
        }
        if (pin.isSelected != state.controlsPinned) {
            pin.isSelected = state.controlsPinned
            pin.stateDescription = if (state.controlsPinned) "已锁定" else "自动隐藏"
        }
        panel?.bind(state)
    }

    private fun toggle(button: Button, next: DeckPanel) {
        val same = next === panel
        dismissPanel()
        if (same) return

        panel = next
        opener = button
        button.isSelected = true
        next.bind(state)
        addView(next, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        panelChanged(true)
        next.rise(10)
        if (!isInTouchMode) next.closeButton.requestFocus()
    }

    private fun View.rise(distance: Int) {
        animate().cancel()
        alpha = 0f
        translationY = dp(distance).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(200L).setInterpolator(DecelerateInterpolator())
    }

    /** Back from the unadorned view. Leaving it is immediate, returning is soft. */
    internal fun surfaceIn() = dock.rise(14)

    fun dismissPanel(): Boolean {
        val current = panel ?: return false
        val focus = current.findFocus()
        if (focus is EditText) {
            windowInsetsController?.hide(WindowInsets.Type.ime())
            focus.clearFocus()
        }
        removeView(current)
        panel = null
        panelChanged(false)
        opener?.isSelected = false
        if (focus != null && !isInTouchMode) opener?.requestFocus()
        opener = null
        return true
    }

    // While it fades out, the dock is already gone for a finger. The tap belongs to the window.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        state.controlsVisible && super.dispatchTouchEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (panel != null) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) dismissPanel()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
