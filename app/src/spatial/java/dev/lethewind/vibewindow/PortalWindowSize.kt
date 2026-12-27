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
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import kotlinx.coroutines.delay

internal class PortalWindowSize {
    data class Bounds(val min: DpSize, val max: DpSize)

    private val normalBounds = Bounds(DpSize(720.dp, 480.dp), DpSize(Dp.Infinity, Dp.Infinity))
    private val compactBounds = Bounds(DpSize(360.dp, 260.dp), DpSize(600.dp, 480.dp))
    // Use the manifest default only if compact mode precedes the first normal layout.
    private var lastNormal = DpSize(1280.dp, 800.dp)
    private var restoring by mutableStateOf(false)

    fun bounds(compact: Boolean): Bounds = when {
        compact -> compactBounds
        restoring -> Bounds(lastNormal, lastNormal)
        else -> normalBounds
    }

    fun enterCompact() {
        restoring = true
    }

    fun onSizeChanged(compact: Boolean, size: IntSize, density: Density) {
        if (compact) return
        with(density) {
            val min = normalBounds.min
            if (size.width < min.width.roundToPx() || size.height < min.height.roundToPx()) return
            // A resize is asynchronous. Intermediate layouts can still have the old minimum.
            if (restoring && (size.width != lastNormal.width.roundToPx() ||
                    size.height != lastNormal.height.roundToPx())) return
            lastNormal = DpSize(size.width.toDp(), size.height.toDp())
            restoring = false
        }
    }

    fun cancelRestore() {
        restoring = false
    }
}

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
