package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged

/** Keep measured geometry out of composition state. The adjacent row's actual
 * height (not the moved row's height) determines how far an adjacent move shifts
 * the moved entry. Positional keys also support repeated identical values. */
internal class EntryRowMeasurements<K> {
    private val heights = mutableMapOf<K, Int>()

    fun modifier(key: K): Modifier = Modifier.onSizeChanged { heights[key] = it.height }

    fun movementAcross(neighbor: K, direction: Int, spacingPx: Int): Int? =
        heights[neighbor]?.let { direction * (it + spacingPx) }
}

/** A field is one outer lazy item, possibly taller than its viewport. Move that
 * item's scroll offset in the same remeasure as the row swap, as in template
 * reordering. The lazy list clamps the request at either end of the editor. */
internal fun LazyListState.followFieldEntry(fieldId: String, movementPx: Int) {
    if (movementPx == 0) return
    val field = layoutInfo.visibleItemsInfo.firstOrNull { it.key == fieldId } ?: return
    requestScrollToItem(field.index, movementPx - field.offset)
}
