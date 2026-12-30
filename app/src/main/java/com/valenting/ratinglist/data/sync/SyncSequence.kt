package com.valenting.ratinglist.data.sync

import java.util.PriorityQueue

/** Merge the order of distinct, stable entry identities. Membership and payload
 * reconciliation happen separately. Never infer a move from a changed index
 * alone: removing/inserting a neighbor shifts indices without reordering.
 *
 * Keep a single agreed change to the relative order of surviving old IDs. New
 * IDs keep their branch's placement and relative order, with stable-ID ties for
 * independent additions in the same gap. Reject conflicting reorderings,
 * moving a concurrently removed ID, and additions anchored to a competing
 * old order. Linear graph size, no all-pairs order constraints. */
internal object SyncSequence {
    fun merge(base: List<String>, tips: List<List<String>>, members: Set<String>): List<String>? {
        require(base.distinct().size == base.size && tips.all { it.distinct().size == it.size })
        require((base + tips.flatten()).toSet().containsAll(members))
        val baseIndex = base.withIndex().associate { it.value to it.index }
        val old = base.filter { it in members }
        val oldSet = old.toHashSet()
        val removed = baseIndex.keys - members
        val projected = tips.map { branch ->
            // A deletion on one branch must not erase a concurrent deliberate
            // change in relative order involving the deleted ID on another.
            if (removed.isNotEmpty() && movesRemoved(branch, baseIndex, removed)) return null
            branch.filter { it in members }
        }
        val oldOrders = projected.map { it.filter { id -> id in oldSet } }
        // If membership is reconciled by three-way identity, a surviving base
        // ID occurs in every branch. Otherwise we cannot establish its anchors.
        if (oldOrders.any { it.size != old.size }) return null
        val changedOrders = oldOrders.filter { it != old }.distinct()
        if (changedOrders.size > 1) return null
        val order = changedOrders.singleOrNull() ?: old
        if (projected.indices.any { i -> oldOrders[i] != order && projected[i].any { it !in oldSet } }) return null

        val edges = members.associateWith { mutableSetOf<String>() }
        val incoming = members.associateWith { 0 }.toMutableMap()
        fun edge(a: String, b: String) {
            if (edges.getValue(a).add(b)) incoming[b] = incoming.getValue(b) + 1
        }
        order.zipWithNext(::edge)
        for (branch in projected) for (i in 1 until branch.size) {
            val a = branch[i - 1]; val b = branch[i]
            if (a !in oldSet || b !in oldSet) edge(a, b)
        }
        val ready = PriorityQueue<String>().apply { addAll(incoming.filterValues { it == 0 }.keys) }
        val result = mutableListOf<String>()
        while (ready.isNotEmpty()) {
            val next = ready.remove()
            result += next
            for (after in edges.getValue(next)) {
                val count = incoming.getValue(after) - 1
                incoming[after] = count
                if (count == 0) ready.add(after)
            }
        }
        return result.takeIf { it.size == members.size }
    }

    private fun movesRemoved(branch: List<String>, baseIndex: Map<String, Int>, removed: Set<String>): Boolean {
        val existing = branch.filter { it in baseIndex }
        var highest = -1
        for (id in existing) {
            val index = baseIndex.getValue(id)
            if (id in removed && index < highest) return true
            highest = maxOf(highest, index)
        }
        var lowest = Int.MAX_VALUE
        for (id in existing.asReversed()) {
            val index = baseIndex.getValue(id)
            if (id in removed && index > lowest) return true
            lowest = minOf(lowest, index)
        }
        return false
    }
}
