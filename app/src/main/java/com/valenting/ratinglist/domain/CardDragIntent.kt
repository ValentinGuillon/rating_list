package com.valenting.ratinglist.domain

import kotlin.math.abs

internal enum class CardDragIntent { UNDECIDED, HORIZONTAL, VERTICAL }

/** Lock direction once per gesture, allowing a moderately diagonal horizontal swipe. */
internal fun cardDragIntent(x: Float, y: Float, touchSlop: Float): CardDragIntent {
    if (maxOf(abs(x), abs(y)) < touchSlop) return CardDragIntent.UNDECIDED
    return if (abs(x) >= abs(y) * 0.75f) CardDragIntent.HORIZONTAL else CardDragIntent.VERTICAL
}
