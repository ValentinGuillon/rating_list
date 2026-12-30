package com.valenting.ratinglist.data.sync

import java.util.Collections

internal enum class SyncStaleReviewReason {
    COVERED, COMPATIBLE_PREVIEW, DEFERRED_LOCAL, SOURCE_CONFLICT, REMOTE_NOT_READY,
    INVALID_SOURCE, MISSING_RECOVERY_PROOF, IDENTITY_COLLISION, RETIRED_ID, VALUE_CONFLICT, LIMIT, ACCEPTANCE_REVIEW_REQUIRED
}

/** A review, never a commit, receipt, upload or permission to replace data.
 * Retain the exact source graphs, observed chain and live deferred tail. A
 * future explicit recovery must carry causal evidence between devices and
 * recompute this review against a fresh observation and the current journal.
 * In particular, do not append late edits to an already closed historical
 * epoch: that would invalidate its subsequent checkpoint links. */
internal class SyncStaleRecoveryReview internal constructor(
    val local: SyncJournalSnapshot,
    val observation: SyncChainObservation,
    val sourceIndex: Int,
    val acknowledgedSource: SyncCommit,
    val remoteHead: SyncCommit?,
    val sourcePlan: SyncPlan?,
    val reason: SyncStaleReviewReason,
    val preview: SyncContent? = null,
    conflicts: List<SyncConflict> = emptyList()
) {
    val conflicts = frozen(conflicts)
    val localLive: SyncContent get() = local.deferredLocal?.content ?: local.applied.content
    val uncoveredLocalIds: Set<String> get() = Collections.unmodifiableSet(
        local.commits.map { it.id }.toSet() - observation.chain.retainedHistories[sourceIndex].map { it.id }.toSet())
    val requiredImageHashes: Set<String> get() = Collections.unmodifiableSet(buildSet {
        addAll(observation.chain.requiredImageHashes)
        (local.localChain?.archived.orEmpty().flatten() + local.commits).forEach { addAll(it.content.imageHashes) }
        addAll(localLive.imageHashes)
        preview?.let { addAll(it.imageHashes) }
    })
}

/** Calculate a non-applicable recovery preview from the exact tracked,
 * durably noted remote observation and validated local journal snapshot.
 * Deliberately separate from prepareChain: no coverage is inferred from a
 * preview, even if it is byte-for-byte identical to the remote head. */
internal fun SyncJournalSnapshot.prepareStaleRecovery(observation: SyncChainObservation): SyncStaleRecoveryReview {
    if (chainReadFence == null || observation.readId == null ||
        chainObservationRow(observation) != localChain?.observed) throw SyncJournalStale()
    val remote = observation.chain
    val scope = SyncScope(enrollment.profileId, enrollment.epochId)
    val index = remote.histories.indexOfFirst { it.first().scope == scope }
    if (index < 0) throw SyncEpochRecoveryRequired()
    val crossing = index < remote.histories.lastIndex
    // Same-epoch ordinary reconciliation already has its own checked path.
    require(crossing || deferredLocal != null) { "No stale or deferred recovery required" }
    // Use the last actually acknowledged OLD head, not the original root or
    // the outgoing checkpoint if later recovery proofs already covered work.
    val base = if (crossing) remote.acknowledgedSource(index) else applied
    val head = remote.readyHead()
    fun review(reason: SyncStaleReviewReason, plan: SyncPlan? = null, preview: SyncContent? = null,
        conflicts: List<SyncConflict> = emptyList()) = SyncStaleRecoveryReview(this, observation, index, base,
        head, plan, reason, preview, conflicts)

    // A deferred tail records its exact net live state, not the entire causal
    // sequence of introduced/deleted identities. Do not invent a commit or
    // claim that its differences can be safely published from this evidence.
    if (deferredLocal != null) return review(SyncStaleReviewReason.DEFERRED_LOCAL)
    if (head == null || remote.ledgers.any { it.uncoveredOldIds.isNotEmpty() })
        return review(SyncStaleReviewReason.REMOTE_NOT_READY)
    val calculation = calculateStaleRecovery(remote, index, commits, applied.id,
        requireNotNull(localChain).archived.flatten())
    return review(calculation.reason, calculation.plan, calculation.preview, calculation.conflicts)
}

