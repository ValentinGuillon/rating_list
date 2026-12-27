package com.valenting.ratinglist.domain

import com.valenting.ratinglist.data.local.*
import org.junit.Assert.*
import org.junit.Test

class TagValuesTest {
    @Test fun encodingPreservesOrderPunctuationAndUnicode() {
        val labels = listOf("  Café, Paris  ", "A; B", "日本語", "Sci-fi")
        val raw = TagValues.encode(labels)
        assertEquals("Café, Paris\nA; B\n日本語\nSci-fi", raw)
        assertEquals(listOf("Café, Paris", "A; B", "日本語", "Sci-fi"), TagValues.decode(raw))
        val parsed = CardValueDraft.parse(FieldType.TAGS, raw) as FieldValue.Tags
        assertEquals(listOf("Café, Paris", "A; B", "日本語", "Sci-fi"), parsed.values)
        assertTrue(TagValues.decode("").isEmpty())
        assertNull(CardValueDraft.parse(FieldType.TAGS, ""))
        assertEquals("Café", TagValues.encode(listOf("Cafe\u0301")))
    }

    @Test fun rejectsEmptyDuplicateAndNoncanonicalTags() {
        for (labels in listOf(listOf(""), listOf("  "), listOf("A", "A"), listOf("É", "E\u0301"), listOf("A\nB"), listOf("A\rB")))
            assertTrue(runCatching { TagValues.encode(labels) }.isFailure)
        for (raw in listOf(" A", "A\n", "A\n\nB", "A\nA", "Cafe\u0301"))
            assertTrue(runCatching { TagValues.decode(raw) }.isFailure)
        assertFalse(CardValueDraft.valid(FieldType.TAGS, "A\nA"))
        assertEquals(listOf("A", "a"), TagValues.decode("A\na"))
    }

    @Test fun suggestionsPrioritizeExactThenPrefixThenSubstringWithoutFuzzyReuse() {
        val vocabulary = listOf("Superhero", "Heroine", "Hero", "Antihero", "Café", "Horror")
        assertEquals(listOf("Hero", "Heroine", "Antihero", "Superhero"), TagValues.suggestions("HERO", vocabulary))
        assertEquals(listOf("Heroine", "Antihero", "Superhero"), TagValues.suggestions("hero", vocabulary, setOf("Hero")))
        assertEquals(listOf("Café"), TagValues.suggestions("cafe", vocabulary))
        assertEquals(listOf("Com", "Comedy"), TagValues.suggestions("com", listOf("Comedy", "Horror", "Com")))
        assertEquals("com", TagValues.key("com"))
        assertEquals(listOf("com", "Com", "Comedy"), TagValues.suggestions("com", listOf("Comedy", "Com", "com")))
        assertEquals(listOf("Com", "Comedy"), TagValues.suggestions("com", listOf("Comedy", "Com", "com"), setOf("com")))
        assertEquals(listOf("Com", "com", "Comedy"), TagValues.vocabulary(listOf("Comedy", "Com", "com", "Com")))
    }

    @Test fun filtersAreCanonicalAndPrimaryEqualityIgnoresOrderButSavedValuesDoNot() {
        assertEquals("\nANY\nComedy\nHORROR", TagValues.filterToken(setOf("HORROR", "Comedy")))
        assertEquals(setOf("Comedy", "HORROR"), TagValues.filterKeys("\nANY\nComedy\nHORROR"))
        assertNull(TagValues.filterToken(emptySet()))
        assertNull(TagValues.filterToken(emptySet(), requireAll = true))
        assertEquals(setOf("Horror"), TagValues.filterKeys("\nANY\nHorror"))
        assertTrue(runCatching { TagValues.filterKeys("\nANY\nhorror\ncomedy") }.isFailure)
        val a = FieldValue.Tags(listOf("Horror", "Comedy"))
        val b = FieldValue.Tags(listOf("Comedy", "Horror"))
        assertEquals(primaryEqualityKey(a), primaryEqualityKey(b))
        assertNotEquals(primaryEqualityKey(a), primaryEqualityKey(FieldValue.Tags(listOf("Comedy", "horror"))))
        assertTrue(a != b)
        assertNull(primaryEqualityKey(FieldValue.Tags(emptyList())))
    }

    @Test fun sortingDefaultsToAlphabeticallyFirstTagAndSupportsEnteredFirstWithMissingLast() {
        val rows = listOf(BrowsableCard("one", "Zulu", FieldValue.Tags(listOf("Horror", "Action"))),
            BrowsableCard("two", "Alpha", FieldValue.Tags(listOf("Comedy", "Drama"))),
            BrowsableCard("three", "Beta", null), BrowsableCard("four", "Other", FieldValue.Tags(listOf("Thriller"))))
        assertEquals(listOf("one", "two", "four", "three"), CardBrowsing.ordered(rows, "", false).map { it.id })
        assertEquals(listOf("two", "one", "four", "three"), CardBrowsing.ordered(rows, "", false, options = SortOptions(EntryOrder.FIRST)).map { it.id })
        assertEquals(listOf("four", "two", "one", "three"), CardBrowsing.ordered(rows, "", true).map { it.id })
        assertEquals(3, CardBrowsing.filledCount(rows))
        assertEquals(listOf("one", "two"), CardBrowsing.ordered(rows, "", false, tagFilter = setOf("Action", "Drama")).map { it.id })
        assertEquals(listOf("one"), CardBrowsing.ordered(rows, "zulu", false, tagFilter = setOf("Action", "Drama")).map { it.id })
    }

