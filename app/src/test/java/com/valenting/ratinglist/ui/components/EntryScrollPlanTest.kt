package com.valenting.ratinglist.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class EntryScrollPlanTest {
    @Test fun scrollingWithinTheImageListConsumesOneEntireRowIncludingSpacing() {
        assertEquals(EntryScrollPlan(4, 17, 0), planUniformEntryMove(12, 156, 6, 540, 3, 17, 1))
        assertEquals(EntryScrollPlan(2, 17, 0), planUniformEntryMove(12, 156, 6, 540, 3, 17, -1))
    }

    @Test fun atTheTopAnUpwardMovePassesAllOfItsDistanceToTheOuterList() {
        assertEquals(EntryScrollPlan(0, 0, -162), planUniformEntryMove(5, 156, 6, 540, 0, 0, -1))
    }

    @Test fun partialScrollAtTheBottomPassesOnlyTheUnconsumedDistance() {
        // Content height = 804, viewport = 540, maximum offset = 264.
        assertEquals(EntryScrollPlan(1, 102, 60), planUniformEntryMove(5, 156, 6, 540, 1, 0, 1))
        assertEquals(EntryScrollPlan(1, 102, 162), planUniformEntryMove(5, 156, 6, 540, 1, 102, 1))
    }

    @Test fun aShortImageListDelegatesToTheOuterEditorInBothDirections() {
        assertEquals(EntryScrollPlan(0, 0, 162), planUniformEntryMove(2, 156, 6, 540, 0, 0, 1))
        assertEquals(EntryScrollPlan(0, 0, -162), planUniformEntryMove(2, 156, 6, 540, 0, 0, -1))
    }

    @Test fun everyPossibleOffsetConservesTheRequestedMovement() {
        val stride = 162
        val maximum = 5 * stride - 6 - 540
        for (start in 0..maximum) for (direction in listOf(-1, 1)) {
            val plan = planUniformEntryMove(5, 156, 6, 540, start / stride, start % stride, direction)
            val inner = plan.firstIndex * stride + plan.firstOffset
            assertEquals((start + direction * stride).coerceIn(0, maximum), inner)
            assertEquals(direction * stride, inner - start + plan.remainingMovement)
        }
    }
}
