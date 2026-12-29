package dev.lethewind.vibewindow

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun assertFinite(bounds: PortalWindowSize.Bounds) {
        for (limit in listOf(bounds.min.width, bounds.min.height, bounds.max.width, bounds.max.height)) {
            assertTrue("$bounds", limit.value.isFinite() && limit.value > 0f)
        }
        assertTrue("$bounds", bounds.min.width <= bounds.max.width && bounds.min.height <= bounds.max.height)
    }

    @Test fun anUnknownDensityOrAHugeMeasurementNeverReachesTheModifier() {
        val original = IntSize(1980, 1230)
        window.onSizeChanged(false, original, density)
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.MIN_VALUE)) {
            for (size in listOf(original, IntSize.Zero, IntSize(-1, -1), IntSize(Int.MAX_VALUE, Int.MAX_VALUE))) {
                window.onSizeChanged(false, size, Density(bad))
                window.enterCompact()
                window.onSizeChanged(false, size, Density(bad))
                for (compact in listOf(true, false)) assertFinite(window.bounds(compact))
                assertEquals("density $bad, size $size", original, window.bounds(false).constrain(IntSize(1200, 960)))
                window.cancelRestore()
                assertFinite(window.bounds(false))
            }
        }
    }

    @Test fun nonFiniteReversedOrEmptyLimitsAreReplacedAsAWhole() {
        val normal = window.bounds(false)
        assertTrue(normal.valid)
        val good = DpSize(800.dp, 600.dp)
        val broken = listOf(Dp(Float.NaN), Dp.Infinity, Dp(Float.NEGATIVE_INFINITY), 0.dp, (-4).dp)
            .flatMap { listOf(DpSize(it, 600.dp), DpSize(800.dp, it)) } + DpSize.Unspecified
        for (size in broken) {
            assertEquals(normal, PortalWindowSize.Bounds(size, good).finiteOr(normal))
            assertEquals(normal, PortalWindowSize.Bounds(good, size).finiteOr(normal))
        }
        assertFalse(PortalWindowSize.Bounds(DpSize(900.dp, 600.dp), good).valid)
        val exact = PortalWindowSize.Bounds(good, good)
        assertEquals(exact, exact.finiteOr(normal))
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