    @Test fun anyAndAllFiltersRespectExactCaseAndPermitAdditionalTags() {
        val rows = listOf(
            BrowsableCard("both", "Both", FieldValue.Tags(listOf("Com", "com", "Comedy"))),
            BrowsableCard("one", "Upper", FieldValue.Tags(listOf("Com"))),
            BrowsableCard("two", "Lower", FieldValue.Tags(listOf("com"))),
            BrowsableCard("other", "Other", FieldValue.Tags(listOf("Comedy"))),
            BrowsableCard("missing", "Missing", null))
        val selected = setOf("Com", "com")
        val any = TagValues.filterToken(selected)
        val all = TagValues.filterToken(selected, true)
        assertEquals("\nANY\nCom\ncom", any)
        assertEquals("\nALL\nCom\ncom", all)
        assertFalse(TagValues.filterRequiresAll(any))
        assertTrue(TagValues.filterRequiresAll(all))
        assertEquals(selected, TagValues.filterKeys(all))
        for (bad in listOf("\n", "\nANY\n", "\nALL\n\nCom", "\nALL\ncom\nCom", "\nALL\nCom\nCom", "com"))
            assertTrue(runCatching { TagValues.filterKeys(bad) }.isFailure)
        for (reverse in listOf(false, true)) {
            assertEquals(setOf("both", "one", "two"), CardBrowsing.ordered(rows, "", reverse, tagFilter = selected).map { it.id }.toSet())
            assertEquals(listOf("both"), CardBrowsing.ordered(rows, "", reverse, tagFilter = selected, requireAllTags = true).map { it.id })
            assertEquals(setOf("both", "one"), CardBrowsing.ordered(rows, "", reverse, tagFilter = setOf("Com")).map { it.id }.toSet())
            assertEquals(rows.size, CardBrowsing.ordered(rows, "", reverse, requireAllTags = true).size)
        }
        assertTrue(CardBrowsing.ordered(rows, "Upper", false, tagFilter = selected, requireAllTags = true).isEmpty())
    }

    @Test fun snapshotVocabularyIsScopedByFieldAndSearchUsesVisiblePrimaryLabels() {
        val p = FieldEntity("p", "c", "Tags", "tags", "TAGS", 0, true, true)
        val other = p.copy(id = "other", position = 1, isPrimary = false)
        val archived = other.copy(id = "archive", position = 2, archived = true)
        val s = CollectionSnapshot(CollectionEntity("c", "Test", "test", sortFieldId = "p", sortTagKeys = TagValues.filterToken(setOf("Café"))), listOf(p, other, archived),
            listOf(CardEntity("a", "c"), CardEntity("b", "c")),
            listOf(FieldValueEntity("a", "p", "c", textValue = "Café\nDrama"), FieldValueEntity("b", "p", "c", textValue = "Café"),
                FieldValueEntity("a", "other", "c", textValue = "café\nUnique"), FieldValueEntity("b", "archive", "c", textValue = "Hidden")), emptyList())
        assertEquals(listOf("Café", "Drama"), s.tagVocabulary("p"))
        assertEquals(listOf("café", "Unique"), s.tagVocabulary("other"))
        assertEquals(listOf("Hidden"), s.tagVocabulary("archive"))
        assertEquals(setOf("Café"), s.tagFilter())
        assertEquals(listOf("a"), s.browseCards("drama").map { it.id })
        assertEquals(emptyList<CardEntity>(), s.browseCards("Unique"))
        assertEquals("Café\nDrama", s.cardDraft("a")["p"])
        val all = s.copy(collection = s.collection.copy(sortTagKeys = TagValues.filterToken(setOf("Café", "Drama"), true)))
        assertEquals(listOf("a"), all.browseCards("").map { it.id })
        assertEquals("\nALL\nCafé\nDrama", all.sortFilterToken())
        assertTrue(all.tagFilterRequiresAll())
        // Old case-folded R1 selections cannot become active if a matching spelling is later added.
        val obsolete = s.copy(collection = s.collection.copy(sortTagKeys = "café"),
            values = s.values.map { if (it.cardId == "b" && it.fieldId == "p") it.copy(textValue = "café") else it })
        assertTrue(obsolete.tagFilter().isEmpty())
        assertNull(obsolete.sortFilterToken())
        assertEquals(2, obsolete.browseCards("").size)
    }
}
