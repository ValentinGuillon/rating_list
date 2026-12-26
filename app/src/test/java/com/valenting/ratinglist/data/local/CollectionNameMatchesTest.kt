package com.valenting.ratinglist.data.local

import org.junit.Assert.*
import org.junit.Test

class CollectionNameMatchesTest {
    private val collections = listOf(
        CollectionSummary("own", "Anime", "anime", false, 1),
        CollectionSummary("active", "ANIME", "anime", false, 4),
        CollectionSummary("archived", "Anime", "anime", true, 6),
        CollectionSummary("other", "Films", "films", false, 8),
        CollectionSummary("old", "Series", "series", true, 3),
    )

    @Test fun existingNormalizedNameIsAlreadyAccepted() {
        for (name in listOf("Anime", "ANIME", " anime ")) {
            assertTrue(collections.matchingCollectionNames(name, "own", "Anime").isEmpty())
        }
        assertTrue(collections.matchingCollectionNames(" ", "own", "Anime").isEmpty())
    }

    @Test fun creationStillFindsActiveAndArchivedMatches() {
        assertEquals(listOf("own", "active", "archived"), collections.matchingCollectionNames(" ANIME ").map { it.id })
        assertTrue(collections.matchingCollectionNames("unknown").isEmpty())
    }

    @Test fun changedNameFindsAllMatchingRecordsWithoutChangingThem() {
        assertEquals(listOf("other"), collections.matchingCollectionNames("Films", "own", "Anime").map { it.id })
        val archived = collections.matchingCollectionNames("SERIES", "own", "Anime").single()
        assertEquals("old", archived.id)
        assertTrue(archived.archived)
        assertEquals(3, archived.cardCount)
        assertEquals(listOf("active", "archived"), collections.matchingCollectionNames("Anime", "own", "Documentaries").map { it.id })
    }
}
