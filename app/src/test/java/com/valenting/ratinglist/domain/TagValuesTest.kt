package com.valenting.ratinglist.domain

import com.valenting.ratinglist.data.local.*
import org.junit.Assert.*
import org.junit.Test

class TagValuesTest {
    private val now = java.time.LocalDateTime.of(2026, 1, 1, 0, 0)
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

    @Test fun primaryEqualityIgnoresOrderButSavedValuesDoNot() {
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
        assertEquals(listOf("one", "two", "four", "three"), CardBrowsing.ordered(rows, false).map { it.id })
        assertEquals(listOf("two", "one", "four", "three"), CardBrowsing.ordered(rows, false, options = SortOptions(EntryOrder.FIRST)).map { it.id })
        assertEquals(listOf("four", "two", "one", "three"), CardBrowsing.ordered(rows, true).map { it.id })

        val selected = rows.filter { SearchCriterion.Tags(setOf("Action", "Drama")).matches(it.value, now) }
        assertEquals(listOf("one", "two"), CardBrowsing.ordered(selected, false).map { it.id })
        assertEquals(listOf("one"), CardBrowsing.ordered(selected.filter { SearchCriterion.Text("zulu").matches(it.primaryValue, now) }, false).map { it.id })
    }

    @Test fun anyAndAllFiltersRespectExactCaseAndPermitAdditionalTags() {
        val rows = listOf(
            BrowsableCard("both", "Both", FieldValue.Tags(listOf("Com", "com", "Comedy"))),
            BrowsableCard("one", "Upper", FieldValue.Tags(listOf("Com"))),
            BrowsableCard("two", "Lower", FieldValue.Tags(listOf("com"))),
            BrowsableCard("other", "Other", FieldValue.Tags(listOf("Comedy"))),
            BrowsableCard("missing", "Missing", null))
        val selected = setOf("Com", "com")
        fun matching(criterion: SearchCriterion.Tags, reverse: Boolean) = CardBrowsing.ordered(
            rows.filter { criterion.matches(it.value, now) }, reverse).map { it.id }
        for (requireAll in listOf(false, true)) {
            val criterion = SearchCriterion.Tags(selected, requireAll)
            val token = SearchCodec.encode(mapOf("tags" to criterion))
            assertEquals(mapOf("tags" to criterion), SearchCodec.decode(token))
        }
        for (reverse in listOf(false, true)) {
            assertEquals(setOf("both", "one", "two"), matching(SearchCriterion.Tags(selected), reverse).toSet())
            assertEquals(listOf("both"), matching(SearchCriterion.Tags(selected, true), reverse))
            assertEquals(setOf("both", "one"), matching(SearchCriterion.Tags(setOf("Com")), reverse).toSet())
            assertEquals(rows.size, matching(SearchCriterion.Tags(emptySet(), true), reverse).size)
        }
    }

    @Test fun snapshotVocabularyAndSearchUseExactFieldScopedLabels() {
        val p = FieldEntity("p", "c", "Tags", "tags", "TAGS", 0, true, true)
        val other = p.copy(id = "other", position = 1, isPrimary = false)
        val archived = other.copy(id = "archive", position = 2, archived = true)
        val s = CollectionSnapshot(CollectionEntity("c", "Test", "test", sortFieldId = "p", searchCriteria = SearchCodec.encode(mapOf("p" to SearchCriterion.Tags(setOf("Café"))))), listOf(p, other, archived),
            listOf(CardEntity("a", "c"), CardEntity("b", "c")),
            listOf(FieldValueEntity("a", "p", "c", textValue = "Café\nDrama"), FieldValueEntity("b", "p", "c", textValue = "Café"),
                FieldValueEntity("a", "other", "c", textValue = "café\nUnique"), FieldValueEntity("b", "archive", "c", textValue = "Hidden")), emptyList())
        assertEquals(listOf("Café", "Drama"), s.tagVocabulary("p"))
        assertEquals(listOf("café", "Unique"), s.tagVocabulary("other"))
        assertEquals(listOf("Hidden"), s.tagVocabulary("archive"))
        assertEquals(mapOf("p" to SearchCriterion.Tags(setOf("Café"))), s.savedSearch())
        fun browse(criteria: Map<String, SearchCriterion>) = s.advancedBrowse("p", false, SortOptions.initial(FieldType.TAGS), criteria, now).cards.map { it.id }
        assertEquals(listOf("a"), browse(mapOf("p" to SearchCriterion.Tags(setOf("Café", "Drama"), true))))
        assertEquals(listOf("a"), browse(s.savedSearch() + ("other" to SearchCriterion.Tags(setOf("Unique")))))
        assertTrue(s.sanitizedSearch(mapOf("p" to SearchCriterion.Tags(setOf("café", "Unique")))).isEmpty())
        assertTrue(s.sanitizedSearch(mapOf("archive" to SearchCriterion.Tags(setOf("Hidden")))).isEmpty())
        assertEquals("Café\nDrama", s.cardDraft("a")["p"])
        assertEquals(2, browse(s.savedSearch()).size)
    }
}