/** Independent of a device's local enrollment. The exact same calculation
 * is used by a receiving replica to verify a transferable proposal. */
internal data class SyncStaleCalculation(val reason: SyncStaleReviewReason,
    val plan: SyncPlan? = null, val preview: SyncContent? = null,
    val conflicts: List<SyncConflict> = emptyList())

internal fun calculateStaleRecovery(remote: SyncEpochChain, index: Int,
    local: List<SyncCommit>, appliedId: String, archived: List<SyncCommit> = emptyList()): SyncStaleCalculation {
    require(index in 0 until remote.histories.lastIndex)
    val source = remote.retainedHistories[index]
    val scope = source.first().scope
    val sourceById = source.associateBy { it.id }
    val base = remote.acknowledgedSource(index)
    val head = remote.readyHead()
    fun result(reason: SyncStaleReviewReason, plan: SyncPlan? = null, preview: SyncContent? = null,
        conflicts: List<SyncConflict> = emptyList()) = SyncStaleCalculation(reason, plan, preview, frozen(conflicts))
    if (head == null || remote.ledgers.any { it.uncoveredOldIds.isNotEmpty() })
        return result(SyncStaleReviewReason.REMOTE_NOT_READY)
    if (local.any { it.scope != scope } || local.groupBy { it.id }.values.any { group -> group.any { it != group.first() } })
        return result(SyncStaleReviewReason.INVALID_SOURCE)
    val unseen = local.filter { sourceById[it.id] != it }
    if (unseen.isEmpty()) return result(SyncStaleReviewReason.COVERED)
    if (remote.staleAcceptances.size >= SyncEpochChain.MAX_STALE_ACCEPTANCES) return result(SyncStaleReviewReason.LIMIT)
    if (unseen.any { it.kind == SyncCommitKind.RECOVERY }) return result(SyncStaleReviewReason.MISSING_RECOVERY_PROOF)

    val combined = source + local
    val all = remote.retainedHistories.flatten() + archived + local
    if (all.map { it.id }.distinct().size > SyncEpochChain.MAX_CHAIN_COMMITS || !SyncEpochTransition.withinBudget(all)) return result(SyncStaleReviewReason.LIMIT)
    val plan = SyncHistory.plan(scope, combined, setOf(remote.ledgers[index].oldAnchorId, appliedId))
    if (plan is SyncPlan.Blocked) return result(if (plan.reason == SyncBlock.LIMIT_EXCEEDED)
        SyncStaleReviewReason.LIMIT else SyncStaleReviewReason.INVALID_SOURCE, plan)
    if (plan is SyncPlan.Conflict) return result(SyncStaleReviewReason.SOURCE_CONFLICT, plan,
        conflicts = (plan as? SyncPlan.Conflicted)?.conflicts.orEmpty())
    val old = (plan as SyncPlan.Ready).commit.content

    // Even identities introduced and deleted within a closed history remain
    // reserved. Distinct devices must not conflate independent creations.
    val introduced = SyncEpochTransition.entityUnion(combined) - SyncEpochTransition.entityUnion(source)
    val otherKeys = SyncEpochTransition.entityUnion(remote.retainedHistories.filterIndexed { i, _ -> i != index }.flatten())
    if (introduced.any { it in otherKeys }) return result(SyncStaleReviewReason.IDENTITY_COLLISION, plan)
    val merged = when (val merge = SyncMerge.merge(base.content, listOf(old, head.content))) {
        is SyncMergeResult.Merged -> merge.content
        is SyncMergeResult.Conflicted -> return result(SyncStaleReviewReason.VALUE_CONFLICT, plan, conflicts = merge.conflicts)
    }
    val retired = SyncEpochTransition.entityUnion(remote.retainedHistories.flatten()) - syncEntityKeys(head.content)
    if (syncEntityKeys(merged).any { it in retired }) return result(SyncStaleReviewReason.RETIRED_ID, plan)
    if (!SyncEpochTransition.withinBudget(all + plan.commit, merged)) return result(SyncStaleReviewReason.LIMIT, plan)
    return result(SyncStaleReviewReason.COMPATIBLE_PREVIEW, plan, merged)
}
