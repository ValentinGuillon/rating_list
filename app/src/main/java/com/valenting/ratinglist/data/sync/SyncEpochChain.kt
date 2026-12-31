package com.valenting.ratinglist.data.sync

import java.util.Collections

/** Verified causal history of the current content generation. A different
 * generation is adopted only through the accepted compact authority handoff,
 * never by joining independent historical graphs or replaying old proposals. */
internal class SyncEpochChain private constructor(val origin: SyncScope, val activeHistory: List<SyncCommit>) {
    val activeScope: SyncScope get() = origin
    val requiredImageHashes: Set<String> get() = Collections.unmodifiableSet(buildSet {
        activeHistory.forEach { addAll(it.content.imageHashes) }
    })

    /** A materialized head, not a local applied-state or publication receipt. */
    fun readyHead(): SyncCommit? {
        val plan = SyncHistory.plan(origin, activeHistory) as? SyncPlan.Ready ?: return null
        return plan.commit.takeUnless { plan.newCommit }
    }

    /** Extend the exact already verified history, including every known commit. */
    internal fun withActiveHistory(active: Collection<SyncCommit>): SyncEpochChain =
        verify(origin, active).also { it.requireExtends(this) }

    internal fun requireExtends(known: SyncEpochChain) {
        require(origin == known.origin) { "Different content generation" }
        val observed = activeHistory.associateBy { it.id }
        require(known.activeHistory.all { observed[it.id] == it }) { "Missing known epoch commit" }
    }

    companion object {
        fun verify(origin: SyncScope, history: Collection<SyncCommit>): SyncEpochChain {
            require(history.size <= SyncGraph.MAX_OBSERVATIONS && SyncHistory.plan(origin, history) !is SyncPlan.Blocked) { "Invalid epoch history" }
            val canonical = frozen(history.distinctBy { it.id }.sortedBy { it.id })
            require(syncHistoryWithinBudget(canonical)) { "Origin history limit" }
            return SyncEpochChain(origin, canonical)
        }
    }
}
