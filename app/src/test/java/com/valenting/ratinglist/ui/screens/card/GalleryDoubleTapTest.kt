package com.valenting.ratinglist.ui.screens.card

import org.junit.Assert.*
import org.junit.Test

class GalleryDoubleTapTest {
    private fun tracker() = GalleryDoubleTap(40, 300, 500, 48f)

    @Test fun successiveDoubleTapsToggleIndependently() {
        val taps = tracker()
        assertFalse(taps.tap(0, 20, 100f, 100f))
        assertTrue(taps.tap(100, 120, 110f, 100f))
        assertFalse(taps.tap(200, 220, 100f, 100f))
        assertTrue(taps.tap(300, 320, 100f, 100f))
    }

    @Test fun dragOrPinchBreaksTapSequence() {
        val taps = tracker()
        assertFalse(taps.tap(0, 20, 100f, 100f))
        taps.cancel()
        assertFalse(taps.tap(100, 120, 100f, 100f))
        assertTrue(taps.tap(200, 220, 100f, 100f))
    }

    @Test fun longHoldCannotBeEitherTap() {
        val taps = tracker()
        assertFalse(taps.tap(0, 500, 100f, 100f))
        assertFalse(taps.tap(600, 620, 100f, 100f))
        assertFalse(taps.tap(700, 1200, 100f, 100f))
        assertFalse(taps.tap(1300, 1320, 100f, 100f))
        assertTrue(taps.tap(1400, 1420, 100f, 100f))
    }

    @Test fun tooFastTooLateAndDistantTapsAreIndependent() {
        val taps = tracker()
        assertFalse(taps.tap(0, 20, 0f, 0f))
        assertFalse(taps.tap(59, 79, 0f, 0f))
        assertFalse(taps.tap(380, 400, 0f, 0f))
        assertFalse(taps.tap(500, 520, 49f, 0f))
        assertTrue(taps.tap(620, 640, 49f, 0f))
    }
}
