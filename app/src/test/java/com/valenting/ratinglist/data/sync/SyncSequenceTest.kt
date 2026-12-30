package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncSequenceTest {
    @Test fun independentAdditionsInSameGapKeepEveryBranchSubsequenceForAllDeliveryOrders() {
        val base = listOf("a","b","c")
        val branches = listOf(listOf("a","x","z","b","c"),listOf("a","y","b","c"),listOf("a","b","q","c"))
        val members = branches.flatten().toSet()
        val expected = listOf("a","x","y","z","b","q","c")
        for (i in branches.indices) for (j in branches.indices) if (i != j) {
            val k = 3-i-j
            val order = SyncSequence.merge(base,listOf(branches[i],branches[j],branches[k]),members)
            assertEquals(expected,order)
            for (branch in branches) assertEquals(branch,order!!.filter { it in branch })
        }
    }

    @Test fun conflictingReordersOrAnchorsReturnNoCandidate() {
        val base = listOf("a","b","c")
        assertNull(SyncSequence.merge(base,listOf(listOf("b","a","c"),listOf("a","c","b")),base.toSet()))
        assertNull(SyncSequence.merge(base,listOf(listOf("b","a","c"),listOf("a","b","x","c")),base.toSet()+"x"))
        assertNull(SyncSequence.merge(base,listOf(listOf("a","x","b","c"),listOf("a","b","x","c")),base.toSet()+"x"))
    }

    @Test fun deletionVsRelativeMoveIsDetectedButIndexShiftIsNotAMove() {
        val base = listOf("a","b","c","d")
        assertNull(SyncSequence.merge(base,listOf(listOf("a","c","d"),listOf("a","c","b","d")),setOf("a","c","d")))
        assertEquals(listOf("a","x","c","d"),SyncSequence.merge(base,listOf(listOf("a","c","d"),listOf("a","b","x","c","d")),setOf("a","x","c","d")))
    }

    @Test fun largeListsHaveLinearSizeOrderingGraphAndNoRecursion() {
        val base = (0 until 20000).map { "old-$it" }
        val a = base + (0 until 1000).map { "left-$it" }
        val b = base + (0 until 1000).map { "right-$it" }
        val out = SyncSequence.merge(base,listOf(a,b),(a+b).toSet())!!
        assertEquals(22000,out.size)
        assertEquals(a,out.filter { it.startsWith("old-") || it.startsWith("left-") })
        assertEquals(b,out.filter { it.startsWith("old-") || it.startsWith("right-") })
    }
}
