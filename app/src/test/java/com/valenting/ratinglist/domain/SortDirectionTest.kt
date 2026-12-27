package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class SortDirectionTest {
    @Test fun defaultsForAllExistingFieldTypes() {
        val descending = setOf(FieldType.NUMBER, FieldType.YEAR, FieldType.MONTH_YEAR, FieldType.YEARS,
            FieldType.YEAR_PERIOD, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS, FieldType.DURATION)
        FieldType.entries.forEach { type ->
            assertEquals(type.name, type in descending, type.defaultSortDescending())
        }
    }

    @Test fun choiceArrowRepresentsRankRatherThanPositionIndex() {
        FieldType.entries.forEach { type ->
            assertEquals(type == FieldType.CHOICE, type.sortOrderIsDescending(false))
            assertEquals(type != FieldType.CHOICE, type.sortOrderIsDescending(true))
        }
    }

    @Test fun allFieldPairsKeepTheSharedDefaultOrReverseMode() {
        for (current in FieldType.entries) for (selected in FieldType.entries) {
            for (reverseMode in listOf(false, true)) {
                val currentDescending = current.sortDescendingForMode(reverseMode)
                val selectedDescending = sortDirectionForSelection(current, currentDescending, selected)
                assertEquals(reverseMode, current.isReverseSortMode(currentDescending))
                assertEquals(reverseMode, selected.isReverseSortMode(selectedDescending))
                assertEquals(selected.defaultSortDescending() != reverseMode, selectedDescending)
                assertEquals(selected.sortOrderIsDescending(selected.defaultSortDescending()) != reverseMode,
                    selected.sortOrderIsDescending(selectedDescending))
            }
        }
    }

    @Test fun existingStoredDirectionsRoundTripWithoutChangingTheDisplayedOrder() {
        for (type in FieldType.entries) for (descending in listOf(false, true)) {
            assertEquals(descending, type.sortDescendingForMode(type.isReverseSortMode(descending)))
            assertEquals(descending, sortDirectionForSelection(type, descending, type))
        }
    }
}
