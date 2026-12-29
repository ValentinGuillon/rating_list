package com.valenting.ratinglist.ui.components

/** The image list is a bounded inner lazy list with uniform row heights and no
 * content padding. Spend as much of the move as possible on its scroll, then
 * pass any unconsumed distance to the enclosing field list. */
internal data class EntryScrollPlan(val firstIndex: Int, val firstOffset: Int, val remainingMovement: Int)

internal fun planUniformEntryMove(count: Int, rowHeight: Int, spacing: Int, viewportHeight: Int,
    firstIndex: Int, firstOffset: Int, direction: Int): EntryScrollPlan {
    require(count >= 2 && rowHeight > 0 && spacing >= 0 && viewportHeight > 0)
    require(firstIndex in 0 until count && firstOffset >= 0 && direction in listOf(-1, 1))
    val stride = rowHeight.toLong() + spacing
    val maximum = ((count - 1L) * stride + rowHeight - viewportHeight).coerceAtLeast(0L)
    val previous = (firstIndex * stride + firstOffset).coerceIn(0L, maximum)
    val requested = previous + direction * stride
    val target = requested.coerceIn(0L, maximum)
    return EntryScrollPlan((target / stride).toInt(), (target % stride).toInt(), (requested - target).toInt())
}
