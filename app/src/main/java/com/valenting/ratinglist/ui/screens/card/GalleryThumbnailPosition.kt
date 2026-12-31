package com.valenting.ratinglist.ui.screens.card

internal data class GalleryThumbnailPosition(val firstIndex: Int, val firstOffset: Int)

/** Center the selected fixed-width thumbnail within the strip's measured
 * viewport, without adding leading/trailing space or composing distant items. */
internal fun galleryThumbnailPosition(selected: Int, count: Int, itemWidth: Int,
    spacing: Int, viewportWidth: Int): GalleryThumbnailPosition {
    require(count > 0 && selected in 0 until count && itemWidth > 0 && spacing >= 0 && viewportWidth >= 0)
    val stride = itemWidth.toLong() + spacing
    val contentWidth = count * stride - spacing
    val maxScroll = (contentWidth - viewportWidth).coerceAtLeast(0L)
    val centered = selected * stride + (itemWidth.toLong() - viewportWidth) / 2
    val scroll = centered.coerceIn(0L, maxScroll)
    return GalleryThumbnailPosition((scroll / stride).toInt(), (scroll % stride).toInt())
}
