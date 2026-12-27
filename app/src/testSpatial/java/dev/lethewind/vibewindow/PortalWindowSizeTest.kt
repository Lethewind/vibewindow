package dev.lethewind.vibewindow

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PortalWindowSizeTest {
    private val density = Density(2f)
    private val window = PortalWindowSize()

    // ContentSize clamps the current window independently on each axis.
    private fun PortalWindowSize.Bounds.constrain(current: IntSize) = with(density) {
        IntSize(
            current.width.coerceIn(min.width.roundToPx(), max.width.roundToPx()),
            current.height.coerceIn(min.height.roundToPx(), max.height.roundToPx())
        )
    }

    @Test fun exitRestoresOriginalSizeThroughDelayedAndPartialMeasurements() {
        val original = IntSize(2560, 1600)
        val normal = window.bounds(false)
        window.onSizeChanged(false, original, density)
        window.enterCompact()
        val compact = window.bounds(true).constrain(original)
        assertEquals(IntSize(1200, 960), compact)
        window.onSizeChanged(true, compact, density)

        val minimum = normal.constrain(compact)
        assertEquals(IntSize(1440, 960), minimum)
        for (intermediate in listOf(compact, minimum, IntSize(2560, 960), IntSize(1440, 1600))) {
            window.onSizeChanged(false, intermediate, density)
            assertEquals(original, window.bounds(false).constrain(intermediate))
        }
        window.onSizeChanged(false, original, density)
        assertEquals(normal, window.bounds(false))
    }

    @Test fun eachTripUsesTheLatestUserResizeIncludingFractionalDpAndTheMinimum() {
        val normal = window.bounds(false)
        for (size in listOf(IntSize(2113, 1327), IntSize(1440, 960), IntSize(2700, 1700))) {
            assertEquals(size, window.bounds(false).constrain(size))
            window.onSizeChanged(false, size, density)
            window.onSizeChanged(false, IntSize.Zero, density)
            window.enterCompact()
            val small = window.bounds(true).constrain(IntSize(800, 640))
            assertEquals(IntSize(800, 640), small)
            window.onSizeChanged(true, small, density)
            assertEquals(size, window.bounds(false).constrain(small))
            window.onSizeChanged(false, size, density)
            assertEquals(normal, window.bounds(false))
        }
    }

    @Test fun reenteringCompactDuringRestoreKeepsTheOriginalTarget() {
        val original = IntSize(1980, 1230)
        window.onSizeChanged(false, original, density)
        window.enterCompact()
        window.onSizeChanged(false, IntSize(1440, 960), density)
        window.enterCompact()
        window.onSizeChanged(true, IntSize(2560, 1600), density)
        assertEquals(original, window.bounds(false).constrain(IntSize(1200, 960)))
    }

    @Test fun unavailableTargetCanBeReleasedAndReplacedByANewMeasurement() {
        val normal = window.bounds(false)
        window.enterCompact()
        assertEquals(IntSize(2560, 1600), window.bounds(false).constrain(IntSize(1200, 960)))
        window.cancelRestore()
        assertEquals(normal, window.bounds(false))
        val resized = IntSize(1800, 1200)
        window.onSizeChanged(false, resized, density)
        window.enterCompact()
        assertEquals(resized, window.bounds(false).constrain(IntSize(1200, 960)))
    }
}
