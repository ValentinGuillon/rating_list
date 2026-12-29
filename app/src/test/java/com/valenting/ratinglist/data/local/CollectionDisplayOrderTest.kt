package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.moveCollection
import org.junit.Assert.*
import org.junit.Test

class CollectionDisplayOrderTest {
    private val active = listOf(
        CollectionEntity("a", "Same", "same", creationOrder = 1),
        CollectionEntity("b", "Same", "same", creationOrder = 4),
        CollectionEntity("c", "Third", "third", creationOrder = 9),
    )
    private val ids = active.map { it.id }

    @Test fun adjacentMovesFollowIdsAndRespectBoundaries() {
        assertEquals(listOf("b", "a", "c"), moveCollection(ids, "b", -1))
        assertEquals(listOf("a", "c", "b"), moveCollection(ids, "b", 1))
        assertEquals(ids, moveCollection(ids, "a", -1))
        assertEquals(ids, moveCollection(ids, "c", 1))
        assertEquals(ids, moveCollection(ids, "unknown", 1))
        assertEquals(emptyList<String>(), moveCollection(emptyList(), "a", -1))
        assertEquals(ids, moveCollection(moveCollection(ids, "b", 1), "b", -1))
        assertEquals(listOf("a", "b", "c"), ids)
    }

    @Test fun activeSlotsArePermutedAndUnchangedSlotsAreNotWritten() {
        assertEquals(mapOf("c" to 1L, "a" to 4L, "b" to 9L), collectionOrderUpdates(active, ids, listOf("c", "a", "b")))
        assertEquals(mapOf("b" to 1L, "a" to 4L), collectionOrderUpdates(active, ids, listOf("b", "a", "c")))
        assertTrue(collectionOrderUpdates(active, ids, ids).isEmpty())
        assertTrue(collectionOrderUpdates(emptyList(), emptyList(), emptyList()).isEmpty())
    }

    @Test fun malformedOrStaleOrdersAreRejected() {
        fun rejects(block: () -> Unit) {
            try { block(); fail("Invalid collection order accepted") }
            catch (_: IllegalArgumentException) { }
        }
        rejects { collectionOrderUpdates(active, ids, listOf("a", "a", "c")) }
        rejects { collectionOrderUpdates(active, ids, listOf("a", "c")) }
        rejects { collectionOrderUpdates(active, ids, listOf("a", "b", "d")) }
        rejects { collectionOrderUpdates(active, ids.reversed(), ids) }
        rejects { collectionOrderUpdates(active.dropLast(1), ids, ids.reversed()) }
        rejects { collectionOrderUpdates(active.map { it.copy(archived = true) }, ids, ids) }
        rejects { moveCollection(ids, "a", 0) }
    }
}
