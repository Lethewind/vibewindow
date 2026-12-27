package dev.lethewind.vibewindow.scenery

import android.content.res.AssetManager
import android.graphics.Canvas
import kotlin.random.Random

/** Northern lights over a glacier lagoon. Light travels along the curtain and through the water. */
internal class AuroraScenery(assets: AssetManager) : Photograph(assets, "aurora_lake") {
    // From the foot of the curtain on the left to its far end. The phase makes the glow wander.
    private val curtain by lazy(LazyThreadSafetyMode.NONE) {
        listOf(Light(375f, 370f, 110f, 170f), Light(500f, 375f, 130f, 160f), Light(630f, 350f, 150f, 150f),
            Light(770f, 310f, 170f, 170f), Light(920f, 310f, 190f, 160f), Light(1060f, 240f, 220f, 180f),
            Light(1210f, 280f, 210f, 200f))
    }
    private val lagoon by lazy(LazyThreadSafetyMode.NONE) {
        listOf(Light(380f, 580f, 120f, 110f), Light(560f, 590f, 170f, 120f), Light(840f, 610f, 210f, 120f),
            Light(1170f, 630f, 230f, 110f))
    }
    private val star = Mote(0xEAF0FF)
    private val glints = Random(31).let { rng -> FloatArray(18 * 4) { rng.nextFloat() } }

    override fun atmosphere(canvas: Canvas, time: Float) {
        curtain.forEachIndexed { i, light -> light.draw(canvas, glow(time, i / 7f)) }
        lagoon.forEachIndexed { i, light -> light.draw(canvas, .8f * glow(time, i / 4f)) }
        for (i in STARS.indices step 2) {
            val shine = swell(time, 2.6f + i % 5 * .7f, i * .37f)
            star.draw(canvas, STARS[i], STARS[i + 1], 3.4f, 3.4f, .5f * shine * shine)
        }
        for (i in glints.indices step 4) {
            val depth = glints[i + 1]
            val shine = swell(time, 3.2f + 2f * glints[i + 2], glints[i + 3])
            val x = 330f + 930f * glints[i] + 4f * swell(time, 11f, glints[i + 2])
            star.draw(canvas, x, 502f + 150f * depth, 3f + 5f * depth, .7f + .5f * depth, .32f * shine * shine * shine)
        }
    }

    private fun glow(time: Float, along: Float) =
        .06f + .42f * swell(time, 19f, -along) * (.65f + .35f * swell(time, 7.3f, along * 2f))

    private companion object {
        /** Stars of the photograph itself, brightest first. */
        val STARS = floatArrayOf(828f, 15f, 1128f, 342f, 980f, 363f, 615f, 253f, 434f, 164f, 1210f, 196f, 421f, 99f,
            820f, 332f, 894f, 64f, 564f, 103f, 755f, 288f, 263f, 185f, 478f, 116f, 960f, 216f, 44f, 133f, 1002f, 125f,
            738f, 138f, 373f, 241f, 147f, 388f)
    }
}
