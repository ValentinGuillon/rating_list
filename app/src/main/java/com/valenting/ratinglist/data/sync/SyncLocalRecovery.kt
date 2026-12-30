package com.valenting.ratinglist.data.sync

/** Durable local proof prefix. Observed but not applied evidence remains a
 * monotone barrier across restarts. Never infer completion from an EDIT or
 * from a matching content hash. No old graph is pruned. */
internal data class SyncLocalRecovery(val row: SyncRecoveryReceiptRow, val oldHistory: List<SyncCommit>) {
    val knownOldIds get() = ids(row.knownOldIds)
    val knownSuccessorIds get() = ids(row.knownSuccessorIds)
    val knownProofIds get() = ids(row.knownProofIds, SyncRecoveryProof.MAX_PROOFS)
    val knownCompletedProofIds get() = ids(row.knownCompletedProofIds, SyncRecoveryProof.MAX_PROOFS)
    val completedProofs get() = proofs(row.completedProofs)
    val completedProofIds get() = completedProofs.map { it.id }.toSet()

    /** Local edits must also respect identities retired by recovered history.
     * Use the same combined-graph bounds as the transferable proof verifier. */
    fun requireValidActive(link: SyncEpochLink, active: Collection<SyncCommit>) {
        if (!SyncEpochTransition.withinBudget(oldHistory + active)) throw SyncJournalLimit()
        val transition = SyncEpochTransition.verify(link, oldHistory, active)
        val status = SyncRecoveryLedger.verify(transition, completedProofs, requiredCompletedProofIds = completedProofIds)
        check(status is SyncRecoveryStatus.Complete && status.ledger.uncoveredOldIds.isEmpty() && status.ledger.proofs == completedProofs) { "Invalid stored recovery coverage" }
    }

    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        fun ids(raw: String, limit: Int = SyncGraph.MAX_COMMITS): Set<String> {
            check(raw.length <= limit * 65 - 1) { "Recovery ID limit" }
            if (raw.isEmpty()) return emptySet()
            val list = raw.split(',')
            check(list.size <= limit && list.all(digest::matches) && list == list.distinct().sorted()) { "Invalid recovery IDs" }
            return list.toSet()
        }
        fun encodeIds(values: Collection<String>) = values.toSortedSet().joinToString(",")
        fun proofs(raw: String): List<SyncRecoveryProof> {
            check(raw.length <= SyncRecoveryProof.MAX_PROOFS * (SyncRecoveryProof.MAX_BYTES + 2))
            if (raw.isEmpty()) return emptyList()
            return raw.split("\n\n").map { SyncRecoveryProof.decode(it.toByteArray(Charsets.US_ASCII)) }.also {
                check(it.size <= SyncRecoveryProof.MAX_PROOFS && it.map { p -> p.id }.distinct().size == it.size && encodeProofs(it) == raw)
            }
        }
        fun encodeProofs(proofs: List<SyncRecoveryProof>) = proofs.joinToString("\n\n") { it.encode().toString(Charsets.US_ASCII) }
        fun verify(row: SyncRecoveryReceiptRow, receipt: SyncEpochReceipt, old: List<SyncCommit>,
            active: List<SyncCommit>, verifiedActive: Set<String>): SyncLocalRecovery {
            val local = SyncLocalRecovery(row, frozen(old.sortedBy { it.id }))
            check(row.singletonId == 1 && row.linkId == receipt.link.id &&
                ids(row.storedOldIds) == old.map { it.id }.toSet() &&
                local.knownOldIds.containsAll(ids(row.storedOldIds)) &&
                local.knownSuccessorIds.containsAll(verifiedActive) &&
                local.knownProofIds.containsAll(local.knownCompletedProofIds) &&
                local.knownCompletedProofIds.containsAll(local.completedProofIds) &&
                local.completedProofs.all { it.resultId in verifiedActive }) { "Invalid local recovery receipt" }
            local.requireValidActive(receipt.link, active)
            // A recovered old applied head must have been covered by a
            // result that the actual handoff's successor head descends from.
            // A later receipt cannot retroactively authorize that handoff.
            if (receipt.row.sourceAppliedId !in SyncEpochReceipt.coveredIds(receipt.row)) {
                val oldGraph = checkNotNull(SyncGraph.build(old.associateBy { it.id }))
                val nextGraph = checkNotNull(SyncGraph.build(active.associateBy { it.id }))
                check(local.completedProofs.any { proof ->
                    oldGraph.isAncestor(receipt.row.sourceAppliedId, proof.oldHeadId) &&
                        nextGraph.isAncestor(proof.resultId, receipt.row.successorAppliedId)
                }) { "Recovered handoff lacks causal proof" }
            }
            return local
        }
    }
}

/** Fully materialized result, or a retained same-epoch conflict. The old
 * history is covered only by a complete proof chain; a pending proposal,
 * missing known evidence, or an uncovered late write cannot be applied. */
internal data class SyncLocalRecoveryPlan(val row: SyncRecoveryReceiptRow,
    val oldHistory: List<SyncCommit>, val remoteSuccessor: List<SyncCommit>, val plan: SyncPlan) {
    val imageHashes: Set<String> get() = buildSet {
        (oldHistory + remoteSuccessor).forEach { addAll(it.content.imageHashes) }
        if (plan is SyncPlan.Ready) addAll(plan.commit.content.imageHashes)
    }
}

