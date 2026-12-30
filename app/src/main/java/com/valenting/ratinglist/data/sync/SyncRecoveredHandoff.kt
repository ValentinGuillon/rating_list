package com.valenting.ratinglist.data.sync

/** Persist remote evidence while still editing the original epoch. Missing
 * local pending commits are allowed in observations, never in the handoff.
 * Known observations cannot disappear after a failed apply or process death. */
internal fun SyncJournalSnapshot.handoffObservationRow(link: SyncEpochLink,
    observation: SyncRemoteRecoveryObservation): SyncHandoffObservationRow {
    val source = SyncScope(enrollment.profileId, enrollment.epochId)
    if (localChain != null || chainReadFence != null || epochReceipt != null || recoveryReceipt != null || link.source != source ||
        observation.target != SyncRemoteTarget(enrollment.accountId, enrollment.namespace, source)) throw SyncJournalStale()
    val encoded = link.encode().toString(Charsets.US_ASCII)
    val previous = handoffObservation
    if (previous != null && previous.link != encoded) throw SyncEpochRecoveryRequired()
    val verified = commits.filterNot { it.id in pendingIds }
    val old = SyncLocalRecovery.ids(previous?.knownOldIds.orEmpty()) + verified.map { it.id }
    val next = SyncLocalRecovery.ids(previous?.knownSuccessorIds.orEmpty())
    val proofs = SyncLocalRecovery.ids(previous?.knownProofIds.orEmpty(), SyncRecoveryProof.MAX_PROOFS)
    val completed = SyncLocalRecovery.ids(previous?.knownCompletedProofIds.orEmpty(), SyncRecoveryProof.MAX_PROOFS)
    val status = observation.status
    val ledger = when (status) {
        is SyncRecoveryStatus.Complete -> status.ledger
        is SyncRecoveryStatus.Pending -> status.ledger
        is SyncRecoveryStatus.Competing -> null
    }
    val seen = when (status) {
        is SyncRecoveryStatus.Complete -> status.ledger.proofs
        is SyncRecoveryStatus.Pending -> status.ledger.proofs + status.proposal.proof
        is SyncRecoveryStatus.Competing -> status.proofs
    }
    val seenIds = seen.map { it.id }.toSet()
    if (seen.any { it.linkId != link.id } || !seenIds.containsAll(proofs)) throw SyncEpochRecoveryRequired()
    require(seenIds.size <= SyncRecoveryProof.MAX_PROOFS)
    var oldIds = old
    var nextIds = next
    var completedIds = completed
    if (ledger != null) {
        val transition = ledger.transition
        if (transition.isChainBound || transition.link != link) throw SyncEpochRecoveryRequired()
        val before = transition.oldHistory.associateBy { it.id }
        val after = transition.successorHistory.associateBy { it.id }
        completedIds = ledger.proofs.map { it.id }.toSet()
        if (!before.keys.containsAll(old) || !after.keys.containsAll(next) ||
            !completedIds.containsAll(completed) || verified.any { before[it.id] != it }) throw SyncEpochRecoveryRequired()
        oldIds = before.keys; nextIds = after.keys
    }
    return SyncHandoffObservationRow(link = encoded, knownOldIds = SyncLocalRecovery.encodeIds(oldIds),
        knownSuccessorIds = SyncLocalRecovery.encodeIds(nextIds), knownProofIds = SyncLocalRecovery.encodeIds(seenIds),
        knownCompletedProofIds = SyncLocalRecovery.encodeIds(completedIds))
}

/** Validate persisted evidence on every load. It is not a claim that any
 * old edits have actually been imported; the complete ledger proves that. */
internal fun SyncHandoffObservationRow.requireValid(enrollment: SyncEnrollmentRow, verifiedIds: Set<String>) {
    val decoded = SyncEpochLink.decode(link.toByteArray(Charsets.US_ASCII))
    check(singletonId == 1 && link == decoded.encode().toString(Charsets.US_ASCII) &&
        decoded.source == SyncScope(enrollment.profileId, enrollment.epochId)) { "Invalid old-device handoff observation" }
    check(SyncLocalRecovery.ids(knownOldIds).containsAll(verifiedIds))
    SyncLocalRecovery.ids(knownSuccessorIds)
    check(SyncLocalRecovery.ids(knownProofIds, SyncRecoveryProof.MAX_PROOFS).containsAll(
        SyncLocalRecovery.ids(knownCompletedProofIds, SyncRecoveryProof.MAX_PROOFS)))
}

internal data class SyncRecoveredHandoff(val handoff: SyncCoveredHandoff, val checkpointIds: Set<String>,
    val recoveryRow: SyncRecoveryReceiptRow) {
    companion object {
        fun prepare(local: SyncJournalSnapshot, link: SyncEpochLink, observation: SyncRemoteRecoveryObservation): SyncRecoveredHandoff {
            if (local.deferredLocal != null) throw SyncJournalDeferred()
            val noted = local.handoffObservationRow(link, observation)
            if (local.handoffObservation != noted) throw SyncJournalStale()
            val status = observation.status as? SyncRecoveryStatus.Complete ?: throw SyncEpochRecoveryRequired()
            val ledger = status.ledger
            val transition = ledger.transition
            if (ledger.uncoveredOldIds.isNotEmpty()) throw SyncEpochRecoveryRequired()
            val known = transition.oldHistory.associateBy { it.id }
            // Every exact local commit, including independent observed and
            // unpublished changes, must now be remotely present and covered.
            if (local.commits.any { known[it.id] != it || it.id !in ledger.coveredOldIds }) throw SyncEpochRecoveryRequired()
            val next = SyncHistory.plan(link.successor, transition.successorHistory,
                setOf(link.successorRootId)) as? SyncPlan.Ready ?: throw SyncEpochRecoveryRequired()
            if (next.newCommit) throw SyncEpochRecoveryRequired()
            val row = SyncRecoveryReceiptRow(linkId = link.id,
                knownOldIds = noted.knownOldIds, knownSuccessorIds = noted.knownSuccessorIds,
                knownProofIds = noted.knownProofIds, knownCompletedProofIds = noted.knownCompletedProofIds,
                storedOldIds = SyncLocalRecovery.encodeIds(transition.oldHistory.map { it.id }),
                completedProofs = SyncLocalRecovery.encodeProofs(ledger.proofs))
            return SyncRecoveredHandoff(SyncCoveredHandoff(link, transition.oldHistory, transition.successorHistory, next.commit),
                transition.coveredIds, row)
        }
    }
}
