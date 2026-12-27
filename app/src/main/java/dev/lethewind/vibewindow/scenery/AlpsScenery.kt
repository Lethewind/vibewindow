package dev.lethewind.vibewindow.scenery

import android.content.res.AssetManager
import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/** The Matterhorn at blue hour from beside the railway. The snowbank leans past the far range. */
internal class AlpsScenery(assets: AssetManager) : Photograph(assets, "alps_train") {
    override val overscan = 1.025f
    private val mesh = FloatArray((COLUMNS + 1) * (ROWS + 1) * 2)
    private val chalets by lazy(LazyThreadSafetyMode.NONE) {
        listOf(Light(1040f, 550f, 60f, 26f, 0xFFD9A8), Light(1130f, 645f, 42f, 24f, 0xFFD9A8),
            Light(672f, 518f, 90f, 30f, 0xFFD9A8))
    }
    private val snow = Mote(0xF4F6FF)
    private val layers = listOf(
        Snowfall(3, 46, 1.2f, 17f, .5f, 5f),
        Snowfall(5, 24, 2.3f, 30f, .42f, 9f),
        Snowfall(8, 6, 7.5f, 58f, .13f, 17f)
    )

    override fun expose(canvas: Canvas, time: Float, paint: Paint) {
        val sway = SWAY * sin(time * 2f * PI.toFloat() / PERIOD)
        var i = 0
        for (row in 0..ROWS) for (column in 0..COLUMNS) {
            val x = WIDTH * column / COLUMNS
            val y = HEIGHT * row / ROWS
            mesh[i++] = x + sway * nearness(x, y)
            mesh[i++] = y
        }
        canvas.drawBitmapMesh(photo, COLUMNS, ROWS, mesh, 0, null, 0, paint)
    }

    // The bank slopes down from the left. Trees fill the lower right corner.
    private fun nearness(x: Float, y: Float): Float {
        val t = max((y - 420f - .3f * x) / 220f, (y - 540f) / 220f).coerceIn(0f, 1f)
        return .08f + .92f * t * t * (3f - 2f * t)
    }

    override fun atmosphere(canvas: Canvas, time: Float) {
        chalets.forEachIndexed { i, light -> light.draw(canvas, .12f + .22f * swell(time, 9f, i * .3f)) }
        layers.forEach { it.draw(canvas, snow, time) }
    }

    companion object {
        /** Seconds for one breath of the parallax, and its reach on the picture's grid. */
        const val PERIOD = 56f
        const val SWAY = 9f
        private const val COLUMNS = 32
        private const val ROWS = 24
    }
}
