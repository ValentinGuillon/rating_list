package com.valenting.ratinglist.data.sync

import java.util.Collections

/** A portable, content-addressed claim of ONE automatic old-epoch import.
 * It is not a signature, consent, local receipt or permission to apply. The
 * claimed successor commit must exist and be recomputed from actual history. */
internal data class SyncRecoveryProof(val linkId: String, val previousProofId: String?,
    val oldHeadId: String, val successorBaseId: String, val resultId: String) {
    init {
        require(listOf(linkId, oldHeadId, successorBaseId, resultId).all(DIGEST::matches))
        require(previousProofId == null || DIGEST.matches(previousProofId))
        require(successorBaseId != resultId)
    }
    val id: String get() = syncBytesHash(encode())
    fun encode(): ByteArray = listOf("RLS-RECOVERY", VERSION.toString(), linkId, previousProofId ?: "-",
        oldHeadId, successorBaseId, resultId).joinToString("\n").toByteArray(Charsets.US_ASCII)

    companion object {
        const val VERSION = 2
        const val MAX_BYTES = 512
        const val MAX_PROOFS = 64
        const val MAX_OBSERVATIONS = 256
        private val DIGEST = Regex("[0-9a-f]{64}")
        // Bind the result commit to the exact recovery inputs, without a
        // circular dependency on the result ID (which the proof also names).
        internal fun binding(linkId: String, previous: String?, oldHead: String, nextBase: String): String {
            require(listOf(linkId, oldHead, nextBase).all(DIGEST::matches))
            require(previous == null || DIGEST.matches(previous))
            return syncBytesHash(listOf("RLS-RECOVERY-BINDING", VERSION.toString(), linkId,
                previous ?: "-", oldHead, nextBase).joinToString("\n").toByteArray(Charsets.US_ASCII))
        }
        fun decode(bytes: ByteArray): SyncRecoveryProof {
            require(bytes.size in 1..MAX_BYTES)
            val p = bytes.toString(Charsets.US_ASCII).split('\n')
            require(p.size == 7 && p[0] == "RLS-RECOVERY" && p[1] == VERSION.toString()) { "Unsupported recovery proof" }
            return SyncRecoveryProof(p[2], p[3].takeUnless { it == "-" }, p[4], p[5], p[6]).also {
                require(it.encode().contentEquals(bytes)) { "Invalid recovery proof bytes" }
            }
        }
    }
}

internal enum class SyncRecoveryBlock { OLD_NOT_MATERIALIZED, SUCCESSOR_NOT_MATERIALIZED,
    NON_DESCENDANT, IDENTITY_COLLISION, RETIRED_ID, CONFLICT, INVALID_RESULT, LIMIT }
internal sealed interface SyncRecoveryPreparation {
    data object NothingToRecover : SyncRecoveryPreparation
    data class Blocked(val reason: SyncRecoveryBlock, val conflicts: List<SyncConflict> = emptyList()) : SyncRecoveryPreparation
    data class Candidate(val proof: SyncRecoveryProof, val commit: SyncCommit) : SyncRecoveryPreparation
}

internal sealed interface SyncRecoveryStatus {
    /** Verified proof prefix only. Uncovered old IDs can still exist; the
     * ordinary epoch graphs can still need merging or conflict review. */
    data class Complete(val ledger: SyncRecoveryLedger) : SyncRecoveryStatus
    /** The marker exists, but its exact result is not yet remotely present.
     * It does not extend coverage, even when the candidate content matches. */
    data class Pending(val ledger: SyncRecoveryLedger, val proposal: SyncRecoveryPreparation.Candidate) : SyncRecoveryStatus
    /** Multiple canonical proposals; none selected. No automatic import. */
    data class Competing(val proofs: List<SyncRecoveryProof>) : SyncRecoveryStatus
}

/** Verified linear prefix for a SINGLE checkpoint link. Keep complete original
 * histories. Each new import uses the last actually covered OLD head as its
 * three-way base, not the original checkpoint or a successor timestamp. */
