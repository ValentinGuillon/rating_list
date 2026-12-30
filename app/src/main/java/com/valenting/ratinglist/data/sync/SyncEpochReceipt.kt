package com.valenting.ratinglist.data.sync

import java.util.UUID

internal class SyncEpochRecoveryRequired : IllegalStateException("Uncovered or competing epoch history requires recovery review")

/** One local, fully covered handoff. This does not claim that old writers
 * have stopped or that a late edit was recovered in the successor. */
internal data class SyncCoveredHandoff(val link: SyncEpochLink, val oldHistory: List<SyncCommit>,
    val successorHistory: List<SyncCommit>, val applied: SyncCommit) {
    val imageHashes: Set<String> get() = buildSet { (oldHistory + successorHistory).forEach { addAll(it.content.imageHashes) } }

    companion object {
        fun prepare(local: SyncJournalSnapshot, observation: SyncEpochObservation.Linked): SyncCoveredHandoff {
            val row = local.enrollment
            val transition = observation.transition
            if (observation.target != SyncRemoteTarget(row.accountId, row.namespace, SyncScope(row.profileId, row.epochId)) ||
                transition.link.source != observation.target.scope) throw SyncJournalStale()
            if (transition.isChainBound || local.localChain != null || local.chainReadFence != null || local.epochReceipt != null || local.handoffObservation != null || local.deferredLocal != null || transition.lateRemoteIds.isNotEmpty() ||
                transition.successorHistory.any { it.kind == SyncCommitKind.RECOVERY })
                throw SyncEpochRecoveryRequired()
            val known = transition.oldHistory.associateBy { it.id }
            // Every local observation and pending edit must be present in
            // the verified covered history. Content equality alone is not proof.
            if (local.commits.any { known[it.id] != it } || local.enrollment.appliedCommitId !in known)
                throw SyncEpochRecoveryRequired()
            val next = SyncHistory.plan(transition.link.successor, transition.successorHistory,
                setOf(transition.link.successorRootId)) as? SyncPlan.Ready ?: throw SyncEpochRecoveryRequired()
            // Do not turn a not-yet-published merge into a verified receipt.
            if (next.newCommit) throw SyncEpochRecoveryRequired()
            return SyncCoveredHandoff(transition.link, transition.oldHistory, transition.successorHistory, next.commit)
        }
    }
}

/** Durable local partition proof, reconstructed on every journal load.
 * Retired IDs remain checked against all successor edits and observations. */
internal data class SyncEpochReceipt(val row: SyncEpochReceiptRow, val oldHistory: List<SyncCommit>) {
    val link: SyncEpochLink get() = SyncEpochLink.decode(row.link.toByteArray(Charsets.US_ASCII))
    private val retiredKeys: Set<SyncEntityKey> by lazy {
        val predecessor = oldHistory.single { it.id == link.predecessorId }
        buildSet { oldHistory.distinctBy { it.content.fingerprint }.forEach { addAll(syncEntityKeys(it.content)) } } - syncEntityKeys(predecessor.content)
    }

    fun requireNoRetiredIds(commits: Collection<SyncCommit>) {
        check(commits.all { commit -> syncEntityKeys(commit.content).none { it in retiredKeys } }) {
            "Successor reintroduces retired entity"
        }
    }

