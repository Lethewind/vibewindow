package dev.lethewind.vibewindow

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import dev.lethewind.vibewindow.scenery.Scenery

internal class LandscapeView(context: Context, private val backdrop: Backdrop? = null) : View(context) {
    private var origin = 0L
    private var canvasDensity = 0
    private val sampler = object : Runnable {
        override fun run() {
            removeCallbacks(this)
            val landscape = scenery ?: return
            if (backdrop == null || width == 0 || height == 0) return
            val started = SystemClock.uptimeMillis()
            backdrop.capture(width, height, canvasDensity) {
                landscape.draw(it, width, height, elapsed)
                it.drawColor(ambientColor)
            }
            if (moving && isShown) {
                // Softened light may lag. The landscape itself must not: spend at most a twelfth of the time here.
                val cost = SystemClock.uptimeMillis() - started
                postDelayed(this, maxOf(SAMPLE_INTERVAL, cost * 12))
            }
        }
    }
    private val elapsed get() = (SystemClock.uptimeMillis() - origin) * 0.001f
    var ambientColor = 0
    var moving = false
        set(value) {
            if (value == field) return
            field = value
            if (value) {
                invalidate()
                post(sampler)
            }
        }
    var scenery: Scenery? = null
        set(value) {
            field = value
            origin = SystemClock.uptimeMillis()
            if (value == null) backdrop?.clear() else {
                backdrop?.reset()
                post(sampler)
            }
            invalidate()
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        backdrop?.reset()
        post(sampler)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(sampler)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val landscape = scenery ?: return
        canvasDensity = canvas.density
        val checkpoint = canvas.save()
        landscape.draw(canvas, width, height, elapsed)
        canvas.restoreToCount(checkpoint)
        if (moving && isShown) postInvalidateDelayed(28L)
    }

    private companion object {
        const val SAMPLE_INTERVAL = 150L
    }
}
