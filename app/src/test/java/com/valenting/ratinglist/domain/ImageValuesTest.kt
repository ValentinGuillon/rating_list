package com.valenting.ratinglist.domain

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class ImageValuesTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    @Test fun canonicalOrderAndDuplicateIdentityAreIndependent() {
        val raw = ImageValues.encode(listOf(b, a))
        assertEquals(listOf(b, a), ImageValues.decode(raw))
        assertEquals(FieldValue.Images(listOf(b, a)), CardValueDraft.parse(FieldType.IMAGES, raw))
        assertEquals(primaryEqualityKey(FieldValue.Images(listOf(a, b))), primaryEqualityKey(FieldValue.Images(listOf(b, a))))
        assertNull(CardValueDraft.parse(FieldType.IMAGES, ""))
        assertNull(primaryEqualityKey(FieldValue.Images(emptyList())))
        for (invalid in listOf("../a", a.uppercase(), "$a,$a", "$a,", " $a")) assertFalse(CardValueDraft.valid(FieldType.IMAGES, invalid))
        assertEquals(ImageValues.Addition(listOf(a, b, c), 1, 3), ImageValues.append(listOf(a, b), listOf(a, c, c, b)))
    }
    @Test fun imageSortUsesPrimaryDirectionAndKeepsMissingLast() {
        val rows = listOf(BrowsableCard("z", "Zebra", FieldValue.Images(listOf(a))),
            BrowsableCard("a", "Alpha", FieldValue.Images(listOf(b))), BrowsableCard("m", "Missing", null))
        fun order(reverse: Boolean) = CardBrowsing.ordered(rows, "", reverse, imageSort = true).map { it.id }
        assertEquals(listOf("a", "z", "m"), order(false))
        assertEquals(listOf("z", "a", "m"), order(true))
        assertEquals(2, CardBrowsing.filledCount(rows))
    }
    @Test fun imagePrimaryUsesSecondaryThenAddedWithoutComparingHashes() {
        val rows = listOf(BrowsableCard("a", "", FieldValue.Images(listOf(b)), FieldValue.Images(listOf(b)), 1, FieldValue.Text("Zebra")),
            BrowsableCard("z", "", FieldValue.Images(listOf(a)), FieldValue.Images(listOf(a)), 2, FieldValue.Text("Alpha")),
            BrowsableCard("m", "", null, null, 3, FieldValue.Text("Aardvark")))
        fun order(reverse: Boolean) = CardBrowsing.ordered(rows, "", reverse, primaryType = FieldType.IMAGES,
            secondaryType = FieldType.TEXT, imageSort = true).map { it.id }
        assertEquals(listOf("z", "a", "m"), order(false)); assertEquals(listOf("a", "z", "m"), order(true))
        fun added(reverse: Boolean) = CardBrowsing.ordered(rows, "", reverse, primaryType = FieldType.IMAGES, imageSort = true).map { it.id }
        assertEquals(listOf("z", "a", "m"), added(false)); assertEquals(listOf("a", "z", "m"), added(true))
    }
    @Test fun presenceSearchIncludesAbsenceAndRoundTrips() {
        val now = LocalDateTime.of(2026, 12, 28, 12, 0)
        for (populated in listOf(true, false)) {
            val criterion = SearchCriterion.Images(populated)
            assertEquals(criterion, SearchCodec.decodeCriterion(SearchCodec.encodeCriterion(criterion)))
            assertTrue(criterion.accepts(FieldType.IMAGES)); assertFalse(criterion.accepts(FieldType.TEXT))
            assertEquals(populated, criterion.matches(FieldValue.Images(listOf(a)), now)); assertEquals(!populated, criterion.matches(null, now))
        }
    }
}
