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
        assertEquals(primaryEqualityKey(CardValueDraft.parse(FieldType.DATE, "2026")), primaryEqualityKey(FieldValue.Dates(listOf(PartialDate(2026)))))
        assertNotEquals(primaryEqualityKey(FieldValue.Choice("id-a")), primaryEqualityKey(FieldValue.Choice("id-b")))
        assertNotEquals(primaryEqualityKey(FieldValue.Choice("canceled")), primaryEqualityKey(FieldValue.Choice("completed")))
        assertNull(primaryEqualityKey(null))
        assertNull(primaryEqualityKey(FieldValue.Text(" \n ")))
        assertNull(primaryEqualityKey(FieldValue.Dates(emptyList())))
        assertNull(primaryEqualityKey(FieldValue.Periods(emptyList())))
        assertNull(primaryEqualityKey(FieldValue.Durations(emptyList())))
    }

    @Test fun acceptedPrimaryDuplicatesStayNeutralUntilTheTypedValueChanges() {
        data class Example(val type: FieldType, val original: String, val equivalent: String,
            val otherDuplicate: String, val unique: String)
        val examples = listOf(
            Example(FieldType.TEXT, "Existing", " existing ", "Other", "Unique"),
            Example(FieldType.LONG_TEXT, "Line 1\nLine 2", "LINE 1\nLINE 2", "Other\nnote", "Unique"),
            Example(FieldType.NUMBER, "1/2\n3", "3\n1/2", "2", "7/9"),
            Example(FieldType.DATE, "2026,2025", "2025,2026", "@3/15/30", "@5/42"),
            Example(FieldType.PERIOD, "2020:2021,2022:2023", "2022:2023,2020:2021", "2024:2025", "2027:2028"),
            Example(FieldType.DURATION, "::::90:,:::::0", ":::::0,::::90:", ":::1:30:", "::5:::"),
            Example(FieldType.CHOICE, "a", "a", "b", "c"),
            Example(FieldType.TAGS, "Com\ncom", "com\nCom", "Comedy", "Unique"),
            Example(FieldType.IMAGES, listOf("a".repeat(64), "b".repeat(64)).joinToString(","),
                listOf("b".repeat(64), "a".repeat(64)).joinToString(","), "c".repeat(64), "d".repeat(64)))
        assertEquals(FieldType.selectable.toSet(), examples.map { it.type }.toSet())
        for (example in examples) {
            fun parsed(raw: String) = CardValueDraft.parse(example.type, raw)
            fun stored(card: String, raw: String): FieldValueEntity = when (example.type) {
                FieldType.NUMBER -> FieldValueEntity(card, "p", "c",
                    numberValue = NumberValues.encode((parsed(raw) as FieldValue.Numbers).values))
                FieldType.CHOICE -> FieldValueEntity(card, "p", "c", choiceOptionId = raw)
                else -> FieldValueEntity(card, "p", "c", textValue = raw)
            }
            val snapshot = CollectionSnapshot(CollectionEntity("c", "Collection", "collection"),
                listOf(FieldEntity("p", "c", "Primary", "primary", example.type.name, 0, true, true),
                    FieldEntity("note", "c", "Note", "note", "TEXT", 1, true)),
                listOf("editing", "same", "other1", "other2", "missing").map { CardEntity(it, "c") },
                listOf(stored("editing", example.original), stored("same", example.original),
                    stored("other1", example.otherDuplicate), stored("other2", example.otherDuplicate),
                    FieldValueEntity("missing", "note", "c", textValue = "Has other content")),
                if (example.type == FieldType.CHOICE) listOf("a", "b", "c").mapIndexed { i, id ->
                    ChoiceOptionEntity(id, "p", id, id, i)
                } else emptyList())
            val original = parsed(example.original)
            val equivalent = parsed(example.equivalent)
            val other = parsed(example.otherDuplicate)
            val unique = parsed(example.unique)
            assertEquals(1, snapshot.primaryDuplicateCount("editing", original))
            assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", original))
            assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", equivalent))
            assertEquals(2, snapshot.newPrimaryDuplicateCount("editing", other))
            assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", unique))
            assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", null))
            assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", original)) // Reverted.
            assertEquals(2, snapshot.newPrimaryDuplicateCount(null, original))
            assertEquals(2, snapshot.newPrimaryDuplicateCount("missing", original))
            assertEquals(0, snapshot.newPrimaryDuplicateCount(null, null))
        }
    }

    @Test fun distinctRepresentationsHaveIndependentDuplicateWarningsAndDefaultPrimaryTieOrder() {
        val labels = mapOf("editing" to "2/4", "same" to "2/4", "half" to "1/2", "decimal" to "0.5")
        val snapshot = CollectionSnapshot(CollectionEntity("c", "Numbers", "numbers"),
            listOf(FieldEntity("p", "c", "Number", "number", "NUMBER", 0, true, true)),
            labels.keys.map { CardEntity(it, "c") },
            labels.map { (id, value) -> FieldValueEntity(id, "p", "c", numberValue = value) }, emptyList())
        fun value(raw: String) = CardValueDraft.parse(FieldType.NUMBER, raw)
        for (raw in listOf("1/2", "0.5")) {
            assertEquals(1, snapshot.primaryDuplicateCount(null, value(raw)))
            assertEquals(1, snapshot.newPrimaryDuplicateCount("editing", value(raw)))
        }
        assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", value("2/4")))
        assertEquals(0, snapshot.newPrimaryDuplicateCount("editing", value("3/6")))
        assertEquals(2, snapshot.newPrimaryDuplicateCount(null, value("2/4")))
        assertEquals(1, snapshot.newPrimaryDuplicateCount("editing", value("0.50")))
        val rows = labels.map { (id, raw) -> BrowsableCard(id, raw, null, value(raw)) }
        for (descending in listOf(false, true)) {
            assertEquals(listOf("decimal", "half", "editing", "same"),
                CardBrowsing.ordered(rows, descending, primaryType = FieldType.NUMBER).map { it.id })
        }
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
                CardBrowsing.ordered(rows, descending, primaryType = FieldType.NUMBER).map { it.id })
        }
        val rated = listOf(BrowsableCard("a", "S", null, FieldValue.Choice("s")),
            BrowsableCard("b", "A", null, FieldValue.Choice("a")), BrowsableCard("c", "", null, null))
        assertEquals(listOf("a", "b", "c"), CardBrowsing.ordered(rated, true,
            mapOf("s" to 0, "a" to 1), primaryType = FieldType.CHOICE).map { it.id })
    }

    @Test fun snapshotUsesTypedValuesAndSearchesSelectedChoiceIds() {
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
        fun browse(criteria: Map<String, SearchCriterion>) = snapshot.advancedBrowse("r", false,
            SortOptions.initial(FieldType.CHOICE), criteria, java.time.LocalDateTime.of(2026, 1, 1, 0, 0)).cards.map { it.id }
        assertEquals(listOf("filled", "other"), browse(mapOf("r" to SearchCriterion.Choices(setOf("uuid-1")))))
        assertTrue(snapshot.sanitizedSearch(mapOf("r" to SearchCriterion.Choices(setOf("Excellent")))).isEmpty())
        assertEquals(listOf("filled", "other", "empty"), browse(emptyMap()))
    }
}
