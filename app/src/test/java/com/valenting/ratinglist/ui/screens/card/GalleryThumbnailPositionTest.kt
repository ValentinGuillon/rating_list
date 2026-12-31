package com.valenting.ratinglist.ui.screens.card

import org.junit.Assert.*
import org.junit.Test

class GalleryThumbnailPositionTest {
    @Test fun centersMiddleSelectionUsingItemWidthAndSpacing() {
        assertEquals(GalleryThumbnailPosition(3, 46), galleryThumbnailPosition(5, 12, 76, 8, 320))
        assertEquals(GalleryThumbnailPosition(2, 46), galleryThumbnailPosition(4, 12, 76, 8, 320))
    }

    @Test fun clampsAtNaturalStartAndEndWithoutEmptySpace() {
        assertEquals(GalleryThumbnailPosition(0, 0), galleryThumbnailPosition(0, 12, 76, 8, 320))
        // Twelve thumbnails occupy 1000 px including the eleven gaps.
        assertEquals(GalleryThumbnailPosition(8, 8), galleryThumbnailPosition(11, 12, 76, 8, 320))
        assertEquals(GalleryThumbnailPosition(8, 8), galleryThumbnailPosition(10, 12, 76, 8, 320))
    }

    @Test fun doesNotScrollWhenAllThumbnailsFit() {
        for (index in 0 until 3) {
            assertEquals(GalleryThumbnailPosition(0, 0), galleryThumbnailPosition(index, 3, 76, 8, 244))
            assertEquals(GalleryThumbnailPosition(0, 0), galleryThumbnailPosition(index, 3, 76, 8, 600))
        }
    }

    @Test fun handlesNarrowViewportAndOddPixelWidths() {
        assertEquals(GalleryThumbnailPosition(2, 18), galleryThumbnailPosition(2, 5, 76, 8, 40))
        assertEquals(GalleryThumbnailPosition(3, 45), galleryThumbnailPosition(5, 12, 76, 8, 322))
        assertEquals(GalleryThumbnailPosition(3, 46), galleryThumbnailPosition(5, 12, 76, 8, 321))
    }

    @Test fun distantSelectionsUseExactPixelOffsetsWithoutOverflowingTotalWidth() {
        assertEquals(GalleryThumbnailPosition(49_997, 262), galleryThumbnailPosition(50_000, 100_000, 304, 32, 1796))
        assertEquals(GalleryThumbnailPosition(499_999, 0), galleryThumbnailPosition(499_999, 500_000, 5000, 100, 5000))
    }

    @Test fun offsetsMinimizeDistanceToCenterWithinScrollLimits() {
        for (count in 1..25) for (width in listOf(1, 45, 76, 77, 84, 175, 320, 321, 2400)) {
            val maxScroll = (count * 76 + (count - 1) * 8 - width).coerceAtLeast(0)
            for (selected in 0 until count) {
                val position = galleryThumbnailPosition(selected, count, 76, 8, width)
                val scroll = position.firstIndex * 84 + position.firstOffset
                assertTrue(scroll in 0..maxScroll)
                assertTrue(position.firstIndex in 0 until count)
                assertTrue(position.firstOffset in 0 until 84)
                val target = selected * 84 + 38.0 - width / 2.0
                val expected = target.coerceIn(0.0, maxScroll.toDouble())
                assertTrue(kotlin.math.abs(scroll - expected) <= 0.5)
            }
        }
    }
}
