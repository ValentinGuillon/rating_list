package com.valenting.ratinglist.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class CardDragIntentTest {
    @Test fun smallMovementsDoNotChooseDirection() {
        assertEquals(CardDragIntent.UNDECIDED, cardDragIntent(3f, -4f, 8f))
        assertEquals(CardDragIntent.UNDECIDED, cardDragIntent(7.9f, 7.9f, 8f))
    }

    @Test fun horizontalAndModeratelyDiagonalSwipesAreRecognizedInBothDirections() {
        for (x in listOf(-20f, 20f)) for (y in listOf(-24f, 0f, 24f)) {
            assertEquals(CardDragIntent.HORIZONTAL, cardDragIntent(x, y, 8f))
        }
        assertEquals(CardDragIntent.HORIZONTAL, cardDragIntent(6f, 8f, 8f))
    }

    @Test fun predominantlyVerticalMovementRemainsScrolling() {
        for (x in listOf(-10f, 0f, 10f)) for (y in listOf(-20f, 20f)) {
            assertEquals(CardDragIntent.VERTICAL, cardDragIntent(x, y, 8f))
        }
        assertEquals(CardDragIntent.VERTICAL, cardDragIntent(5.9f, 8f, 8f))
    }
}