/** Record only exact evidence from the verified transport. The result can be
 * blocked, yet the newly observed IDs must not disappear on a later retry.
 * This API is intentionally separate from applying domain content. */
internal fun SyncJournalSnapshot.recoveryObservationRow(observation: SyncRemoteRecoveryObservation): SyncRecoveryReceiptRow {
    if (localChain != null || chainReadFence != null) throw SyncEpochRecoveryRequired()
    val receipt = epochReceipt ?: throw SyncEpochRecoveryRequired()
    if (observation.target != SyncRemoteTarget(enrollment.accountId, enrollment.namespace, receipt.link.source)) throw SyncJournalStale()
    val local = recoveryReceipt
    val storedOld = local?.oldHistory ?: receipt.oldHistory
    val knownOld = local?.knownOldIds ?: storedOld.map { it.id }.toSet()
    val knownNext = local?.knownSuccessorIds ?: commits.filterNot { it.id in pendingIds }.map { it.id }.toSet()
    val knownProofs = local?.knownProofIds.orEmpty()
    val completed = local?.completedProofs.orEmpty()
    val knownCompleted = local?.knownCompletedProofIds.orEmpty()
    val status = observation.status
    val ledger = when (status) {
        is SyncRecoveryStatus.Complete -> status.ledger
        is SyncRecoveryStatus.Pending -> status.ledger
        is SyncRecoveryStatus.Competing -> null
    }
    val seenProofs = when (status) {
        is SyncRecoveryStatus.Complete -> status.ledger.proofs
        is SyncRecoveryStatus.Pending -> status.ledger.proofs + status.proposal.proof
        is SyncRecoveryStatus.Competing -> status.proofs
    }
    val proofIds = seenProofs.map { it.id }.toSet()
    if (seenProofs.any { it.linkId != receipt.link.id } || !proofIds.containsAll(knownProofs)) throw SyncEpochRecoveryRequired()
    check(proofIds.size <= SyncRecoveryProof.MAX_PROOFS)
    var completedIds = knownCompleted
    var oldIds = knownOld
    var nextIds = knownNext
    if (ledger != null) {
        val transition = ledger.transition
        completedIds = ledger.proofs.map { it.id }.toSet()
        if (!completedIds.containsAll(knownCompleted)) throw SyncEpochRecoveryRequired()
        if (transition.isChainBound || transition.link != receipt.link || ledger.proofs.take(completed.size) != completed) throw SyncEpochRecoveryRequired()
        val old = transition.oldHistory.associateBy { it.id }
        val next = transition.successorHistory.associateBy { it.id }
        if (!old.keys.containsAll(knownOld) || !next.keys.containsAll(knownNext) ||
            storedOld.any { old[it.id] != it } || commits.filterNot { it.id in pendingIds }.any { next[it.id] != it })
            throw SyncEpochRecoveryRequired()
        oldIds = old.keys; nextIds = next.keys
    }
    return SyncRecoveryReceiptRow(linkId = receipt.link.id,
        knownOldIds = SyncLocalRecovery.encodeIds(oldIds), knownSuccessorIds = SyncLocalRecovery.encodeIds(nextIds),
        knownProofIds = SyncLocalRecovery.encodeIds(proofIds), knownCompletedProofIds = SyncLocalRecovery.encodeIds(completedIds),
        storedOldIds = SyncLocalRecovery.encodeIds(storedOld.map { it.id }),
        completedProofs = SyncLocalRecovery.encodeProofs(completed))
}

internal fun SyncJournalSnapshot.prepareRecovery(observation: SyncRemoteRecoveryObservation): SyncLocalRecoveryPlan {
    if (deferredLocal != null) throw SyncJournalDeferred()
    val local = recoveryReceipt ?: throw SyncEpochRecoveryRequired()
    val noted = recoveryObservationRow(observation)
    // Do not skip the separately committed observation barrier.
    if (noted != local.row) throw SyncJournalStale()
    val status = observation.status as? SyncRecoveryStatus.Complete ?: throw SyncEpochRecoveryRequired()
    if (status.ledger.uncoveredOldIds.isNotEmpty()) throw SyncEpochRecoveryRequired()
    val remote = status.ledger.transition
    val combined = (commits + remote.successorHistory).distinctBy { it.id }
    // Revalidate the actual combined graph, including pending local edits.
    // The local graph may contain a genuine conflict or an identity collision;
    // neither permits a destructive import.
    check((commits + remote.successorHistory).groupBy { it.id }.values.all { entries -> entries.all { it == entries.first() } })
    if (!SyncEpochTransition.withinBudget(remote.oldHistory + combined)) throw SyncJournalLimit()
    val transition = SyncEpochTransition.verify(remote.link, remote.oldHistory, combined)
    val checked = SyncRecoveryLedger.verify(transition, status.ledger.proofs,
        requiredProofIds = local.knownProofIds, requiredCompletedProofIds = local.knownCompletedProofIds)
    check(checked is SyncRecoveryStatus.Complete && checked.ledger.uncoveredOldIds.isEmpty())
    val plan = SyncHistory.plan(remote.link.successor, combined, setOf(applied.id))
    if (plan is SyncPlan.Blocked) throw SyncJournalBlocked(plan.reason)
    val row = noted.copy(storedOldIds = SyncLocalRecovery.encodeIds(remote.oldHistory.map { it.id }),
        completedProofs = SyncLocalRecovery.encodeProofs(status.ledger.proofs))
    return SyncLocalRecoveryPlan(row, remote.oldHistory, remote.successorHistory, plan)
}
