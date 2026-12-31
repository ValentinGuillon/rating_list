package com.valenting.ratinglist.ui.screens.home

import org.junit.Assert.*
import org.junit.Test

class HiddenModeHoldTest {
    @Test fun doublesTheNormalLongPressTimeout() {
        assertEquals(1_000L, requireNotNull(hiddenModeHoldDurationMillis(500L)))
    }

    @Test fun respectsCustomizedPlatformTimeout() {
        for (timeout in listOf(300L, 800L, 1_500L)) {
            assertEquals(2L * timeout, requireNotNull(hiddenModeHoldDurationMillis(timeout)))
        }
    }

    @Test fun invalidTimeoutCannotActivate() {
        assertNull(hiddenModeHoldDurationMillis(0L))
        assertNull(hiddenModeHoldDurationMillis(-1L))
        assertNull(hiddenModeHoldDurationMillis(Long.MIN_VALUE))
    }

    @Test fun doublingCannotOverflow() {
        assertEquals(2L, requireNotNull(hiddenModeHoldDurationMillis(1L)))
        assertEquals(Long.MAX_VALUE - 1L, requireNotNull(hiddenModeHoldDurationMillis(Long.MAX_VALUE / 2L)))
        assertNull(hiddenModeHoldDurationMillis(Long.MAX_VALUE / 2L + 1L))
        assertNull(hiddenModeHoldDurationMillis(Long.MAX_VALUE))
    }
}
