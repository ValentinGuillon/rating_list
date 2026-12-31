package com.valenting.ratinglist.ui.screens.home

/** Double the platform long-press timeout without accepting invalid or overflowing durations. */
internal fun hiddenModeHoldDurationMillis(longPressTimeoutMillis: Long): Long? =
    longPressTimeoutMillis.takeIf { it in 1L..(Long.MAX_VALUE / 2L) }?.times(2L)
