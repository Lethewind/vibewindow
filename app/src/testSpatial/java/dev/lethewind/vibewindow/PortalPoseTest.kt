package dev.lethewind.vibewindow

import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import dev.lethewind.vibewindow.audio.PicoBridge
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class PortalPoseTest {
    private val origin = Vector3(2f, 1.6f, -3f)
    private val half = sqrt(.5f)
    private val left = Quat(0f, half, 0f, half)
    private val right = Quat(0f, -half, 0f, half)
    private lateinit var packet: ByteBuffer
    private val pose = PortalPose { packet = it }

    private fun direction(): Vector3 {
        val q = Quat(packet.getFloat(20), packet.getFloat(24), packet.getFloat(28), packet.getFloat(32))
        return q.rotateVector(Vector3(0f, 0f, -1f))
    }

    @Test fun leftAndRightTurnsAreHeadToAnchorWithNoSecondInversion() {
        pose.publish(10L, origin, left, origin, Quat())
        assertTrue(packet.isDirect)
        assertEquals(ByteOrder.nativeOrder(), packet.order())
        assertEquals(PicoBridge.POSE_BYTES, packet.remaining())
        assertEquals(10L, packet.getLong(0))
        assertEquals(-1f, direction().x, 1e-5f)
        val reused = packet
        pose.publish(20L, origin, right, origin, Quat())
        assertSame(reused, packet)
        assertEquals(1f, direction().x, 1e-5f)
        pose.publish(30L, origin, Quat(), origin, left)
        assertEquals(1f, direction().x, 1e-5f)
        pose.publish(40L, origin, left, origin, left)
        assertEquals(-1f, direction().z, 1e-5f)
    }

    @Test fun translationsUseTheRotatedAnchorAxesInMetres() {
        // A portal looking toward world -X has local right along world -Z.
        fun check(world: Vector3, x: Float, y: Float, z: Float) {
            pose.publish(10L, origin + world, left, origin, left)
            assertEquals(x, packet.getFloat(8), 1e-5f)
            assertEquals(y, packet.getFloat(12), 1e-5f)
            assertEquals(z, packet.getFloat(16), 1e-5f)
        }
        check(Vector3(-.4f, 0f, 0f), 0f, 0f, -.4f)
        check(Vector3(.4f, 0f, 0f), 0f, 0f, .4f)
        check(Vector3(0f, 0f, .25f), -.25f, 0f, 0f)
        check(Vector3(0f, 0f, -.25f), .25f, 0f, 0f)
        check(Vector3(0f, .1f, 0f), 0f, .1f, 0f)
        check(Vector3(0f, -.1f, 0f), 0f, -.1f, 0f)
    }

    @Test fun pitchAndRollSurviveWorldAlignmentAndExitStopsPrediction() {
        val pitch = Quat(half, 0f, 0f, half)
        pose.publish(1L, origin, left * pitch, origin, left)
        assertEquals(1f, direction().y, 1e-5f)
        val roll = Quat(0f, 0f, half, half)
        pose.publish(2L, origin, left * roll, origin, left)
        assertEquals(half, packet.getFloat(28), 1e-5f)
        val times = mutableListOf<Long>()
        PortalPose {
            times.add(it.getLong(0))
            for (i in 8..28 step 4) assertEquals(0f, it.getFloat(i), 0f)
            assertEquals(1f, it.getFloat(32), 0f)
        }.recenter(50L)
        assertEquals(listOf(49L, 50L), times)
    }
}
