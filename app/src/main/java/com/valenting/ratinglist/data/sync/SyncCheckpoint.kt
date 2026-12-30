package com.valenting.ratinglist.data.sync

import java.util.Collections

/** Eligibility only, NOT an epoch switch, a global lock, a remote receipt or
 * permission to discard any local/remote data. A later transport must verify
 * archival durability, competing epoch proposals and late old-epoch writes.
 * Complete original history is still required to validate this proposal. */
internal class SyncCheckpoint private constructor(
    val predecessor: SyncCommit,
    val successorRoot: SyncCommit,
    private val coveredIds: Set<String>,
) {
    enum class ReplicaAssessment { COVERED_HISTORY, RECOVERY_REQUIRED }

    /** A clean stale replica may eventually join the successor if every
     * locally known commit is proven covered by this predecessor. Equal
     * contents alone are insufficient, and a deferred live tail is never
     * covered. This is a conservative classification, not a join action. */
    fun assessReplica(localHistory: Collection<SyncCommit>, appliedId: String,
        hasDeferredLocal: Boolean): ReplicaAssessment {
        if (hasDeferredLocal || localHistory.any { it.id !in coveredIds } ||
            SyncHistory.plan(predecessor.scope, localHistory, setOf(appliedId)) is SyncPlan.Blocked)
            return ReplicaAssessment.RECOVERY_REQUIRED
        return ReplicaAssessment.COVERED_HISTORY
    }

    companion object {
        /** A checkpoint must contain the EXACT durable, applied, fully
         * verified head and no unresolved frontier or unpublished live tail.
         * verifiedIds are supplied by the already verified journal, not by
         * remote properties or timestamps. No assumption of global quiescence. */
        fun prepare(scope: SyncScope, history: Collection<SyncCommit>, appliedId: String,
            verifiedIds: Set<String>, hasDeferredLocal: Boolean, successorEpochId: String): SyncCheckpoint? {
            // The standalone entry point has no earlier proof evidence.
            if (hasDeferredLocal || history.any { it.kind == SyncCommitKind.RECOVERY }) return null
            return prepareVerified(scope, history, appliedId, verifiedIds, successorEpochId)
        }

        /** Only a fully verified prefix may authorize a checkpoint containing
         * recovery commits. No caller-supplied boolean can bypass provenance. */
        internal fun prepareFollowing(prefix: SyncEpochChain, appliedId: String,
            successorEpochId: String): SyncCheckpoint? {
            val covered = prefix.checkpointAncestry(appliedId) ?: return null
            val predecessor = covered.first { it.id == appliedId }
            if (SyncEpochLink.from(predecessor).successor.epochId != successorEpochId) return null
            return prepareVerified(prefix.activeScope, covered, appliedId,
                covered.map { it.id }.toSet(), successorEpochId)
        }

        private fun prepareVerified(scope: SyncScope, history: Collection<SyncCommit>, appliedId: String,
            verifiedIds: Set<String>, successorEpochId: String): SyncCheckpoint? {
            val nextScope = SyncScope(scope.profileId, successorEpochId)
            if (nextScope == scope) return null
            val plan = SyncHistory.plan(scope, history, setOf(appliedId)) as? SyncPlan.Ready ?: return null
            if (plan.newCommit || plan.commit.id != appliedId) return null
            val known = history.map { it.id }.toSet()
            if (known != verifiedIds) return null
            return SyncCheckpoint(plan.commit, SyncCommit.create(nextScope, emptyList(), plan.commit.content),
                Collections.unmodifiableSet(known))
        }
    }
}
