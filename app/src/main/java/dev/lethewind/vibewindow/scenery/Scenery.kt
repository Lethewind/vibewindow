package dev.lethewind.vibewindow.scenery

import android.graphics.Canvas

/** A full-bleed, deterministic landscape. Time is elapsed seconds, dimensions are pixels. */
fun interface Scenery {
    fun draw(canvas: Canvas, width: Int, height: Int, time: Float)
}
