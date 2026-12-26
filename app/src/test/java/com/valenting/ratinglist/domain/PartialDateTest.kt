package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class PartialDateTest {
    @Test fun preservesPrecisionAndValidCalendarDays() {
        for (raw in listOf("1", "1998", "0001-01", "2024-02", "2024-02-29", "9999-12-31")) {
            assertEquals(raw, PartialDate.decode(raw).encode())
            assertTrue(CardValueDraft.valid(FieldType.DATE, raw))
        }
        val yearOnly = PartialDate.decode("1998")
        assertEquals(1998.toBigInteger(), yearOnly.year)
        assertNull(yearOnly.month)
        assertNull(yearOnly.day)
        val monthOnly = PartialDate.decode("2024-04")
        assertEquals(2024.toBigInteger(), monthOnly.year)
        assertEquals(4, monthOnly.month ?: -1)
        assertNull(monthOnly.day)
        val full = PartialDate.decode("2024-02-29")
        assertEquals(2024.toBigInteger(), full.year)
        assertEquals(2, full.month ?: -1)
        assertEquals(29, full.day ?: -1)
        for (raw in listOf("0", "2023-02-29", "1900-02-29", "2024-04-31", "2024-00", "2024-13", "2024-01-00", "2024-01-32", "2024-1", "0200", "10000", "2024-01-01-01")) {
            assertFalse(CardValueDraft.valid(FieldType.DATE, raw))
        }
        assertTrue(CardValueDraft.valid(FieldType.DATE, "2000-02-29"))
        assertTrue(runCatching { PartialDate(2024, null, 2) }.isFailure)
    }
    @Test fun datesPreserveOrderAndExactDuplicates() {
        val year = PartialDate(2024); val month = PartialDate(2024, 4); val day = PartialDate(2024, 4, 5)
        val raw = PartialDate.encodeList(listOf(day, month, year, PartialDate(2000), day))
        assertEquals("2024-04-05,2024-04,2024,2000,2024-04-05", raw)
        assertEquals(listOf(day, month, year, PartialDate(2000), day), PartialDate.decodeList(raw))
        assertEquals(FieldValue.Dates(PartialDate.decodeList(raw)), CardValueDraft.parse(FieldType.DATE, raw))
        assertTrue(CardValueDraft.valid(FieldType.DATE, "2024,2024"))
        assertTrue(CardValueDraft.valid(FieldType.DATE, "2024-04,2024"))
        assertFalse(CardValueDraft.valid(FieldType.DATE, "2024-02-30"))
        assertNull(CardValueDraft.parse(FieldType.DATE, ""))
        assertEquals(7, FieldType.selectable.size)
        assertTrue(FieldType.PERIOD in FieldType.selectable && FieldType.DATE in FieldType.selectable)
        assertFalse(FieldType.PERIODS in FieldType.selectable || FieldType.DATES in FieldType.selectable)
        assertFalse(FieldType.YEAR_PERIOD in FieldType.selectable)
        assertTrue(FieldType.YEAR !in FieldType.selectable && FieldType.MONTH_YEAR !in FieldType.selectable && FieldType.YEARS !in FieldType.selectable)
    }
    @Test fun sortingUsesPrecisionAndEarliestDateThenPrimary() {
        fun card(name: String, raw: String) = BrowsableCard(name, name, CardValueDraft.parse(FieldType.DATE, raw))
        val cards = listOf(card("Zulu", "2000,2024"), card("Alpha", "2000,2025"), card("Month", "2000-04"), card("Full", "2000-04-05"), card("Missing", ""))
        assertEquals(listOf("Alpha", "Zulu", "Month", "Full", "Missing"), CardBrowsing.ordered(cards, "", false).map { it.primary })
        assertEquals(listOf("Full", "Month", "Alpha", "Zulu", "Missing"), CardBrowsing.ordered(cards, "", true).map { it.primary })
        val single = listOf(BrowsableCard("a", "A", FieldValue.Date(PartialDate(2024, 4))), BrowsableCard("b", "B", FieldValue.Date(PartialDate(2024, 3, 30))))
        assertEquals(listOf("B", "A"), CardBrowsing.ordered(single, "", false).map { it.primary })
    }
}
