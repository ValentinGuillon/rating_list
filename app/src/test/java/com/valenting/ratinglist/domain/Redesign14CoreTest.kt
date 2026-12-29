package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

class Redesign14CoreTest {
    @Test fun timestampIsEditableExactAndSupportsUnknownViaNullableStorage() {
        for (value in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 1798437600123L, Long.MAX_VALUE)) {
            assertEquals(value, AddedTimestamp.decode(AddedTimestamp.encode(value)))
        }
        assertEquals(AddedTimestamp.decode("2026-12-28T07:56:00Z"), AddedTimestamp.decode("2026-12-28T08:56:00+01:00"))
        assertTrue(runCatching { AddedTimestamp.decode("2026-12-28T07:56:00.0001Z") }.isFailure)
        assertTrue(runCatching { AddedTimestamp.decode("not a timestamp") }.isFailure)
        val timestamp = AddedTimestamp.decode("2026-12-28T07:56:00Z")
        assertEquals("December 28, 2026, 08:56:00", AddedTimestamp.display(timestamp, Locale.ENGLISH, true, "Day", ZoneId.of("Europe/Paris")))
    }

    @Test fun onlySelectedComparisonReversesAndLatestAddedAlwaysBreaksTies() {
        val rows = listOf(
            BrowsableCard("id-z", "Same", FieldValue.Text("A"), addedAt = 10, secondaryValue = FieldValue.Text("A")),
            BrowsableCard("id-a", "Same", FieldValue.Text("A"), addedAt = 20, secondaryValue = FieldValue.Text("A")),
            BrowsableCard("id-b", "Same", FieldValue.Text("A"), addedAt = 30, secondaryValue = FieldValue.Text("B")),
            BrowsableCard("unknown", "Same", FieldValue.Text("A"), secondaryValue = FieldValue.Text("A")),
            BrowsableCard("different", "Earlier", FieldValue.Text("A"), addedAt = 1, secondaryValue = FieldValue.Text("Z")),
            BrowsableCard("other", "Other", FieldValue.Text("B"), addedAt = 1),
            BrowsableCard("empty", "Empty", null, addedAt = 100))
        val tied = listOf("different", "id-a", "id-z", "unknown", "id-b")
        assertEquals(tied + listOf("other", "empty"), CardBrowsing.ordered(rows, "", false, secondaryType = FieldType.TEXT).map { it.id })
        assertEquals(listOf("other") + tied + "empty", CardBrowsing.ordered(rows, "", true, secondaryType = FieldType.TEXT).map { it.id })
    }

    @Test fun frozenCardOrderSkipsDeletedAndPrefersPreviousAfterDeletion() {
        val order = listOf("a", "b", "c", "d", "e")
        val remaining = setOf("a", "c", "e")
        assertEquals("a", CardNavigation.neighbor(order, "c", false, remaining))
        assertEquals("e", CardNavigation.neighbor(order, "c", true, remaining))
        assertNull(CardNavigation.neighbor(order, "a", false, remaining))
        assertNull(CardNavigation.neighbor(order, "e", true, remaining))
        assertEquals("a", CardNavigation.afterDeletion(order, "c", remaining - "c"))
        assertEquals("e", CardNavigation.afterDeletion(order, "a", setOf("e")))
        assertNull(CardNavigation.afterDeletion(order, "a", setOf("outside-session")))
    }
}
