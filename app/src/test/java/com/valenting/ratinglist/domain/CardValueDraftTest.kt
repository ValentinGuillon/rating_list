package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class CardValueDraftTest {
    @Test fun allTypesRoundTripAndOptionalValuesClear() {
        FieldType.entries.forEach { assertNull(CardValueDraft.parse(it, "")) }
        assertEquals(FieldValue.Text("Title"), CardValueDraft.parse(FieldType.TEXT, "Title"))
        assertEquals(FieldValue.Text("First\nSecond"), CardValueDraft.parse(FieldType.LONG_TEXT, "First\nSecond"))
        assertEquals(FieldValue.Numbers(BigDecimal("12.5")), CardValueDraft.parse(FieldType.NUMBER, "12,500"))
        assertEquals(FieldValue.Numbers(BigDecimal("-0.125")), CardValueDraft.parse(FieldType.NUMBER, "-.125"))
        assertEquals(FieldValue.Choice("rating-id"), CardValueDraft.parse(FieldType.CHOICE, "rating-id"))
        assertEquals(FieldValue.Dates(PartialDate.decodeList("2020,2024-04,0001-01,2020")),
            CardValueDraft.parse(FieldType.DATE, "2020,2024-04,0001-01,2020"))
        assertEquals(FieldValue.Periods(PartialPeriod.decodeList("2001:2010,2001:2010")),
            CardValueDraft.parse(FieldType.PERIOD, "2001:2010,2001:2010"))
        assertEquals(FieldValue.Durations(StandaloneDuration.decodeList(":::::0")),
            CardValueDraft.parse(FieldType.DURATION, ":::::0"))
        assertEquals(FieldValue.Tags(listOf("A", "a")), CardValueDraft.parse(FieldType.TAGS, "A\na"))
        val hash = "a".repeat(64)
        assertEquals(FieldValue.Images(listOf(hash)), CardValueDraft.parse(FieldType.IMAGES, hash))
    }

    @Test fun invalidValuesNeverParseAsAbsence() {
        assertFalse(CardValueDraft.valid(FieldType.TEXT, "First\nSecond"))
        assertFalse(CardValueDraft.valid(FieldType.NUMBER, "-"))
        assertFalse(CardValueDraft.valid(FieldType.NUMBER, "1,2.3"))
        listOf("2024-00", "2024-13", "0000-01", "10000-01", "2024-1", "April 2024").forEach {
            assertFalse(CardValueDraft.valid(FieldType.DATE, it))
        }
        listOf("2010:2001", "2001:", ":2001").forEach {
            assertFalse(CardValueDraft.valid(FieldType.PERIOD, it))
        }
        assertFalse(CardValueDraft.valid(FieldType.CHOICE, "not-in-scale", setOf("a")))
        assertTrue(CardValueDraft.valid(FieldType.CHOICE, "a", setOf("a")))
        assertTrue(CardValueDraft.valid(FieldType.CHOICE, "", setOf("a")))
        assertFalse(CardValueDraft.valid(FieldType.CHOICE, "MISSING", setOf("a")))
    }

    @Test fun compactDateEncodingStillUsesCanonicalYearMonth() {
        assertEquals("0001-01", CollectionRules.encodeMonthYear(1, 1))
        assertEquals("2024-12", CollectionRules.encodeMonthYear(2024, 12))
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.encodeMonthYear(2024, 13) }
        assertThrows(IllegalArgumentException::class.java) { CollectionRules.encodeMonthYear(0, 1) }
    }
}
