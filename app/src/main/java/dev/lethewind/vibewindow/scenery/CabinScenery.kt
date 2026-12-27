package dev.lethewind.vibewindow.scenery

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** A fire on the left, snow behind the glass on the right, and nothing else moving in the room. */
internal class CabinScenery(assets: AssetManager) : Photograph(assets, "nordic_cabin") {
    private val flames: Bitmap by lazy(LazyThreadSafetyMode.NONE) {
        val sx = photo.width / WIDTH
        val sy = photo.height / HEIGHT
        Bitmap.createBitmap(photo, (LEFT * sx).roundToInt(), (TOP * sy).roundToInt(),
            (SPAN_X * sx).roundToInt(), (SPAN_Y * sy).roundToInt())
    }
    private val mesh = FloatArray((COLUMNS + 1) * (ROWS + 1) * 2)
    private val hearth by lazy(LazyThreadSafetyMode.NONE) { Light(248f, 500f, 78f, 92f, 0xFFD8A0) }
    // Stone, bench, floor and ceiling answer the fire a little later the further away they are.
    private val room by lazy(LazyThreadSafetyMode.NONE) {
        listOf(Light(330f, 585f, 240f, 130f, 0xFFB878), Light(520f, 680f, 420f, 170f, 0xFFB070),
            Light(300f, 330f, 260f, 260f, 0xFFB070), Light(640f, 540f, 300f, 170f, 0xFFB47C))
    }
    private val panes = Path().apply {
        pane(675f, 268f, 887f, 268f, 887f, 503f, 868f, 494f, 783f, 491f, 781f, 457f, 675f, 456f)
        pane(908f, 264f, 970f, 238f, 970f, 535f, 908f, 507f)
        pane(979f, 233f, 1105f, 168f, 1105f, 601f, 979f, 540f)
        pane(1119f, 153f, 1360f, 20f, 1360f, 722f, 1119f, 610f)
    }
    private val snow = Mote(0xDFE9FA)
    private val layers = listOf(Snowfall(13, 90, 1.05f, 15f, .5f, -3f), Snowfall(17, 34, 1.9f, 25f, .4f, -5f))

    private fun Path.pane(vararg points: Float) {
        moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
        close()
    }

    override fun expose(canvas: Canvas, time: Float, paint: Paint) {
        super.expose(canvas, time, paint)
        // The flames lick upwards. Every edge of the patch stays where the photograph has it.
        var i = 0
        for (row in 0..ROWS) for (column in 0..COLUMNS) {
            val u = column / COLUMNS.toFloat()
            val v = row / ROWS.toFloat()
            val free = sin(PI.toFloat() * u) * sin(PI.toFloat() * v)
            val lick = sin(v * 9f + time * 5.2f) + .6f * sin(v * 15f + u * 4f + time * 8.3f)
            mesh[i++] = LEFT + SPAN_X * u + 1.25f * free * lick
            mesh[i++] = TOP + SPAN_Y * v + 1.6f * free * sin(u * 7f + time * 4.1f)
        }
        canvas.drawBitmapMesh(flames, COLUMNS, ROWS, mesh, 0, null, 0, paint)
    }

    /** Three unrelated rhythms: a fire never repeats itself visibly. */
    private fun fire(time: Float) =
        .5f + .22f * sin(time * 1.9f) + .16f * sin(time * 4.7f + 1f) + .12f * sin(time * 8.9f + 2f)

    override fun atmosphere(canvas: Canvas, time: Float) {
        hearth.draw(canvas, .3f * fire(time))
        room.forEachIndexed { i, light -> light.draw(canvas, .08f + .34f * fire(time - .06f * (i + 1))) }
        canvas.save()
        canvas.clipPath(panes)
        layers.forEach { it.draw(canvas, snow, time) }
        canvas.restore()
    }

    private companion object {
        const val LEFT = 222f
        const val TOP = 446f
        const val SPAN_X = 50f
        const val SPAN_Y = 100f
        const val COLUMNS = 8
        const val ROWS = 16
    }
}