internal class SyncRecoveryLedger private constructor(val transition: SyncEpochTransition,
    val proofs: List<SyncRecoveryProof>, val oldAnchorId: String, val successorAnchorId: String,
    covered: Set<String>) {
    val coveredOldIds: Set<String> = Collections.unmodifiableSet(covered.toSet())
    val uncoveredOldIds: Set<String> = Collections.unmodifiableSet(transition.oldHistory.map { it.id }.toSet() - coveredOldIds)

    /** Only materialized tips qualify. If either graph has an unresolved or
     * not-yet-published merge, retain the evidence and stop. No local tail,
     * reviewed conflict, epoch selection, or live apply is authorized here. */
    fun prepare(): SyncRecoveryPreparation {
        if (uncoveredOldIds.isEmpty()) return SyncRecoveryPreparation.NothingToRecover
        if (proofs.size >= SyncRecoveryProof.MAX_PROOFS) return SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.LIMIT)
        val old = SyncHistory.plan(transition.link.source, transition.oldHistory)
        val next = SyncHistory.plan(transition.link.successor, transition.successorHistory)
        if (old !is SyncPlan.Ready || old.newCommit) return SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.OLD_NOT_MATERIALIZED)
        if (next !is SyncPlan.Ready || next.newCommit) return SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.SUCCESSOR_NOT_MATERIALIZED)
        val graphs = RecoveryGraphs(transition)
        val candidate = graphs.calculate(proofs.lastOrNull()?.id, oldAnchorId, successorAnchorId, old.commit.id, next.commit.id)
        if (candidate is SyncRecoveryPreparation.Candidate) {
            // Enforce the combined epoch limits before any marker is written.
            try {
                val prospective = transition.withSuccessor(transition.successorHistory + candidate.commit)
                val checked = verify(prospective, proofs + candidate.proof, requiredCompletedProofIds = (proofs + candidate.proof).map { it.id }.toSet())
                require(checked is SyncRecoveryStatus.Complete && candidate.proof in checked.ledger.proofs)
            } catch (_: IllegalArgumentException) {
                return SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.INVALID_RESULT)
            }
        }
        return candidate
    }

    companion object {
        /** Verify every claimed import, including historical non-tip imports.
         * Arrival order/physical duplicate files do not affect the result.
         * Missing predecessor proofs and malformed chains fail closed. Only a
         * final missing RESULT may be a pending publication, never coverage. */
        fun verify(transition: SyncEpochTransition, observations: Collection<SyncRecoveryProof>,
            requiredProofIds: Set<String> = emptySet(),
            requiredCompletedProofIds: Set<String> = emptySet()): SyncRecoveryStatus {
            require(observations.size <= SyncRecoveryProof.MAX_OBSERVATIONS && requiredProofIds.size <= SyncRecoveryProof.MAX_PROOFS)
            require(requiredCompletedProofIds.size <= SyncRecoveryProof.MAX_PROOFS)
            val byId = observations.associateBy { it.id }
            require(byId.size <= SyncRecoveryProof.MAX_PROOFS && byId.keys.containsAll(requiredProofIds + requiredCompletedProofIds)) { "Missing or excessive recovery proofs" }
            require(observations.all { it.linkId == transition.link.id && byId[it.id] == it }) { "Wrong recovery link or duplicate" }
            require(byId.values.all { it.previousProofId == null || it.previousProofId in byId }) { "Missing recovery predecessor" }
            val children = byId.values.groupBy { it.previousProofId }
            // Check reachability before classifying a fork. Never accept a
            // detached cycle as a legitimate competing recovery proposal.
            val reachable = mutableSetOf<String>()
            val queue = ArrayDeque(children[null].orEmpty())
            while (queue.isNotEmpty()) {
                val p = queue.removeFirst()
                require(reachable.add(p.id)) { "Cyclic recovery proofs" }
                queue.addAll(children[p.id].orEmpty())
            }
            require(reachable == byId.keys) { "Detached recovery proofs" }
            if (children.values.any { it.size > 1 }) return SyncRecoveryStatus.Competing(frozen(byId.values.sortedBy { it.id }))

            val graphs = RecoveryGraphs(transition)
            var oldAnchor = transition.link.predecessorId
            var nextAnchor = transition.link.successorRootId
            val completed = mutableListOf<SyncRecoveryProof>()
            val introductions = mutableMapOf<SyncEntityKey, String>()
            fun ledger() = SyncRecoveryLedger(transition, frozen(completed), oldAnchor, nextAnchor,
                graphs.oldClosure(oldAnchor).map { it.id }.toSet())
            var pending: SyncRecoveryPreparation.Candidate? = null
            while (true) {
                val proof = children[completed.lastOrNull()?.id]?.singleOrNull() ?: break
                val candidate = graphs.calculate(proof.previousProofId, oldAnchor, nextAnchor, proof.oldHeadId, proof.successorBaseId)
                require(candidate is SyncRecoveryPreparation.Candidate && candidate.proof == proof) { "Invalid claimed recovery" }
                val observed = graphs.nextById[proof.resultId]
                if (observed == null) {
                    require(children[proof.id].isNullOrEmpty()) { "Incomplete earlier recovery" }
                    pending = candidate
                    break
                }
                require(observed == candidate.commit) { "Wrong recovered successor commit" }
                val imported = graphs.keys(graphs.oldClosure(proof.oldHeadId)) - graphs.keys(graphs.oldClosure(oldAnchor))
                val introduced = syncEntityKeys(candidate.commit.content) - syncEntityKeys(graphs.nextById.getValue(proof.successorBaseId).content)
                for (key in imported.intersect(introduced)) require(introductions.putIfAbsent(key, observed.id) == null)
                completed += proof
                oldAnchor = proof.oldHeadId
                nextAnchor = proof.resultId
            }
            // An ID created in the old epoch and covered by a receipt may
            // appear in the successor only at that verified import. This also
            // reserves old IDs created and deleted before they were imported.
            // Earlier checkpoint-retired IDs are already checked by R9.
            val coveredNew = graphs.keys(graphs.oldClosure(oldAnchor)) - graphs.keys(graphs.oldClosure(transition.link.predecessorId))
            for (c in graphs.nextGraph.commits) {
                val inherited = c.parents.flatMap { graphs.nextKeys.getValue(it) }.toSet()
                for (key in (graphs.nextKeys.getValue(c.id) - inherited).intersect(coveredNew))
                    require(introductions[key] == c.id) { "Successor independently reuses a covered old identity" }
            }
            // A missing marker can no longer make an imported result look
            // like an ordinary edit. Check *all* commits, including non-tips
            // and ancestors of later ordinary edits/merges. Pending markers
            // never cover a result that is absent from the graph.
            require(transition.successorHistory.filter { it.kind == SyncCommitKind.RECOVERY }
                .map { it.id }.toSet() == completed.map { it.resultId }.toSet()) { "Missing recovery result proof" }
            require(completed.map { it.id }.containsAll(requiredCompletedProofIds)) { "Missing previously completed recovery result" }
            val verified = ledger()
            return pending?.let { SyncRecoveryStatus.Pending(verified, it) } ?: SyncRecoveryStatus.Complete(verified)
        }
    }
}

