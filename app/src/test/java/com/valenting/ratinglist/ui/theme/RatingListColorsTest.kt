package com.valenting.ratinglist.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingListColorsTest {
    @Test
    fun approvedContentAndButtonColors() {
        assertEquals(Color(0xFFFFCB05), LightRatingListColors.primary)
        assertEquals(LightRatingListColors.primary, DarkRatingListColors.primary)
        assertEquals(Color(0xFFFFE29A), LightRatingListColors.card)
        assertEquals(LightRatingListColors.card, LightRatingListColors.standardButton)
        assertEquals(Color(0xFF80602F), DarkRatingListColors.card)
        assertEquals(Color(0xFF4D3B20), DarkRatingListColors.standardButton)
    }

    @Test
    fun keyNormalTextPairingsReachMinimumContrast() {
        for (colors in listOf(LightRatingListColors, DarkRatingListColors)) {
            assertTrue(contrast(colors.text, colors.background) >= 4.5f)
            assertTrue(contrast(colors.text, colors.card) >= 4.5f)
            assertTrue(contrast(colors.text, colors.standardButton) >= 4.5f)
            assertTrue(contrast(colors.text, colors.input) >= 4.5f)
            assertTrue(contrast(colors.onPrimary, colors.primary) >= 4.5f)
            assertTrue(contrast(colors.muted, colors.background) >= 4.5f)
            assertTrue(contrast(colors.dialogAction, colors.bar) >= 4.5f)
            assertTrue(contrast(colors.duplicate, colors.bar) >= 4.5f)
            assertTrue(contrast(colors.addition, colors.bar) >= 4.5f)
            assertTrue(contrast(colors.addition, colors.background) >= 4.5f)
            assertTrue(contrast(colors.archive, colors.bar) >= 4.5f)
            assertTrue(contrast(colors.duplicateWarning, colors.background) >= 4.5f)
            assertTrue(contrast(colors.duplicateWarning, colors.input) >= 4.5f)
            assertTrue(contrast(colors.duplicateWarning, colors.bar) >= 4.5f)
            assertTrue(colors.duplicateWarning != colors.duplicate && colors.duplicateWarning != colors.archive)
            assertTrue(contrast(colors.onDestructive, colors.duplicate) >= 4.5f)
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val first = a.luminance()
        val second = b.luminance()
        return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
    }
}
