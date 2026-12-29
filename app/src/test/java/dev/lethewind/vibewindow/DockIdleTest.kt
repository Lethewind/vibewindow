package dev.lethewind.vibewindow

import org.junit.Assert.*
import org.junit.Test

class DockIdleTest {
    private val dock = DockIdle(1_000)

    @Test fun restsAfterFiveUntouchedSecondsAndEveryTouchStartsOver() {
        assertFalse(dock.due(5_999))
        assertTrue(dock.due(6_000))
        dock.touch(5_999)
        assertFalse(dock.due(10_998))
        assertTrue(dock.due(10_999))
    }

    @Test fun aPanelHoldsItAndRepeatedReportsDoNotExtendTheInterval() {
        dock.hold(true, 2_000)
        assertFalse(dock.due(Long.MAX_VALUE))
        dock.hold(false, 100_000)
        dock.hold(false, 104_000)
        assertFalse(dock.due(104_999))
        assertTrue(dock.due(105_000))
    }

    @Test fun aPointerHoldsItAndMustLeaveBeforeUndoingAManualDismissal() {
        assertTrue(dock.hover(true, 2_000))
        assertFalse(dock.due(Long.MAX_VALUE))
        dock.dismissed()
        assertFalse(dock.hover(true, 2_100))
        assertFalse(dock.hover(false, 2_200))
        assertTrue(dock.hover(true, 2_300))
        dock.hover(false, 3_000)
        assertFalse(dock.due(7_999))
        assertTrue(dock.due(8_000))
    }

    @Test fun aNewHostForgetsThePreviousPanelAndPointer() {
        dock.hold(true, 2_000)
        dock.hover(true, 2_000)
        dock.restart(3_000)
        assertFalse(dock.due(7_999))
        assertTrue(dock.due(8_000))
    }

    @Test fun assistiveServicesCanStretchOrSuspendTheInterval() {
        dock.timeoutMs = 20_000
        assertFalse(dock.due(20_999))
        assertTrue(dock.due(21_000))
        dock.timeoutMs = Long.MAX_VALUE
        assertFalse(dock.due(1_000_000_000))
    }
}
