package dev.lethewind.vibewindow.controls

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import dev.lethewind.vibewindow.Backdrop
import dev.lethewind.vibewindow.Glass
import dev.lethewind.vibewindow.PEARL
import dev.lethewind.vibewindow.SILVER
import dev.lethewind.vibewindow.WindowState
import dev.lethewind.vibewindow.fade
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The smallest side of anything a controller ray has to hit, in dp. */
internal const val TARGET = 56

internal fun View.label(title: String, size: Int = 14, color: Int = PEARL) = TextView(context).apply {
    text = title
    textSize = size.toFloat()
    setTextColor(color)
    includeFontPadding = false
    gravity = Gravity.CENTER_VERTICAL
}

internal fun TextView.icon(glyph: Glyph, size: Int, above: Boolean = false) {
    val image = LineIcon(glyph).apply { setBounds(0, 0, dp(size), dp(size)) }
    if (above) setCompoundDrawables(null, image, null, null)
    else setCompoundDrawablesRelative(image, null, null, null)
    compoundDrawablePadding = dp(if (above) 4 else 8)
}

internal fun View.button(
    title: String,
    description: String = title,
    quiet: Boolean = false,
    click: (Button) -> Unit
) = Button(context, null, 0).apply {
    text = title
    contentDescription = description
    isAllCaps = false
    textSize = 14f
    setTextColor(ink)
    includeFontPadding = false
    gravity = Gravity.CENTER
    minWidth = dp(TARGET)
    minHeight = dp(TARGET)
    setPadding(dp(10), dp(6), dp(10), dp(6))
    background = surface(quiet)
    isFocusable = true
    setOnClickListener { click(this) }
}

// Reflow whole targets at the measured font size, keeping their identities and focus.
internal class Choices(context: Context, items: Collection<View>) : ViewGroup(context) {
    private val gap = dp(6)
    private var columns = 1
    private var cellHeight = 0

    init {
        items.forEach { addView(it) }
    }

    fun show(items: Collection<View>) {
        removeAllViews()
        items.forEach { addView(it) }
    }

    private fun rowSize(index: Int) = minOf(columns, childCount - index / columns * columns)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        var widest = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            widest = maxOf(widest, child.measuredWidth)
        }
        val capacity = ((width + gap) / (widest + gap)).coerceAtLeast(1)
        val rows = (childCount + capacity - 1) / capacity
        columns = (childCount + rows - 1) / rows
        cellHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val cellWidth = (width + gap) / rowSize(i) - gap
            child.measure(MeasureSpec.makeMeasureSpec(cellWidth, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
            cellHeight = maxOf(cellHeight, child.measuredHeight)
        }
        setMeasuredDimension(width, rows * (cellHeight + gap) - gap)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val row = i / columns
            val column = i % columns
            val child = getChildAt(i)
            val x = (width + gap) * column / rowSize(i)
            val y = (cellHeight + gap) * row
            child.layout(x, y, x + child.measuredWidth, y + cellHeight)
        }
    }
}

internal class DeckSwitch(
    context: Context,
    title: String,
    changed: (Boolean) -> Unit
) : Switch(context) {
    private var syncing = false

    init {
        text = title
        contentDescription = title
        textSize = 14f
        setTextColor(ink)
        switchPadding = dp(12)
        minHeight = dp(TARGET)
        setPadding(dp(12), 0, dp(12), 0)
        background = surface()
        thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(PEARL, SILVER)
        )
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(PEARL, PEARL.fade(.5f))
        )
        setOnCheckedChangeListener { _, checked -> if (!syncing) changed(checked) }
    }

    fun bind(checked: Boolean) {
        if (isChecked == checked) return
        syncing = true
        isChecked = checked
        syncing = false
    }
}

