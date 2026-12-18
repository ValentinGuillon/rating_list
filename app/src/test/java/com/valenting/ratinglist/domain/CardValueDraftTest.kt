package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class CardValueDraftTest {
    @Test fun allTypesRoundTripAndOptionalValuesClear() {
        FieldType.entries.forEach { assertNull(CardValueDraft.parse(it, "")) }
        assertEquals(FieldValue.Text("Title"), CardValueDraft.parse(FieldType.TEXT, "Title"))
        assertEquals(FieldValue.Text("First\nSecond"), CardValueDraft.parse(FieldType.LONG_TEXT, "First\nSecond"))
        assertEquals(FieldValue.Number(BigDecimal("12.5")), CardValueDraft.parse(FieldType.NUMBER, "12,500"))
        assertEquals(FieldValue.Number(BigDecimal("-0.125")), CardValueDraft.parse(FieldType.NUMBER, "-.125"))
        assertEquals(FieldValue.Year(2020), CardValueDraft.parse(FieldType.YEAR, "2020"))
        assertEquals(FieldValue.MonthYear(2024, 4), CardValueDraft.parse(FieldType.MONTH_YEAR, "2024-04"))
        assertEquals(FieldValue.MonthYear(1, 1), CardValueDraft.parse(FieldType.MONTH_YEAR, "0001-01"))
        assertEquals(FieldValue.Years(listOf(2001, 2004, 2010)), CardValueDraft.parse(FieldType.YEARS, "2001,2004,2010"))
        assertEquals(FieldValue.YearPeriod(2001, 2010), CardValueDraft.parse(FieldType.YEAR_PERIOD, "2001:2010"))
        assertEquals(FieldValue.Rating("rating-id"), CardValueDraft.parse(FieldType.RATING, "rating-id"))
        assertEquals(FieldValue.Status(ItemStatus.ONGOING), CardValueDraft.parse(FieldType.STATUS, "ONGOING"))
    }

    @Test fun invalidValuesNeverParseAsAbsence() {
        assertFalse(CardValueDraft.valid(FieldType.TEXT, "First\nSecond"))
        assertFalse(CardValueDraft.valid(FieldType.NUMBER, "-"))
        assertFalse(CardValueDraft.valid(FieldType.NUMBER, "1,2.3"))
        assertFalse(CardValueDraft.valid(FieldType.YEAR, "0"))
        listOf("2024-00", "2024-13", "0000-01", "10000-01", "2024-1", "April 2024", "2024").forEach {
            assertFalse(CardValueDraft.valid(FieldType.MONTH_YEAR, it))
        }
        assertFalse(CardValueDraft.valid(FieldType.YEAR, "10000"))
        assertFalse(CardValueDraft.valid(FieldType.YEARS, "2010,2001"))
        assertFalse(CardValueDraft.valid(FieldType.YEARS, "2001,2001"))
        assertFalse(CardValueDraft.valid(FieldType.YEAR_PERIOD, "2010:2001"))
        assertFalse(CardValueDraft.valid(FieldType.YEAR_PERIOD, "2001:"))
        assertFalse(CardValueDraft.valid(FieldType.YEAR_PERIOD, ":2001"))
        assertFalse(CardValueDraft.valid(FieldType.RATING, "not-in-scale", setOf("a")))
        assertTrue(CardValueDraft.valid(FieldType.RATING, "a", setOf("a")))
        assertTrue(CardValueDraft.valid(FieldType.RATING, "", setOf("a")))
        assertFalse(CardValueDraft.valid(FieldType.STATUS, "MISSING"))
    }

    @Test fun periodsSupportIncompleteDraftsWithoutPersistingThem() {
        assertEquals("", CardValueDraft.period(null, null))
        assertEquals("2001:", CardValueDraft.period(2001, null))
        assertEquals(2001 to null, CardValueDraft.periodParts("2001:"))
        assertEquals(null to 2010, CardValueDraft.periodParts(":2010"))
        assertEquals(2001 to 2010, CardValueDraft.periodParts(CardValueDraft.period(2001, 2010)))
        assertTrue(CardValueDraft.valid(FieldType.YEAR_PERIOD, CardValueDraft.period(2001, 2001)))
    }

    @Test fun monthYearEncodingAndNewPeriodDefaults() {
        assertEquals("0001-01", CollectionRules.encodeMonthYear(1, 1))
        assertEquals("2024-12", CollectionRules.encodeMonthYear(2024, 12))
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.encodeMonthYear(2024, 13) }
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.encodeMonthYear(0, 1) }
        assertEquals("2026:2026", CardValueDraft.defaultValue(FieldType.YEAR_PERIOD, 2026))
        assertEquals("", CardValueDraft.defaultValue(FieldType.PERIOD, 2026))
        FieldType.entries.filter { it != FieldType.YEAR_PERIOD && it != FieldType.PERIOD }.forEach { assertEquals("", CardValueDraft.defaultValue(it, 2026)) }
    }
}
