package dev.lethewind.vibewindow

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SpatialLaunchTest {
    @Test fun delayedTrackingPlacesOnlyOnceAndMissingTrackingExpires() = runBlocking {
        var time = 0L
        val frame: suspend () -> Long = {
            time += 16_000_000L
            time
        }
        var placements = 0
        assertTrue(awaitPortalPose(frame) { elapsed ->
            if (elapsed < 400_000_000L) error("Anchor still starting")
            if (elapsed < 1_250_000_000L) return@awaitPortalPose false
            placements++
            true
        })
        assertEquals(1, placements)
        assertTrue(time in 1_250_000_000L..1_300_000_000L)
        val start = time
        assertFalse(awaitPortalPose(frame) { false })
        assertTrue(time - start in 2_000_000_000L..2_050_000_000L)
    }

    @Test fun failedPlacementAndCloseRequireExplicitRetry() = runBlocking {
        val phases = mutableListOf<PortalTransition.Phase>()
        lateinit var transition: PortalTransition
        transition = PortalTransition { phases.add(transition.phase) }
        var attempts = 0
        val failedClose: suspend () -> Unit = {
            attempts++
            error("Simulated stage failure")
        }
        repeat(5) {
            if (transition.panelFailed()) transition.closeOrRecover(failedClose)
        }
        assertEquals(1, attempts)
        assertEquals(PortalTransition.Phase.RECOVERY, transition.phase)
        transition.exit()
        transition.exit()
        transition.closeOrRecover(failedClose)
        assertEquals(2, attempts)
        assertEquals(PortalTransition.Phase.RECOVERY, transition.phase)
        transition.exit()
        try {
            transition.closeOrRecover { throw CancellationException("Disposed") }
            fail("Stage disposal must cancel the exit effect")
        } catch (_: CancellationException) {
            assertEquals(PortalTransition.Phase.CLOSING, transition.phase)
        }
        assertEquals(listOf(PortalTransition.Phase.PANEL, PortalTransition.Phase.RECOVERY,
            PortalTransition.Phase.RECOVERY), phases)
    }

    @Test fun launcherDeclaresTransparentResizableSpatialPanel() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals("dev.lethewind.vibewindow", app.packageName)
        assertTrue(SpatialLaunchActivity::class.java.isAssignableFrom(MainActivity::class.java))
        @Suppress("DEPRECATION") // Robolectric implements the integer flags overload.
        val info = app.packageManager.getActivityInfo(
            ComponentName(app, MainActivity::class.java), PackageManager.GET_META_DATA)
        val key = "pico.spatial.windowcontainer."
        assertEquals("vibe_window", info.metaData.getString(key + "id"))
        assertEquals("1280x800", info.metaData.getString(key + "defaultsize"))
        assertEquals(0, info.metaData.getInt(key + "materialbackground", -1))
        assertEquals(2, info.metaData.getInt(key + "resizetype", -1))
    }
}