    /** Later observations must still include the exact receipt and complete
     * known old history. NoLink/Competing/late commits cannot be treated as
     * covered. This assessment is not permission to ignore old writers. */
    fun requireStillCovered(observation: SyncEpochObservation) {
        val observed = observation as? SyncEpochObservation.Linked ?: throw SyncEpochRecoveryRequired()
        if (observed.target != SyncRemoteTarget(row.accountId, row.namespace, link.source) ||
            observed.transition.link != link) throw SyncJournalStale()
        val known = observed.transition.oldHistory.associateBy { it.id }
        if (observed.transition.isChainBound || observed.transition.lateRemoteIds.isNotEmpty() || oldHistory.any { known[it.id] != it } ||
            observed.transition.successorHistory.any { it.kind == SyncCommitKind.RECOVERY })
            throw SyncEpochRecoveryRequired()
        val next = SyncHistory.plan(link.successor, observed.transition.successorHistory, setOf(row.successorAppliedId))
        if (next is SyncPlan.Blocked) throw SyncJournalBlocked(next.reason)
    }

    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        fun coveredIds(row: SyncEpochReceiptRow): Set<String> {
            check(row.coveredIds.length in 64..(SyncGraph.MAX_COMMITS * 65 - 1))
            val ids = row.coveredIds.split(',')
            check(ids.size <= SyncGraph.MAX_COMMITS && ids.all(digest::matches) && ids == ids.distinct().sorted())
            return ids.toSet()
        }
        fun verify(row: SyncEpochReceiptRow, enrollment: SyncEnrollmentRow, old: List<SyncCommit>,
            active: List<SyncCommit>, retainedOld: List<SyncCommit> = old): SyncEpochReceipt {
            val link = SyncEpochLink.decode(row.link.toByteArray(Charsets.US_ASCII))
            check(row.singletonId == 1 && row.accountId == enrollment.accountId && row.namespace == enrollment.namespace &&
                row.replicaId == enrollment.replicaId && link.successor == SyncScope(enrollment.profileId, enrollment.epochId) &&
                row.link == link.encode().toString(Charsets.US_ASCII) && row.handoffRevision in 1..enrollment.journalRevision &&
                listOf(row.sourceStateId, row.successorStateId).all { UUID.fromString(it).toString() == it }) { "Invalid epoch receipt" }
            val covered = coveredIds(row)
            check(old.map { it.id }.toSet() == covered && retainedOld.any { it.id == row.sourceAppliedId })
            val checkpoint = checkNotNull(SyncCheckpoint.prepare(link.source, old, link.predecessorId, covered,
                false, link.successor.epochId)) { "Invalid covered epoch history" }
            check(SyncEpochLink.from(checkpoint.predecessor) == link &&
                active.single { it.kind == SyncCommitKind.ROOT } == checkpoint.successorRoot &&
                active.any { it.id == row.successorAppliedId }) { "Invalid successor receipt" }
            // At the handoff revision itself, the receipt and live mapping
            // must agree exactly. Later local/remote edits may advance both.
            if (row.handoffRevision == enrollment.journalRevision) check(row.successorAppliedId == enrollment.appliedCommitId &&
                row.successorStateId == enrollment.appliedStateId)
            val oldApplied = retainedOld.single { it.id == row.sourceAppliedId }
            val nextApplied = active.single { it.id == row.successorAppliedId }
            check((oldApplied.content == nextApplied.content) == (row.sourceStateId == row.successorStateId))
            return SyncEpochReceipt(row, frozen(old.sortedBy { it.id })).also { it.requireNoRetiredIds(active) }
        }
    }
}

/** Post-handoff remote observations must include all known verified active
 * commits and the exact still-covered old epoch. Require the complete new
 * remote graph before applying; do not silently ignore new remote tips. */
internal fun SyncJournalSnapshot.requireCoveredObservation(observation: SyncEpochObservation?,
    incoming: Collection<SyncCommit> = emptyList()) {
    if ((observation as? SyncEpochObservation.Linked)?.transition?.isChainBound == true ||
        localChain != null || chainReadFence != null || handoffObservation != null || (commits + incoming).any { it.kind == SyncCommitKind.RECOVERY })
        throw SyncEpochRecoveryRequired()
    val receipt = epochReceipt ?: return
    if (recoveryReceipt != null) throw SyncEpochRecoveryRequired()
    val linked = observation as? SyncEpochObservation.Linked ?: throw SyncEpochRecoveryRequired()
    receipt.requireStillCovered(linked)
    val verified = (commits.filterNot { it.id in pendingIds } + incoming).associateBy { it.id }
    if (verified != linked.transition.successorHistory.associateBy { it.id }) throw SyncJournalStale()
}
