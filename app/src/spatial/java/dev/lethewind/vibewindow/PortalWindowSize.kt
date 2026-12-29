package dev.lethewind.vibewindow

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import kotlinx.coroutines.delay

internal class PortalWindowSize {
    data class Bounds(val min: DpSize, val max: DpSize)

    // The system derives the scale range of a window from these limits. An infinite one leaves it nothing
    // to divide by, so the ceiling is finite and far beyond the room the system grants.
    private val normalBounds = Bounds(DpSize(720.dp, 480.dp), DpSize(4096.dp, 4096.dp))
    private val compactBounds = Bounds(DpSize(360.dp, 260.dp), DpSize(600.dp, 480.dp))
    // Use the manifest default only if compact mode precedes the first normal layout.
    private var lastNormal = DpSize(1280.dp, 800.dp)
    private var restoring by mutableStateOf(false)

    fun bounds(compact: Boolean): Bounds = when {
        compact -> compactBounds
        restoring -> Bounds(lastNormal, lastNormal).finiteOr(normalBounds)
        else -> normalBounds
    }

    fun enterCompact() {
        restoring = true
    }

    fun onSizeChanged(compact: Boolean, size: IntSize, density: Density) {
        if (compact || !density.usable) return
        with(density) {
            val min = normalBounds.min
            if (size.width < min.width.roundToPx() || size.height < min.height.roundToPx()) return
            // A resize is asynchronous. Intermediate layouts can still have the old minimum.
            if (restoring && (size.width != lastNormal.width.roundToPx() ||
                    size.height != lastNormal.height.roundToPx())) return
            val measured = DpSize(size.width.toDp(), size.height.toDp())
            if (!Bounds(measured, measured).valid) return
            lastNormal = measured
            restoring = false
        }
    }

    fun cancelRestore() {
        restoring = false
    }
}

private val Dp.usable get() = value.isFinite() && value > 0f

// A container can be measured before its display is known, with a density of zero or NaN.
private val Density.usable get() = density.isFinite() && density > 0f && fontScale.isFinite()

/** Every limit is a positive finite number, and no minimum exceeds its maximum. */
internal val PortalWindowSize.Bounds.valid: Boolean
    get() = min.isSpecified && max.isSpecified &&
        min.width.usable && min.height.usable && max.width.usable && max.height.usable &&
        min.width <= max.width && min.height <= max.height

/** The last gate before the SDK modifier: limits that make no sense are replaced as a whole. */
internal fun PortalWindowSize.Bounds.finiteOr(fallback: PortalWindowSize.Bounds) = if (valid) this else fallback

@Composable
internal fun WindowContainerScope.portalWindowModifier(compact: Boolean): Modifier {
    val window = remember { PortalWindowSize() }
    val density = LocalDensity.current
    val bounds = window.bounds(compact)
    if (compact) {
        SideEffect { window.enterCompact() }
    } else if (bounds.min == bounds.max) {
        // A new system boundary can make a previously valid size unreachable.
        LaunchedEffect(window) {
            delay(2_000L)
            window.cancelRestore()
        }
    }

    // Fill and observe the host before the SDK's windowConstraints adds its own sizeIn.
    return Modifier.fillMaxSize()
        .onSizeChanged { window.onSizeChanged(compact, it, density) }
        .windowConstraints(
            minWidth = bounds.min.width, minHeight = bounds.min.height,
            maxWidth = bounds.max.width, maxHeight = bounds.max.height
        )
}
