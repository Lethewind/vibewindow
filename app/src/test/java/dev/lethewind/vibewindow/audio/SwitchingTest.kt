package dev.lethewind.vibewindow.audio

import android.app.Application
import com.sun.management.ThreadMXBean
import dev.lethewind.vibewindow.Scene
import dev.lethewind.vibewindow.SleepTimer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.max

/** Switching between the Kotlin and native paths, window placement and the allocation budget. */
@RunWith(PicoTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SwitchingTest {
    private val assets = RuntimeEnvironment.getApplication().assets
    private val mix = Mix(sceneMix(Scene.ALPS), 1f)
    private val pcm = FloatArray(BLOCK_FRAMES * 2)
    private var lastLeft = 0f
    private var lastRight = 0f
    private var clock = 1_000_000_000L

    /** Largest adjacent-sample step over [blocks], including the joins between blocks. */
    private fun SoundscapeMixer.step(blocks: Int, mix: Mix = this@SwitchingTest.mix): Float {
        var worst = 0f
        repeat(blocks) {
            render(pcm, mix, 1f, clock)
            clock += 10_000_000L
            for (i in pcm.indices step 2) {
                assertTrue(pcm[i].isFinite() && abs(pcm[i]) < 1f)
                worst = max(worst, max(abs(pcm[i] - lastLeft), abs(pcm[i + 1] - lastRight)))
                lastLeft = pcm[i]
                lastRight = pcm[i + 1]
            }
        }
        return worst
    }

    @Test fun enablingAndDisablingCrossfadesWithoutAStep() {
        val retired = mutableListOf<PicoRenderer>()
        SoundscapeMixer(soundField(), null) { retired.add(it) }.use { mixer ->
            mixer.step(100)
            val kotlin = mixer.step(200)
            mixer.switchTo(checkNotNull(PicoRenderer.open(assets, 7)))
            val on = mixer.step(4)
            mixer.step(100)
            val native = mixer.step(200)
            mixer.switchTo(null)
            val off = mixer.step(4)
            val steady = max(kotlin, native)
            println("steadyKotlin=$kotlin steadyNative=$native switchOn=$on switchOff=$off")
            assertTrue("switch on $on vs $steady", on <= 2 * steady)
            assertTrue("switch off $off vs $steady", off <= 2 * steady)
            assertEquals(1, retired.size)
        }
        retired.forEach { it.close() }
    }

    @Test fun theSleepFadeReachesSilenceAndRecoversWithoutAStepOnBothEngines() {
        for (native in listOf(false, true)) {
            val timer = SleepTimer()
            timer.set(15, 0)
            SoundscapeMixer(soundField(), if (native) checkNotNull(PicoRenderer.open(assets, 7)) else null).use { mixer ->
                fun run(from: Long, millis: Long): Float {
                    var worst = 0f
                    // The window publishes a gain every 50 ms, five audio blocks.
                    for (now in from until from + millis step 50L) {
                        timer.tick(now)
                        worst = max(worst, mixer.step(5, Mix(sceneMix(Scene.ALPS), timer.gain(now))))
                    }
                    return worst
                }
                run(0, 1_000)
                val steady = run(1_000, 4_000)
                // Half way down, a longer timer brings the sound back.
                val half = run(885_000, 7_500)
                timer.extend(15, 892_500)
                val back = run(892_500, 2_000)
                val deadline = 1_800_000L
                val fade = run(deadline - 15_000, 15_000)
                val last = run(deadline, 300)
                println("native=$native steady=$steady half=$half back=$back fade=$fade last=$last")
                for (step in listOf(half, back, fade, last)) assertTrue("$step vs $steady", step <= 2 * steady)
                assertTrue(timer.asleep)
                assertTrue(mixer.muted)
                assertTrue(pcm.all { it == 0f })
            }
        }
    }

    @Test fun aFailingEngineFallsBackWithoutSilenceOrAStep() {
        val renderer = checkNotNull(PicoRenderer.open(assets, 7))
        val retired = mutableListOf<PicoRenderer>()
        SoundscapeMixer(soundField(), renderer) { retired.add(it) }.use { mixer ->
            mixer.step(100)
            val steady = mixer.step(201) // odd count: the failure lands with frames carried over
            renderer.close() // the next native block throws IllegalStateException
            val fallback = mixer.step(4)
            println("steady=$steady fallback=$fallback")
            assertTrue("fallback $fallback vs $steady", fallback <= 2 * steady)
            assertTrue(pcm.any { it != 0f })
            assertEquals(1, retired.size)
        }
    }

    @Test fun windowYawTurnsTheNativeSoundField() {
        fun ears(yaw: Float): Pair<Double, Double> {
            var left = 0.0
            var right = 0.0
            val wind = Mix(mapOf(dev.lethewind.vibewindow.Track.RAIN to 1f), 1f)
            SoundscapeMixer(soundField(), checkNotNull(PicoRenderer.open(assets, 7))).use { mixer ->
                mixer.yaw = yaw
                repeat(200) {
                    mixer.render(pcm, wind, 1f, it * 10_000_000L + 1)
                    if (it >= 50) for (i in pcm.indices step 2) {
                        left += pcm[i] * pcm[i]
                        right += pcm[i + 1] * pcm[i + 1]
                    }
                }
            }
            return left to right
        }
        val turnedRight = ears((Math.PI / 2).toFloat())
        val turnedLeft = ears((-Math.PI / 2).toFloat())
        assertTrue(turnedRight.second > turnedRight.first)
        assertTrue(turnedLeft.first > turnedLeft.second)
    }

    @Test fun warmedKotlinAndNativeLoopsWithPosesAllocateNothingOnTheAudioThread() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        for (native in listOf(false, true)) {
            val renderer = if (native) checkNotNull(PicoRenderer.open(assets, 7)) else null
            SoundscapeMixer(soundField(), renderer).use { mixer ->
                repeat(2400) { mixer.render(pcm, mix) }
                val pose = java.nio.ByteBuffer.allocateDirect(PicoBridge.POSE_BYTES)
                    .order(java.nio.ByteOrder.nativeOrder()).putFloat(32, 1f)
                var time = 1L
                repeat(20) { mixer.pushPose(pose.putLong(0, time++)); mixer.render(pcm, mix) }
                val before = bean.currentThreadAllocatedBytes
                repeat(800) { mixer.pushPose(pose.putLong(0, time++)); mixer.render(pcm, mix) }
                val allocated = bean.currentThreadAllocatedBytes - before
                println("native=$native blocks=800 allocatedBytes=$allocated")
                assertEquals(0L, allocated)
            }
        }
    }
}
