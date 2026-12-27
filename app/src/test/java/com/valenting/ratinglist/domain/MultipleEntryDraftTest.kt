package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class MultipleEntryDraftTest {
    @Test fun addBelowMoveAndRemoveUsePositionEvenForIdenticalValues() {
        val rows = listOf("3", "2", "3")
        assertEquals(listOf("3", "2", "", "3"), MultipleEntryDraft.insertBelow(rows, 1))
        assertEquals(listOf("3", "", "2", "3"), MultipleEntryDraft.insertBelow(rows, 0))
        assertEquals(listOf("3", "2", "3", ""), MultipleEntryDraft.insertBelow(rows, 2))
        assertEquals(listOf("3", "3", "2"), MultipleEntryDraft.move(rows, 2, -1))
        assertEquals(listOf("2", "3"), MultipleEntryDraft.remove(rows, 0))
        assertEquals(listOf("3", "2"), MultipleEntryDraft.remove(rows, 2))
        assertEquals(listOf(""), MultipleEntryDraft.remove(listOf("3"), 0))
        assertEquals(listOf("3", "2", "4"), MultipleEntryDraft.replace(rows, 2, "4"))
        assertThrows(IllegalArgumentException::class.java) { MultipleEntryDraft.insertBelow(listOf(""), 0) }
        assertThrows(IllegalArgumentException::class.java) { MultipleEntryDraft.move(rows, 0, -1) }
    }

    @Test fun blankDraftRowsDoNotCreateValuesOrCountAsCardContent() {
        for (type in listOf(FieldType.NUMBER, FieldType.DATE, FieldType.PERIOD, FieldType.DURATION)) {
            val raw = MultipleEntryDraft.join(type, listOf("", " ", ""))
            assertEquals(listOf("", " ", ""), MultipleEntryDraft.rows(type, raw))
            assertFalse(MultipleEntryDraft.hasContent(type, raw))
            assertNull(CardValueDraft.parse(type, raw))
        }
        assertEquals(FieldValue.Dates(listOf(PartialDate(2025), PartialDate(1999), PartialDate(2025))),
            CardValueDraft.parse(FieldType.DATE, ",2025,1999,,2025,"))
        assertEquals(FieldValue.Periods(listOf(PartialPeriod.decode("2024:2025"), PartialPeriod.decode("2024:2025"))),
            CardValueDraft.parse(FieldType.PERIOD, ",2024:2025,,2024:2025,"))
        assertFalse(CardValueDraft.valid(FieldType.PERIOD, ",2024:,"))
        assertFalse(CardValueDraft.valid(FieldType.NUMBER, "1\n-\n2"))
    }

    @Test fun decimalsRetainExactOrderRepetitionsAndLocaleDecimalInput() {
        val value = CardValueDraft.parse(FieldType.NUMBER, "3\n\n-2,50\n0\n3\n1234567890.0000000000001") as FieldValue.Numbers
        val encoded = NumberValues.encode(value.values)
        assertEquals("3,-2.5,0,3,1234567890.0000000000001", encoded)
        assertEquals(value.values, NumberValues.decode(encoded))
        assertEquals(listOf(ExactNumber.decimal(BigDecimal("1E+3"))), NumberValues.decode("1E+3"))
        for (raw in listOf("1,,2", "1,2,", "1,NaN", "1,2.00", "1,1E+100001", "01,2"))
            assertThrows(IllegalArgumentException::class.java) { NumberValues.decode(raw) }
    }

    @Test fun duplicateKeysIgnoreOrderButRetainMultiplicityWhileDraftEqualityRetainsOrder() {
        fun check(type: FieldType, raw: String, reordered: String, fewer: String) {
            val a = CardValueDraft.parse(type, raw)
            val b = CardValueDraft.parse(type, reordered)
            val c = CardValueDraft.parse(type, fewer)
            assertTrue(a != b)
            assertEquals(primaryEqualityKey(a), primaryEqualityKey(b))
            assertTrue(primaryEqualityKey(a) != primaryEqualityKey(c))
        }
        check(FieldType.NUMBER, "1\n2\n1", "1\n1\n2", "1\n2")
        check(FieldType.DATE, "2025,2000,2025", "2025,2025,2000", "2025,2000")
        check(FieldType.PERIOD, "2024:2025,1999:2000,2024:2025", "2024:2025,2024:2025,1999:2000", "2024:2025,1999:2000")
    }

    @Test fun numberSortingUsesFirstSavedNumberAndKeepsMissingLast() {
        fun row(id: String, raw: String) = BrowsableCard(id, id, CardValueDraft.parse(FieldType.NUMBER, raw))
        val rows = listOf(row("first", "1\n99"), row("second", "2\n-99"), row("missing", ""))
        assertEquals(listOf("first", "second", "missing"), CardBrowsing.ordered(rows, "", false).map { it.id })
        assertEquals(listOf("second", "first", "missing"), CardBrowsing.ordered(rows, "", true).map { it.id })
    }
}
