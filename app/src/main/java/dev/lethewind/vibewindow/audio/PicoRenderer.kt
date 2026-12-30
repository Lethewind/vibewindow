package dev.lethewind.vibewindow.audio

import android.content.res.AssetManager
import android.util.Log
import dev.lethewind.vibewindow.BuildConfig
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import java.security.MessageDigest

private const val TAG = "PicoAcoustics"
private const val TABLE_SHA256 = "a66d86ff93bdd67a6f28399376390f55622e87d46d5c7868e1d204ef4789d980"

// The native linker maps this exact bank in read-only memory (pico_tables).
// Check the companion asset once per process, before starting the audio stream.
private object AcousticTables {
    private var verified = false

    @Synchronized
    fun verify(assets: AssetManager): Boolean {
        if (verified) return true
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        assets.open("tables.bin", AssetManager.ACCESS_STREAMING).use { input ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        verified = digest.digest().joinToString("") { "%02x".format(it) } == TABLE_SHA256
        return verified
    }
}

internal enum class PicoRoute(val id: Int) {
    A(PicoBridge.ROUTE_A), B(PicoBridge.ROUTE_B)
}

private fun direct(bytes: Int) = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

/** Audio-thread owner. Only pushPose can run concurrently with render. */
internal class PicoRenderer private constructor(
    count: Int,
    val route: PicoRoute,
    create: (Int, Int, Float) -> PicoBridge
) : AutoCloseable {
    private val sources = direct(count * PicoBridge.SOURCE_BYTES)
    private val input = direct(count * PicoBridge.MONO_BYTES)
    private val output = direct(PicoBridge.STEREO_BYTES)
    private val positions = sources.asFloatBuffer()
    private val planar = input.asFloatBuffer()
    private val stereo = output.asFloatBuffer().apply { limit(0) }
    private var audible = false
    private var framesOut = 0L
    var nativeBlocks = 0L
        private set
    val remainingFrames get() = stereo.remaining() / 2
    private val bridge = create(route.id, count, ROOM_WET)
    val latencyFrames get() = bridge.latencyFrames()

    fun pushPose(pose: ByteBuffer) = bridge.pushPose(pose)
    /** Turn of the whole sound field, radians, positive to the right. */
    var yaw = 0f
    /** Set by the audio loop when a block fails; logged by whoever closes the renderer. */
    var failure: Throwable? = null

    fun reportAndClose() {
        failure?.let { fallback(route, "embedded_verified", it) }
        close()
    }

    /** Joining a playing stream: the room starts silent and its send fades in. */
    fun joinMidStream() {
        bridge.setWet(0f)
        bridge.clear()
        bridge.setWet(ROOM_WET)
    }
    /** Ramp the room out while this renderer is being crossfaded away. */
    fun fadeRoom() {
        bridge.setWet(0f)
    }

    private fun turn() {
        if (yaw == 0f) return
        val c = cos(yaw)
        val s = sin(yaw)
        for (i in 0 until positions.capacity() step 4) {
            val x = positions.get(i)
            val z = positions.get(i + 2)
            positions.put(i, x * c - z * s)
            positions.put(i + 2, x * s + z * c)
        }
    }

    // Pull 4, 4, 4, 3 native blocks. Carry 32, 64, 96, 0 frames in the same
    // direct buffer. A focus ramp or chime still applies at the exact output sample.
    fun render(voices: Array<Voice>, mix: Mix, pcm: FloatArray, startNs: Long): Boolean {
        var offset = 0
        var playing = false
        while (offset < pcm.size) {
            if (!stereo.hasRemaining()) {
                positions.clear()
                planar.clear()
                audible = false
                for (voice in voices) {
                    if (voice.writeMono(positions, planar, mix[voice.track])) audible = true
                }
                turn()
                val endNs = startNs + (offset / 2 + PicoBridge.BLOCK) * 1_000_000_000L / SAMPLE_RATE
                check(bridge.render(endNs, sources, input, output))
                nativeBlocks++
                stereo.clear()
            }
            if (audible) playing = true
            val size = minOf(stereo.remaining(), pcm.size - offset)
            stereo.get(pcm, offset, size)
            offset += size
        }
        framesOut += pcm.size / 2
        return playing
    }

    override fun close() {
        bridge.close()
        val aligned = nativeBlocks * PicoBridge.BLOCK == framesOut + remainingFrames
        Log.i(TAG, "event=close engine=libpico.so route=${route.name} aligned=$aligned " +
            "blocks128=$nativeBlocks framesOut=$framesOut carry=$remainingFrames")
    }

    companion object {
        private const val ROOM_WET = 0.2f

        fun open(
            assets: AssetManager,
            count: Int,
            route: PicoRoute = PicoRoute.valueOf(BuildConfig.PICO_ROUTE),
            create: (Int, Int, Float) -> PicoBridge = ::PicoBridge
        ): PicoRenderer? {
            var tables = "failed"
            var renderer: PicoRenderer? = null
            try {
                check(AcousticTables.verify(assets))
                tables = "verified"
                renderer = PicoRenderer(count, route, create)
                Log.i(TAG, "event=open engine=libpico.so route=$route tables=embedded_verified " +
                    "sources=$count rate=$SAMPLE_RATE latencyFrames=${renderer.latencyFrames} alignment=4x480:15x128")
                return renderer
            } catch (error: IOException) {
                fallback(route, tables, error)
            } catch (error: LinkageError) {
                fallback(route, tables, error)
            } catch (error: RuntimeException) {
                fallback(route, tables, error)
            } catch (error: OutOfMemoryError) {
                // nativeCreate reports allocation failure through the Java bridge.
                fallback(route, tables, error)
            }
            renderer?.close()
            return null
        }

        fun fallback(route: PicoRoute, tables: String, error: Throwable) {
            Log.w(TAG, "event=fallback engine=kotlin route=none requested=$route tables=$tables " +
                "alignment=bypass reason=${error.javaClass.simpleName}")
        }
    }
}