/** Actual ancestor closures, not a new inference about complete profiles. */
private class RecoveryGraphs(private val transition: SyncEpochTransition) {
    private val oldById = transition.oldHistory.associateBy { it.id }
    val nextById = transition.successorHistory.associateBy { it.id }
    private val oldGraph = requireNotNull(SyncGraph.build(oldById))
    val nextGraph = requireNotNull(SyncGraph.build(nextById))
    private val entityCache = mutableMapOf<String, Set<SyncEntityKey>>()
    private fun entities(c: SyncCommit) = entityCache.getOrPut(c.content.fingerprint) { syncEntityKeys(c.content) }
    val nextKeys = nextById.mapValues { entities(it.value) }
    fun oldClosure(id: String) = oldGraph.commits.filter { oldGraph.isAncestor(it.id, id) }
    private fun nextClosure(id: String) = nextGraph.commits.filter { nextGraph.isAncestor(it.id, id) }
    fun keys(commits: Collection<SyncCommit>): Set<SyncEntityKey> = buildSet { commits.forEach { addAll(entities(it)) } }

    fun calculate(previous: String?, oldAnchor: String, nextAnchor: String, oldHead: String,
        nextBase: String): SyncRecoveryPreparation {
        fun blocked(reason: SyncRecoveryBlock) = SyncRecoveryPreparation.Blocked(reason)
        if (oldHead == oldAnchor || oldHead !in oldById || nextBase !in nextById ||
            !oldGraph.isAncestor(oldAnchor, oldHead) || !nextGraph.isAncestor(nextAnchor, nextBase))
            return blocked(SyncRecoveryBlock.NON_DESCENDANT)
        val before = oldClosure(oldAnchor)
        val late = oldClosure(oldHead)
        val successor = nextClosure(nextBase)
        val successorKeys = keys(successor)
        if ((keys(late) - keys(before)).any { it in successorKeys }) return blocked(SyncRecoveryBlock.IDENTITY_COLLISION)
        val base = oldById.getValue(oldAnchor).content
        val old = oldById.getValue(oldHead).content
        val next = nextById.getValue(nextBase).content
        val content = when (val merge = SyncMerge.merge(base, listOf(old, next))) {
            is SyncMergeResult.Merged -> merge.content
            is SyncMergeResult.Conflicted -> return SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.CONFLICT, merge.conflicts)
        }
        val retired = keys(before) - syncEntityKeys(base)
        if (syncEntityKeys(content).any { it in retired }) return blocked(SyncRecoveryBlock.RETIRED_ID)
        // Even a content-neutral import gets an exact causal acknowledgement
        // commit. It never advances an old head just by matching a hash.
        val candidate = SyncCommit.create(transition.link.successor, listOf(nextBase), content,
            SyncCommitKind.RECOVERY, SyncRecoveryProof.binding(transition.link.id, previous, oldHead, nextBase))
        val checked = SyncHistory.plan(transition.link.successor, successor + candidate)
        if (checked !is SyncPlan.Ready || checked.commit != candidate || checked.newCommit)
            return blocked(if (checked is SyncPlan.Blocked && checked.reason == SyncBlock.LIMIT_EXCEEDED)
                SyncRecoveryBlock.LIMIT else SyncRecoveryBlock.INVALID_RESULT)
        // The entire candidate profile is validated by SyncMerge; keep the
        // existing per-content canonical encoding guard for publication.
        try { SyncContentCodec.encodedSize(content) } catch (_: SyncEncodingLimit) { return blocked(SyncRecoveryBlock.LIMIT) }
        return SyncRecoveryPreparation.Candidate(SyncRecoveryProof(transition.link.id, previous, oldHead, nextBase, candidate.id), candidate)
    }
}
