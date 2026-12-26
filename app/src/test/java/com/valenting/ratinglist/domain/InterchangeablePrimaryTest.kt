package com.valenting.ratinglist.domain

import com.valenting.ratinglist.data.local.*
import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class InterchangeablePrimaryTest {
    @Test fun everySelectableTypeCanBePrimaryWithoutChangingOtherFieldOrder() {
        for (type in FieldType.selectable) {
            val original = TemplateCreationDraft("Films", listOf(
                CreationField("p", "Name", primary = true),
                CreationField("a", "Name"),
                CreationField("b", "Name", type, sortable = false, choiceLabels = listOf("A")),
                CreationField("c", "Other")), secondaryId = "b")
            val selected = original.selectPrimary("b")
            assertEquals(listOf("b", "p", "a", "c"), selected.fields.map { it.id })
            assertEquals(type, selected.fields.first().type)
            assertTrue(selected.fields.first().sortable)
            assertTrue(selected.fields.first().primary)
            assertFalse(selected.fields[1].primary)
            assertTrue(selected.fields[1].sortable)
            assertNull(selected.secondaryId)
            assertEquals(selected, selected.selectPrimary("b"))
            assertEquals(selected, selected.selectPrimary("absent"))
            assertEquals(selected, selected.remove("b"))
            assertEquals(listOf("b", "a", "c"), selected.remove("p").fields.map { it.id })
            assertTrue(selected.replace(selected.fields[1].copy(sortable = false)).isValid())
            assertFalse(selected.replace(selected.fields[0].copy(sortable = false)).isValid())
            assertFalse(selected.replace(selected.fields[0].copy(name = " ")).isValid())
            assertTrue(selected.newDuplicateGroups(original).isEmpty())
            assertEquals(selected, decodeCreationDraft(selected.encode()))
            assertTrue(selected.isValid())
        }
    }

    @Test fun stagedPrimarySwitchAllowsArchiveDeleteAndRestorationWithoutDuplicateRoles() {
        val p = StoredTemplateField(CreationField("p", "Name", primary = true), false, 4)
        val n = StoredTemplateField(CreationField("n", "Number", FieldType.NUMBER, sortable = false), false, 2)
        val rules = TemplateEditRules(listOf(p, n))
        val original = rules.initial("Films", "n")
        val switched = original.selectPrimary("n")
        assertTrue(rules.isValid(switched))
        assertTrue(rules.resolve(switched).first().field.primary)
        assertFalse(rules.resolve(switched).last().field.primary)
        assertFalse(rules.isValid(switched.replace(switched.fields.last().copy(type = FieldType.NUMBER))))
        val archived = rules.remove(switched, "p", FieldRemoval.ARCHIVE)
        assertTrue(rules.isValid(archived))
        assertEquals(4, rules.archiveCandidates(archived).single().valueCount)
        val restored = rules.restore(archived, "p")
        assertTrue(rules.isValid(restored))
        assertEquals("n", restored.fields.single { it.primary }.id)
        assertTrue(rules.isValid(restored.selectPrimary("p")))
        val fresh = archived.add().let { it.replace(it.fields.last().copy(name = "Name", type = FieldType.NUMBER)) }
        val freshId = fresh.fields.last().id
        val recovery = rules.restoreInto(fresh.selectPrimary(freshId), freshId, "p")
        assertTrue(rules.isValid(recovery))
        assertEquals("p", recovery.fields.single { it.primary }.id)
        assertEquals(FieldType.TEXT, recovery.fields.first().type)
        assertFalse("p" in recovery.removals)
        assertTrue(rules.isValid(rules.remove(switched, "p", FieldRemoval.DELETE)))
        assertEquals(switched, rules.remove(switched, "n", FieldRemoval.DELETE))
        assertEquals("p", original.fields.single { it.primary }.id)
    }

    @Test fun duplicatesUseCanonicalTypedValuesNotSearchLabelsAndAbsenceIsNotDuplicate() {
        assertEquals(primaryEqualityKey(FieldValue.Text(" ÉTÉ ")), primaryEqualityKey(FieldValue.Text("e\u0301te\u0301")))
        assertNotEquals(primaryEqualityKey(FieldValue.Text("été")), primaryEqualityKey(FieldValue.Text("ete")))
        assertEquals(primaryEqualityKey(FieldValue.Text("Line 1\nLine 2")), primaryEqualityKey(FieldValue.Text("LINE 1\nLINE 2")))
        assertEquals(primaryEqualityKey(FieldValue.Numbers(BigDecimal("12.00"))), primaryEqualityKey(FieldValue.Numbers(BigDecimal("12"))))
        assertEquals(primaryEqualityKey(FieldValue.Date(PartialDate(2026))), primaryEqualityKey(FieldValue.Dates(listOf(PartialDate(2026)))))
        assertNotEquals(primaryEqualityKey(FieldValue.Choice("id-a")), primaryEqualityKey(FieldValue.Choice("id-b")))
        assertNotEquals(primaryEqualityKey(FieldValue.Choice("canceled")), primaryEqualityKey(FieldValue.Choice("completed")))
        assertNull(primaryEqualityKey(null))
        assertNull(primaryEqualityKey(FieldValue.Text(" \n ")))
        assertNull(primaryEqualityKey(FieldValue.Dates(emptyList())))
        assertNull(primaryEqualityKey(FieldValue.Periods(emptyList())))
    }

    @Test fun typedPrimaryDeterminesTieOrderAndEmptyGroupRegardlessOfSortDirection() {
        val rows = listOf(
            BrowsableCard("ten", "10", FieldValue.Text("same"), FieldValue.Numbers(BigDecimal.TEN)),
            BrowsableCard("two", "2", FieldValue.Text("same"), FieldValue.Numbers(BigDecimal("2"))),
            BrowsableCard("hundred", "100", null, FieldValue.Numbers(BigDecimal("100"))),
            BrowsableCard("three", "3", null, FieldValue.Numbers(BigDecimal("3"))),
            BrowsableCard("empty", "", null, null))
        for (descending in listOf(false, true)) {
            assertEquals(listOf("ten", "two", "hundred", "three", "empty"),
                CardBrowsing.ordered(rows, "", descending, primaryType = FieldType.NUMBER).map { it.id })
        }
        val rated = listOf(BrowsableCard("a", "S", null, FieldValue.Choice("s")),
            BrowsableCard("b", "A", null, FieldValue.Choice("a")), BrowsableCard("c", "", null, null))
        assertEquals(listOf("a", "b", "c"), CardBrowsing.ordered(rated, "", true,
            mapOf("s" to 0, "a" to 1), primaryType = FieldType.CHOICE).map { it.id })
    }

    @Test fun snapshotUsesTypedValuesAndSearchesChoiceLabelsInsteadOfIds() {
        val snapshot = CollectionSnapshot(CollectionEntity("c", "Films", "films", sortFieldId = "r"),
            listOf(FieldEntity("r", "c", "Rating", "rating", "CHOICE", 0, true, true),
                FieldEntity("n", "c", "Number", "number", "NUMBER", 1, true)),
            listOf(CardEntity("filled", "c"), CardEntity("empty", "c"), CardEntity("other", "c")),
            listOf(FieldValueEntity("filled", "r", "c", choiceOptionId = "uuid-1"),
                FieldValueEntity("other", "r", "c", choiceOptionId = "uuid-1"),
                FieldValueEntity("empty", "n", "c", numberValue = "0")),
            listOf(ChoiceOptionEntity("uuid-1", "r", "Excellent", "excellent", 0)))
        assertEquals("uuid-1", snapshot.cardDraft("filled")["r"])
        assertEquals("", snapshot.cardDraft("empty")["r"])
        assertEquals(2, snapshot.primaryDuplicateCount(null, FieldValue.Choice("uuid-1")))
        assertEquals(1, snapshot.primaryDuplicateCount("filled", FieldValue.Choice("uuid-1")))
        assertEquals(0, snapshot.primaryDuplicateCount(null, null))
        assertEquals(listOf("filled", "other"), snapshot.browseCards("excellent").map { it.id })
        assertTrue(snapshot.browseCards("uuid-1").isEmpty())
        assertEquals(listOf("filled", "other", "empty"), snapshot.browseCards("").map { it.id })
    }
}
