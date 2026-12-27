package com.valenting.ratinglist.domain

import org.junit.Assert.*
import org.junit.Test

class PartialPeriodTest {
    @Test fun preservesIndependentEndpointPrecisionAndRejectsImpossibleRanges() {
        for (raw in listOf("2001:2004", "2024-02:2024-02-29", "2024-02-29:2024-04", "2024-12-31:2025", "1:0001-01-01", "9999-12-31:@0/10000", "@1/2/29:@1/3/1", "@3/23/0:@3/2/0", "2024:PRESENT")) {
            assertEquals(raw, PartialPeriod.decode(raw).encode())
            assertEquals(FieldValue.Periods(listOf(PartialPeriod.decode(raw))), CardValueDraft.parse(FieldType.PERIOD, raw))
        }
        for (raw in listOf("2025:2024", "2024-04:2024-03", "2024-04-05:2024-04-04", "2023-02-29:2024", "2024:", ":2024", "2024:2024:2025", "2024-12-31:2024", "9999-12-31:9999", "@1/2:PRESENT", "2024:@1/2", "2024:present", "PRESENT:2024", "@1/2/29/23:@1/2/29/0")) {
            assertFalse(CardValueDraft.valid(FieldType.PERIOD, raw))
        }
        val first = PartialDate(2024, 4, 5)
        assertEquals(first to null, CardValueDraft.partialPeriodParts(CardValueDraft.partialPeriod(first, null)))
        assertEquals(null to first, CardValueDraft.partialPeriodParts(CardValueDraft.partialPeriod(null, first)))
        assertEquals("", CardValueDraft.partialPeriod(null, null))
        assertNull(CardValueDraft.parse(FieldType.PERIOD, ""))
        assertTrue(PartialPeriod.canEnd(first, PartialDate(2024, 5)))
        assertFalse(PartialPeriod.canEnd(first, PartialDate(2024, 4)))
        assertFalse(PartialPeriod.canEnd(first, PartialDate(2024, 3)))
    }

    @Test fun periodListsPreserveOrderAndExactDuplicates() {
        val first = PartialPeriod.decode("2001:2004-05")
        val second = PartialPeriod.decode("2001:2005")
        val third = PartialPeriod.decode("2024-02-29:2024-04-01")
        val encoded = PartialPeriod.encodeList(listOf(third, second, first, second))
        assertEquals("2024-02-29:2024-04-01,2001:2005,2001:2004-05,2001:2005", encoded)
        assertEquals(listOf(third, second, first, second), PartialPeriod.decodeList(encoded))
        assertEquals(FieldValue.Periods(listOf(third, second, first, second)), CardValueDraft.parse(FieldType.PERIOD, encoded))
        assertEquals("2024-02-29:2024-04-01,2001:2004-05,2001:2005", PartialPeriod.encodeList(PartialPeriod.decodeList(encoded).filterIndexed { i, _ -> i != 1 }))
        for (raw in listOf("2001:2004,2025:2024", "2001:2004,2025:")) {
            assertFalse(CardValueDraft.valid(FieldType.PERIOD, raw))
        }
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "2001:2004,2001:2004"))
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "2024:2025,2001:2004"))
        assertTrue(CardValueDraft.valid(FieldType.PERIOD, "2001:2004,")) // draft-only blank row
        assertThrows(IllegalArgumentException::class.java) { PartialPeriod.decodeList("2001:2004,") }
        assertNull(CardValueDraft.parse(FieldType.PERIOD, ""))
    }

    @Test fun sortUsesOnlyEarliestStartThenPrimary() {
        fun card(name: String, raw: String) = BrowsableCard(name, name, CardValueDraft.parse(FieldType.PERIOD, raw))
        val cards = listOf(card("Zulu", "2001:2020"), card("Alpha", "2001:2002,2024:2025"),
            card("Later", "2001-04:2002"), card("Missing", ""))
        assertEquals(listOf("Alpha", "Zulu", "Later", "Missing"), CardBrowsing.ordered(cards, "", false).map { it.primary })
        assertEquals(listOf("Later", "Alpha", "Zulu", "Missing"), CardBrowsing.ordered(cards, "", true).map { it.primary })
        val single = listOf(BrowsableCard("a", "A", CardValueDraft.parse(FieldType.PERIOD, "2024-03:2025")),
            BrowsableCard("b", "B", CardValueDraft.parse(FieldType.PERIOD, "2024-04:2024-05")))
        assertEquals(listOf("A", "B"), CardBrowsing.ordered(single, "", false).map { it.primary })
    }
}