internal class Slider(
    context: Context,
    title: String,
    position: String? = null,
    minutes: Int? = null,
    changed: (Int) -> Unit
) : ViewGroup(context) {
    private val unit = if (minutes == null) "%" else " 分钟"
    private val caption = LinearLayout(context)
    private val amount = label("", 13, SILVER)
    private val bar = SeekBar(context)
    private var stacked = false
    private var dragging = false

    init {
        caption.apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            val name = label(title)
            addView(name)
            if (position != null) {
                addView(label(position, 12, SILVER))
                minimumWidth = ceil(name.paint.measureText("Lo-Fi")).toInt() + dp(8)
            }
        }
        addView(caption)

        bar.apply {
            contentDescription = if (position == null) title else "$title 音量，$position"
            min = if (minutes == null) 0 else 1
            max = minutes ?: 100
            keyProgressIncrement = if (minutes == null) 5 else 1
            progressDrawable = faderTrack()
            maxHeight = dp(4)
            thumb = faderKnob()
            splitTrack = false
            setPadding(dp(16), 0, dp(16), 0)
            background = null
            isFocusable = true
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(seekBar: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(seekBar: SeekBar) { dragging = false }
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    showAmount(progress)
                    if (fromUser) changed(progress)
                }
            })
        }
        addView(bar)
        amount.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        amount.fontFeatureSettings = "tnum"
        amount.minWidth = ceil(amount.paint.measureText("100$unit")).toInt()
        amount.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(amount)
        showAmount(bar.progress)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        amount.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        val room = (width - amount.measuredWidth).coerceAtLeast(0)
        caption.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        val inline = room - caption.measuredWidth
        stacked = inline < dp(112)
        val barWidth = if (stacked) width else inline
        bar.measure(
            MeasureSpec.makeMeasureSpec(barWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dp(TARGET), MeasureSpec.EXACTLY)
        )
        val labels = maxOf(caption.measuredHeight, amount.measuredHeight)
        setMeasuredDimension(width, if (stacked) labels + bar.measuredHeight else maxOf(labels, bar.measuredHeight))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val labelHeight = if (stacked) height - bar.measuredHeight else height
        val nameY = (labelHeight - caption.measuredHeight) / 2
        val valueY = (labelHeight - amount.measuredHeight) / 2
        caption.layout(0, nameY, caption.measuredWidth, nameY + caption.measuredHeight)
        amount.layout(width - amount.measuredWidth, valueY, width, valueY + amount.measuredHeight)
        val x = if (stacked) 0 else caption.measuredWidth
        val y = if (stacked) labelHeight else (height - bar.measuredHeight) / 2
        bar.layout(x, y, x + bar.measuredWidth, y + bar.measuredHeight)
    }

    private fun showAmount(progress: Int) {
        val value = "$progress$unit"
        amount.text = value
        bar.stateDescription = value
    }

    fun bind(value: Int) {
        if (!dragging && bar.progress != value) bar.progress = value
    }

    fun bind(value: Float) = bind((value.coerceIn(0f, 1f) * 100).roundToInt())
}

internal abstract class DeckPanel(
    context: Context,
    title: String,
    backdrop: Backdrop?,
    close: () -> Unit
) : LinearLayout(context) {
    /** In dp. Narrow windows shrink it. */
    open val preferredWidth = 528
    protected val header = LinearLayout(context)
    private val body = LinearLayout(context)
    val closeButton = button("", "关闭面板", quiet = true) { close() }

    init {
        orientation = VERTICAL
        background = Glass(this, backdrop, 32)
        clipToOutline = true
        elevation = dp(6).toFloat()
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        accessibilityPaneTitle = title
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(24), dp(8), dp(12), dp(2))
        header.addView(label(title, 18).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAccessibilityHeading = true
            maxLines = 1
            setAutoSizeTextTypeUniformWithConfiguration(12, 18, 1, TypedValue.COMPLEX_UNIT_SP)
        }, LayoutParams(0, dp(TARGET), 1f))
        val cross = LineIcon(Glyph.CLOSE).apply { setBounds(0, 0, dp(22), dp(22)) }
        closeButton.setCompoundDrawables(null, cross, null, null)
        closeButton.setPadding(0, dp(17), 0, dp(17))
        header.addView(closeButton, dp(TARGET), dp(TARGET))
        addView(header, MATCH_PARENT, WRAP_CONTENT)

        body.orientation = VERTICAL
        body.setPadding(dp(19), 0, dp(19), dp(18))
        val scroll = ScrollView(context).apply {
            isFocusable = false
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(12))
            scrollBarSize = dp(2)
            val thumb = GradientDrawable().apply {
                cornerRadius = dp(1).toFloat()
                setColor(PEARL.fade(.3f))
            }
            verticalScrollbarThumbDrawable = InsetDrawable(thumb, 0, 0, 0, dp(9))
            addView(body, MATCH_PARENT, WRAP_CONTENT)
        }
        addView(scroll, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            marginStart = dp(5)
            marginEnd = dp(5)
        })
    }

    protected fun row(view: View, space: Int = 0) {
        body.addView(view, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(space) })
    }

    protected fun section(title: String) {
        row(label(title, 13, SILVER).apply { setPadding(0, 0, 0, dp(6)) }, 12)
    }

    protected fun choices(items: Collection<View>, space: Int = 0, title: String? = null): View {
        val buttons = Choices(context, items)
        if (title == null) {
            row(buttons, space)
            return buttons
        }
        val line = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(title, 14, SILVER).apply { setPadding(0, 0, dp(16), 0) }, WRAP_CONTENT, WRAP_CONTENT)
            addView(buttons, LayoutParams(0, WRAP_CONTENT, 1f))
        }
        row(line, space)
        return line
    }

    abstract fun bind(state: WindowState)
}
