package dev.lethewind.vibewindow.audio

import android.app.Application
import com.sun.management.ThreadMXBean
import dev.lethewind.vibewindow.BuildConfig
import dev.lethewind.vibewindow.Scene
import dev.lethewind.vibewindow.Track
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.model.FrameworkMethod
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.`internal`.bytecode.InstrumentationConfiguration
import org.robolectric.shadows.ShadowLog
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

// The JVM permits one class loader per native library. Both Android sandboxes
// (API 32 and 35) share the real, platform-independent bridge through their parent.
class PicoTestRunner(testClass: Class<*>) : RobolectricTestRunner(testClass) {
    override fun createClassLoaderConfig(method: FrameworkMethod): InstrumentationConfiguration =
        InstrumentationConfiguration.Builder(super.createClassLoaderConfig(method))
            .doNotAcquireClass(PicoBridge::class.java)
            .build()
}

@RunWith(PicoTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PicoBridgeTest {
    private val assets = RuntimeEnvironment.getApplication().assets
    private val mix = Mix(Track.entries.associateWith { .35f }, 1f)

    @Before fun requireHostBuild() {
        assumeTrue("Set -Dpico.hostLibrary to the Linux libpico.so", System.getProperty("pico.hostLibrary") != null)
    }

    private fun direct(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

    private fun pose(ns: Long, x: Float = 0f, z: Float = 0f, yaw: Float = 0f): ByteBuffer {
        val data = direct(PicoBridge.POSE_BYTES)
        data.putLong(ns).putFloat(x).putFloat(0f).putFloat(z)
        data.putFloat(0f).putFloat(yaw).putFloat(0f).putFloat(sqrt(1f - yaw * yaw))
        data.flip()
        return data
    }

    @Test fun selectedRouteAndNativeLifetime() {
        val renderer = checkNotNull(PicoRenderer.open(assets, 7))
        renderer.use {
            assertEquals(BuildConfig.PICO_ROUTE, it.route.name)
            assertEquals(if (it.route == PicoRoute.A) 3 else 48, it.latencyFrames)
            val message = ShadowLog.getLogsForTag("PicoAcoustics").last().msg
            assertTrue(message.contains("engine=libpico.so route=${it.route} tables=embedded_verified"))
            assertTrue(message.contains("alignment=4x480:15x128"))
            println(message)
        }
        renderer.close()
        assertThrows(IllegalStateException::class.java) { renderer.latencyFrames }
    }

    @Test fun poseQueueChecksMonotonicityAndInterpolatesInMetres() {
        PicoBridge(PicoBridge.ROUTE_A, 1, 0f).use { bridge ->
            assertTrue(bridge.pushPose(pose(1_000, x = -.4f)))
            assertFalse(bridge.pushPose(pose(1_000)))
            assertFalse(bridge.pushPose(pose(2_000, x = Float.NaN)))
            assertTrue(bridge.pushPose(pose(3_000, x = .2f, z = -.4f, yaw = .6f)))
            val result = direct(PicoBridge.POSE_BYTES)
            assertTrue(bridge.samplePose(2_000, result))
            assertEquals(2_000L, result.getLong(0))
            assertEquals(-.1f, result.getFloat(8), 1e-5f)
            assertEquals(-.2f, result.getFloat(16), 1e-5f)
            assertEquals(sqrt(.1f), result.getFloat(24), 1e-5f)
            assertThrows(IllegalArgumentException::class.java) { bridge.pushPose(ByteBuffer.allocate(36)) }
            bridge.clear()
            assertTrue(bridge.samplePose(3_000, result))
            assertEquals(0f, result.getFloat(24), 0f)
            assertEquals(1f, result.getFloat(32), 0f)
        }
    }

    @Test fun nativeEarsFollowHeadYawAndTranslationOnBothRoutes() {
        val source = direct(PicoBridge.SOURCE_BYTES).putFloat(8, -2f).putFloat(12, 1f)
        val impulse = direct(PicoBridge.MONO_BYTES).putFloat(0, 1f)
        val output = direct(PicoBridge.STEREO_BYTES)
        val half = sqrt(.5f)
        for (route in PicoRoute.entries) {
            PicoBridge(route.id, 1, 0f).use { bridge ->
                assertEquals(if (route == PicoRoute.A) 3 else 48, bridge.latencyFrames())
                fun energy(pose: ByteBuffer): Pair<Float, Float> {
                    bridge.clear()
                    assertTrue(bridge.pushPose(pose))
                    assertTrue(bridge.render(1L, source, impulse, output))
                    var left = 0f
                    var right = 0f
                    for (frame in 0 until PicoBridge.BLOCK) {
                        val l = output.getFloat(8 * frame)
                        val r = output.getFloat(8 * frame + 4)
                        left += l * l
                        right += r * r
                    }
                    return left to right
                }
                val turnLeft = energy(pose(1, yaw = half))
                val turnRight = energy(pose(1, yaw = -half))
                assertTrue(turnLeft.second > turnLeft.first)
                assertTrue(turnRight.first > turnRight.second)
                val stepLeft = energy(pose(1, x = -1f))
                val stepRight = energy(pose(1, x = 1f))
                assertTrue(stepLeft.second > stepLeft.first)
                assertTrue(stepRight.first > stepRight.second)
                assertEquals(9f, energy(pose(1, z = -1f)).first / energy(pose(1, z = 1f)).first, .001f)
            }
        }
    }

    @Test fun fourMixerBlocksMatchFifteenSequentialNativeBlocksSampleForSample() {
        assertEquals(48000, SAMPLE_RATE)
        assertEquals(480, BLOCK_FRAMES)
        val start = 9_000_000_000L
        val carry = intArrayOf(32, 64, 96, 0)
        for (route in PicoRoute.entries) {
            val voices = soundField()
            val reference = soundField()
            assertEquals(7, voices.size)
            assertEquals(6, voices.map { it.track }.distinct().size)
            val sources = direct(7 * PicoBridge.SOURCE_BYTES)
            val mono = direct(7 * PicoBridge.MONO_BYTES)
            val output = direct(PicoBridge.STEREO_BYTES)
            val expected = FloatArray(2 * 15 * PicoBridge.BLOCK)
            val actual = FloatArray(2 * 4 * BLOCK_FRAMES)
            val block = FloatArray(2 * BLOCK_FRAMES)
            checkNotNull(PicoRenderer.open(assets, voices.size, route)).use { renderer ->
                PicoBridge(route.id, 7, .2f).use { raw ->
                    for (head in listOf(pose(start), pose(start + 40_000_000, x = .1f, yaw = .4f))) {
                        assertTrue(raw.pushPose(head))
                        assertTrue(renderer.pushPose(head))
                    }
                    repeat(15) { i ->
                        val positions = sources.asFloatBuffer()
                        val input = mono.asFloatBuffer()
                        for (voice in reference) voice.writeMono(positions, input, mix[voice.track])
                        val end = start + (i + 1) * 128_000_000_000L / SAMPLE_RATE
                        assertTrue(raw.render(end, sources, mono, output))
                        output.asFloatBuffer().get(expected, i * 256, 256)
                    }
                }
                repeat(4) { i ->
                    assertTrue(renderer.render(voices, mix, block, start + i * 10_000_000L))
                    assertEquals(carry[i], renderer.remainingFrames)
                    block.copyInto(actual, i * block.size)
                }
                assertEquals(15L, renderer.nativeBlocks)
                assertTrue(actual.any { it != 0f })
                assertArrayEquals(expected, actual, 0f)
            }
            val message = ShadowLog.getLogsForTag("PicoAcoustics").last().msg
            assertTrue(message.contains("aligned=true blocks128=15 framesOut=1920 carry=0"))
            println(message)
        }
    }

    @Test fun nativeMixerPreservesDuckingAndReachesExactSilence() {
        fun mixer() = SoundscapeMixer(soundField(), checkNotNull(PicoRenderer.open(assets, 7)))
        val pcm = FloatArray(BLOCK_FRAMES * 2)
        val ref = FloatArray(pcm.size)
        val silence = Mix(emptyMap(), 0f)
        val cabin = Mix(sceneMix(Scene.CABIN), .32f)
        mixer().use { player ->
            mixer().use { other ->
                for (focus in floatArrayOf(1f, .2f, 1f)) {
                    repeat(RAMP_FRAMES / BLOCK_FRAMES + 1) {
                        player.render(pcm, cabin, focus)
                        other.render(ref, cabin)
                    }
                    for (i in pcm.indices) assertEquals(ref[i] * focus, pcm[i], 1e-6f)
                }
                player.chime()
                repeat(RAMP_FRAMES / BLOCK_FRAMES + 1) { player.render(pcm, silence) }
                assertFalse(player.ringing)
                assertArrayEquals(FloatArray(pcm.size), pcm, 0f)
            }
        }
    }

    @Test fun warmedMixerLoopAllocatesNoHeapMemory() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        assertTrue(bean.isThreadAllocatedMemorySupported)
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        assertTrue(bean.currentThreadAllocatedBytes >= 0)
        val pcm = FloatArray(BLOCK_FRAMES * 2)
        for (route in PicoRoute.entries) {
            val renderer = checkNotNull(PicoRenderer.open(assets, 7, route))
            SoundscapeMixer(soundField(), renderer).use { player ->
                // Include the first chord changes and JIT compilation in warmup.
                repeat(2400) { player.render(pcm, mix) }
                val before = bean.currentThreadAllocatedBytes
                repeat(800) { player.render(pcm, mix) }
                val allocated = bean.currentThreadAllocatedBytes - before
                println("route=$route blocks=800 frames=384000 allocatedBytes=$allocated")
                assertEquals(0L, allocated)
                assertEquals(12000L, renderer.nativeBlocks)
                assertEquals(0, renderer.remainingFrames)
            }
        }
    }
}
