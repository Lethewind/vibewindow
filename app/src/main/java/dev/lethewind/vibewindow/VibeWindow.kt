package dev.lethewind.vibewindow

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import dev.lethewind.vibewindow.audio.Soundscape
import dev.lethewind.vibewindow.audio.SpatialSoundscape
import dev.lethewind.vibewindow.audio.sceneMix
import dev.lethewind.vibewindow.controls.ControlDeck
import dev.lethewind.vibewindow.controls.hoverRing
import dev.lethewind.vibewindow.scenery.AlpsScenery
import dev.lethewind.vibewindow.scenery.AuroraScenery
import dev.lethewind.vibewindow.scenery.CabinScenery
import dev.lethewind.vibewindow.scenery.Photograph
import dev.lethewind.vibewindow.scenery.Scenery
import dev.lethewind.vibewindow.scenery.TokyoScenery
import dev.lethewind.vibewindow.widgets.WidgetLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal class VibeWindow(
    context: Context,
    private val stage: StageAction? = null,
    private val session: WindowSession = WindowSession(context.applicationContext, ::sceneMix),
    private val soundFactory: (Context, (Float) -> Unit) -> Soundscape = ::SpatialSoundscape
) : FrameLayout(context), WindowSession.Host {
    private val backdrop = Backdrop()
    private val landscape = LandscapeView(context, backdrop)
    private val light = View(context)
    private val frame = WindowFrame(context, backdrop)
    private val softwareClip = Path()
    private val opening = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val inset = frame.aperture.toInt()
            outline.setRoundRect(inset, inset, view.width - inset, view.height - inset, frame.apertureRadius)
        }
    }
    private val overlay = FrameLayout(context)
    private val dimmer = View(context).apply { setBackgroundColor(Color.BLACK) }
    private val widgets = WidgetLayer(context, session, backdrop)
    private val deck = ControlDeck(context, session, backdrop, session::holdControls)
    /** What a resting dock leaves behind: a short line of light above a generous target. */
    private val handle = View(context).apply {
        val line = GradientDrawable().apply {
            cornerRadius = dp(3).toFloat()
            setColor(PEARL.fade(.55f))
            setStroke(dp(1), Color.BLACK.fade(.18f))
        }
        background = InsetDrawable(line, dp(56), dp(38), dp(56), dp(12))
        contentDescription = "唤醒控制栏"
        isVisible = false
        setOnClickListener { session.toggleControls() }
    }
    private val shade = View(context).apply {
        setBackgroundColor(Color.BLACK)
        isVisible = false
        contentDescription = "轻触唤醒"
        setOnClickListener { session.setSleep(0) }
    }
    private val stageButton = stage?.let { action ->
        TextView(context).apply {
            text = action.title
            textSize = 14f
            setTextColor(PEARL)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = Glass(this, backdrop, 24)
            foreground = hoverRing(24)
            isFocusable = true
            // It fades with the dock. A tap in that moment asks for the controls, not for the stage.
            setOnClickListener { if (session.state.controlsVisible) action.perform() else session.toggleControls() }
        }
    }
    private var videoPane: VideoPane? = null
    private var photoJob: Job? = null
    private var sceneryJob: Job? = null
    /** What covers the video until its first frame. */
    private var cover: Scenery? = null
    private var rendered: WindowState? = null
    private var active = false
    private val bindings = WindowBindings(this, stage?.owner, ::activate, session::importMedia, ::handleBack, ::handleEscape)
    private var heldKey: KeyPress? = null
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            session.tick()
            val fading = session.changingLight || session.gain in 0.000001f..0.999999f
            postDelayed(this, if (fading) 50L else 250L)
        }
    }

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, frame.radius)
            }
        }
        landscape.outlineProvider = opening
        landscape.clipToOutline = true
        addView(landscape)
        addView(light)
        addView(frame)
        addView(dimmer)
        addView(overlay)
        overlay.addView(widgets)
        stageButton?.let { overlay.addView(it, LayoutParams(dp(120), dp(56), Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = dp(28) }) }
        overlay.addView(deck)
        overlay.addView(handle, LayoutParams(dp(160), dp(56), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        addView(shade)
        setOnClickListener {
            val locked = session.state.controlsPinned && session.state.controlsVisible
            if (!deck.dismissPanel() && !locked) session.toggleControls()
        }
        render()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inset = frame.contentInset
        (overlay.layoutParams as LayoutParams).setMargins(inset, inset, inset, inset)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (canvas.isHardwareAccelerated) {
            super.dispatchDraw(canvas)
            return
        }
        // Software canvases have no RenderNode to apply clipToOutline.
        softwareClip.rewind()
        softwareClip.addRoundRect(0f, 0f, width.toFloat(), height.toFloat(), frame.radius, frame.radius,
            Path.Direction.CW)
        val checkpoint = canvas.save()
        canvas.clipPath(softwareClip)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val inset = frame.aperture.toInt().toFloat()
        if (canvas.isHardwareAccelerated || inset == 0f || (child !== landscape && child !== videoPane)) {
            return super.drawChild(canvas, child, drawingTime)
        }
        softwareClip.rewind()
        softwareClip.addRoundRect(inset, inset, width - inset, height - inset, frame.apertureRadius,
            frame.apertureRadius, Path.Direction.CW)
        val checkpoint = canvas.save()
        canvas.clipPath(softwareClip)
        return super.drawChild(canvas, child, drawingTime).also { canvas.restoreToCount(checkpoint) }
    }

    // The frame decides how much of the scenery shows. It calls this whenever its profile changes.
    override fun invalidateOutline() {
        super.invalidateOutline()
        landscape.invalidateOutline()
        videoPane?.invalidateOutline()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Release the previous host's launcher before registering the same session key.
        session.attach(this)
        bindings.bind()
    }

    override fun onDetachedFromWindow() {
        deactivate()
        super.onDetachedFromWindow()
    }

    override fun deactivate() {
        session.detach(this)
        bindings.unbind()
    }

    private fun activate(visible: Boolean) {
        if (active == visible) return
        active = visible
        if (visible) {
            val access = context.getSystemService(AccessibilityManager::class.java)
            session.controlsTimeout(when {
                access == null -> DockIdle.TIMEOUT_MS
                // A dock that leaves by itself would take the screen reader's place with it.
                access.isTouchExplorationEnabled -> Long.MAX_VALUE
                else -> access.getRecommendedTimeoutMillis(DockIdle.TIMEOUT_MS.toInt(),
                    AccessibilityManager.FLAG_CONTENT_CONTROLS).toLong()
            })
            session.touchControls()
            session.tick()
            render()
            session.playback.resume(soundFactory)
            post(tick)
        } else {
            heldKey = null
            removeCallbacks(tick)
            keepScreenOn = false
            landscape.moving = false
            videoPane?.bind(null)
            cancelPhoto()
            session.playback.pause()
        }
    }

    private fun handleBack(): Boolean {
        when {
            session.asleep -> session.setSleep(0)
            !session.state.controlsVisible -> session.toggleControls()
            deck.dismissPanel() -> Unit
            else -> return false
        }
        return true
    }

    // A pointer can open the panel without moving keyboard focus into the deck.
    private fun handleEscape(event: KeyEvent): Boolean =
        event.keyCode == KeyEvent.KEYCODE_ESCAPE && active && !session.asleep &&
            deck.hasPanel && deck.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        session.touchControls()
        return super.dispatchTouchEvent(event)
    }

    // A headset ray rests somewhere on the window all the time. Only the lower edge counts.
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val inside = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT && event.y >= height - dp(WAKE_EDGE)
        if (active) session.hoverControls(inside)
        return super.dispatchHoverEvent(event)
    }

    private fun View.show(visible: Boolean, gently: Boolean) {
        animate().cancel()
        if (visible || !gently) {
            isVisible = visible
            alpha = 1f
        } else {
            animate().alpha(0f).setDuration(240L).withEndAction {
                isVisible = false
                alpha = 1f
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        session.touchControls()
        if (handleEscape(event)) return true
        val handles = event.keyCode == KeyEvent.KEYCODE_MENU || session.asleep ||
            (!session.state.controlsVisible && event.keyCode in revealKeys)
        if (!handles && heldKey?.code != event.keyCode) return super.dispatchKeyEvent(event)
        val key = KeyPress(event.keyCode, event.downTime, session.asleep)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) heldKey = key
        if (event.action == KeyEvent.ACTION_UP && heldKey?.code == event.keyCode) {
            val matched = heldKey == key
            heldKey = null
            if (handles && matched && !event.isCanceled) {
                if (session.asleep) session.setSleep(0) else session.toggleControls()
            }
        }
        return true
    }

    override fun pickMedia(scene: Scene) {
        if (!bindings.pick(scene)) notifyUser("设备上没有可用的文件选择器")
    }

    override fun notifyUser(message: String) =
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    override fun intervalFinished() {
        widgets.flash()
        session.playback.chime()
    }

    override fun render() {
        val state = session.state
        val awake = active && !session.asleep
        val previous = rendered
        val replacingPhoto = state.scene == Scene.PHOTO && previous?.media != state.media
        if (previous?.scene != state.scene || replacingPhoto) {
            cancelPhoto()
            display(state.scene)
        }
        val color = session.ambience.overlayColor
        if (landscape.ambientColor != color) {
            landscape.ambientColor = color
            light.setBackgroundColor(color)
        }
        if (previous != state) {
            frame.style = state.frame
            frame.compact = state.compact
            dimmer.alpha = 0.92f * (1f - state.brightness)
            backdrop.dim = dimmer.alpha
            if (!state.controlsVisible) deck.dismissPanel()
            if (previous?.controlsVisible != state.controlsVisible) {
                // Put away by hand it leaves at once. By itself it fades.
                deck.show(state.controlsVisible, gently = state.controlsResting)
                stageButton?.show(state.controlsVisible, gently = state.controlsResting)
                if (previous != null && state.controlsVisible) deck.surfaceIn()
            }
            handle.isVisible = state.controlsResting && !state.controlsVisible
            deck.bind(state)
            widgets.isVisible = !state.compact
            widgets.bind(state)
            contentDescription = when {
                state.compact -> "退出并排挂窗"
                state.controlsVisible && state.controlsPinned -> "控制栏已常驻"
                state.controlsVisible -> "隐藏控制栏"
                else -> "显示控制栏"
            }
            rendered = state
        }

        shade.isVisible = session.gain < 1f
        shade.alpha = 1f - session.gain
        shade.isClickable = session.asleep
        shade.isFocusable = session.asleep
        keepScreenOn = awake
        landscape.moving = awake && state.scene != Scene.VIDEO
        if (!awake) {
            cancelPhoto()
        } else if (state.scene == Scene.PHOTO && photoJob == null) {
            loadPhoto(requireNotNull(state.media).uri, turned = replacingPhoto)
        }
        videoPane?.bind(if (awake) session.video else null)
    }

    private fun cancelPhoto() {
        photoJob?.cancel()
        photoJob = null
    }

    private fun loadPhoto(uri: Uri, turned: Boolean) {
        // Waking or resuming keeps the picture that is still on the wall, provided its file is still there.
        // Turning to a file always reads it, even when the gallery comes round to the same one.
        val shown = !turned && (landscape.scenery as? LocalPhoto)?.uri == uri
        photoJob = CoroutineScope(Dispatchers.Main).launch {
            if (shown) {
                if (!session.documents.readable(uri)) session.mediaFailed(uri)
                return@launch
            }
            val photo = session.documents.photo(uri)
            if (photo == null) session.mediaFailed(uri) else {
                sceneryJob?.cancel()
                landscape.scenery = photo
            }
        }
    }

    /** The previous view stays up while the next photograph is decoded on a worker thread. */
    private fun show(next: Photograph) {
        sceneryJob = CoroutineScope(Dispatchers.Main.immediate).launch {
            if (!next.developed) {
                try {
                    withContext(session.documents.io) { next.develop() }
                } catch (_: OutOfMemoryError) {
                    if (landscape.scenery != null) return@launch
                }
            }
            if (videoPane == null || landscape.isVisible) landscape.scenery = next
            if (videoPane != null) cover = next
        }
    }

    private fun display(scene: Scene) {
        sceneryJob?.cancel()
        if (scene != Scene.VIDEO) {
            // Unbinding uncovers the landscape again, so the old cover bridges the next decode.
            videoPane?.let {
                it.bind(null)
                removeView(it)
            }
            videoPane = null
        }
        cover = null
        // The last photograph stays up until the next one is decoded.
        if (!scene.local || landscape.scenery == null || (landscape.scenery is LocalPhoto && scene != Scene.PHOTO)) {
            show(when (session.backdrop) {
                Scene.TOKYO -> TokyoScenery(context.assets)
                Scene.ALPS -> AlpsScenery(context.assets)
                Scene.CABIN -> CabinScenery(context.assets)
                Scene.AURORA -> AuroraScenery(context.assets)
                Scene.VIDEO, Scene.PHOTO -> error("Local media needs a built-in backdrop")
            })
        }
        landscape.isVisible = true
        if (scene == Scene.VIDEO) {
            // Cover the texture with the last scenery until the first decoded frame arrives.
            if (sceneryJob?.isActive != true) cover = landscape.scenery
            videoPane = VideoPane(context, session.playback.video) { ready ->
                landscape.isVisible = !ready
                // Stop sampling the cover for glass while the video is visible.
                if (ready) {
                    landscape.scenery = null
                } else if (landscape.scenery == null) {
                    landscape.scenery = cover
                }
            }.also {
                it.outlineProvider = opening
                it.clipToOutline = true
                addView(it, 0)
            }
        }
    }

    private data class KeyPress(val code: Int, val downTime: Long, val asleep: Boolean)

    private companion object {
        const val WAKE_EDGE = 96
        val revealKeys = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE)
    }
}
