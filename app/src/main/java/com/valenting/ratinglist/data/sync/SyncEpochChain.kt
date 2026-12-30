package com.valenting.ratinglist.data.sync

import java.util.Collections

/** Complete observations for one step. The caller must supply ALL discovered
 * links, commits and proof markers (including physical duplicates); these
 * inputs are not a transactional cloud inventory. A competing or incomplete
 * step is not a verified prefix. */
internal data class SyncEpochChainStep(val links: Collection<SyncEpochLink>,
    val successorHistory: Collection<SyncCommit>, val proofs: Collection<SyncRecoveryProof> = emptyList())

/** Read-only multi-hop proof verification. No local enrollment, upload, epoch
 * selection, receipt, pruning or permission to replace data. All original
 * histories remain necessary. Earlier late writes must be recovered before
 * advancing further; we do not guess a cross-multiple-epoch merge. */
internal class SyncEpochChain private constructor(val origin: SyncScope,
    val histories: List<List<SyncCommit>>, val ledgers: List<SyncRecoveryLedger>,
    retired: Set<SyncEntityKey>, val acceptedStale: SyncStaleAcceptancePlan? = null,
    private val previousEpoch: SyncEpochChain? = null) {
    // A verified, bounded chronological sequence across all epochs.
    private val activeAcceptance get() = acceptedStale?.takeIf { it.commit.scope == activeScope }
    val staleAcceptances: List<SyncStaleAcceptancePlan> get() = acceptedStale?.let {
        frozen(it.base.staleAcceptances + it)
    }.orEmpty()
    val activeHistory: List<SyncCommit> get() = histories.last()
    val activeScope: SyncScope get() = activeHistory.first().scope
    internal val retiredBeforeActive: Set<SyncEntityKey> = Collections.unmodifiableSet(retired.toSet())
    // Supplemental commits are proof payloads, not late additions to the
    // original remote graph of a closed epoch. Keep every exact submitted row.
    val retainedHistories: List<List<SyncCommit>> get() = histories.map { history ->
        val extra = staleAcceptances.filter { it.packet.source == history.first().scope }.flatMap { it.packet.unpublished }
        if (extra.isEmpty()) history else frozen((history + extra).sortedBy { it.id })
    }
    internal fun acknowledgedSource(index: Int): SyncCommit {
        require(index in 0 until histories.lastIndex)
        val source = retainedHistories[index]
        if (staleAcceptances.none { it.packet.source == source.first().scope })
            return source.single { it.id == ledgers[index].oldAnchorId }
        // The last acknowledged old state may be a deterministic virtual merge
        // of old branches, not a row uploaded into the closed epoch.
        val plan = SyncHistory.plan(source.first().scope, source) as? SyncPlan.Ready
        return requireNotNull(plan) { "Unresolved acknowledged source" }.commit
    }
    val requiredImageHashes: Set<String> get() = Collections.unmodifiableSet(buildSet {
        retainedHistories.forEach { history -> history.forEach { addAll(it.content.imageHashes) } }
    })

    /** Exact ancestry authorized by the prior evidence. Even if the latest
     * graph has additional late writes, a historical outgoing checkpoint can
     * be verified only if it includes ALL preceding recovered results. */
    internal fun checkpointAncestry(id: String): List<SyncCommit>? {
        val incoming = ledgers.lastOrNull()
        if (incoming != null && incoming.uncoveredOldIds.isNotEmpty()) return null
        val graph = SyncGraph.build(activeHistory.associateBy { it.id }) ?: return null
        if (activeHistory.none { it.id == id }) return null
        val covered = graph.commits.filter { graph.isAncestor(it.id, id) }
        val ids = covered.map { it.id }.toSet()
        if (incoming != null && incoming.proofs.any { it.resultId !in ids }) return null
        if (staleAcceptances.any { it.commit.scope == activeScope && it.commit.id !in ids }) return null
        return frozen(covered)
    }

    /** A materialized current head can be reviewed only if no older work is
     * still uncovered. This is not a verified local applied-head receipt. */
    fun readyHead(): SyncCommit? {
        if (ledgers.lastOrNull()?.uncoveredOldIds?.isNotEmpty() == true) return null
        val plan = SyncHistory.plan(activeScope, activeHistory) as? SyncPlan.Ready ?: return null
        return plan.commit.takeUnless { plan.newCommit }
    }

    /** Prepare only from a fully verified, applied, materialized history.
     * Runtime must independently verify remote durability and local state. */
    fun checkpoint(appliedId: String, verifiedIds: Set<String>, hasDeferredLocal: Boolean): SyncCheckpoint? {
        if (hasDeferredLocal || ledgers.size >= MAX_LINKS || retainedHistories.sumOf { it.size } >= MAX_CHAIN_COMMITS ||
            readyHead()?.id != appliedId ||
            activeHistory.map { it.id }.toSet() != verifiedIds) return null
        val predecessor = activeHistory.first { it.id == appliedId }
        val link = SyncEpochLink.from(predecessor)
        if (histories.any { it.first().scope == link.successor }) return null
        return SyncCheckpoint.prepareFollowing(this, appliedId, link.successor.epochId)
    }

    internal fun requireNextBudget(next: Collection<SyncCommit>) {
        require(ledgers.size < MAX_LINKS && next.size <= SyncGraph.MAX_OBSERVATIONS &&
            retainedHistories.sumOf { it.size } + next.distinctBy { it.id }.size <= MAX_CHAIN_COMMITS &&
            SyncEpochTransition.withinBudget(retainedHistories.flatten() + next)) { "Combined chain history limit" }
    }

    internal fun advance(step: SyncEpochChainStep): SyncEpochChain {
        require(ledgers.size < MAX_LINKS && step.links.size in 1..MAX_LINK_OBSERVATIONS) { "Epoch chain limit" }
        val links = step.links.distinct()
        require(links.size == 1) { "Competing epoch links" }
        val link = links.single()
        require(link.source == activeScope && histories.none { it.first().scope == link.successor }) { "Disconnected or cyclic epoch chain" }
        require(step.successorHistory.size <= SyncGraph.MAX_OBSERVATIONS) { "Epoch observation limit" }
        val next = canonical(link.successor, step.successorHistory)
        val all = histories + listOf(next)
        val transition = SyncEpochTransition.verifyFollowing(this, link, next)
        val status = SyncRecoveryLedger.verify(transition, step.proofs)
        require(status is SyncRecoveryStatus.Complete) { "Incomplete or competing recovery evidence" }
        val ledger = status.ledger
        // After a stale acceptance only a clean, fully covered outgoing edge
        // is supported. Late writes or new legacy proofs require review.
        if (acceptedStale != null) require(ledger.uncoveredOldIds.isEmpty() && step.proofs.isEmpty()) { "Late history after stale recovery requires review" }
        // The entire prefix before this edge was verified and covered. Keep
        // identities even if an old late edit created and deleted them before
        // the import, so the next epoch cannot silently reuse them.
        val retired = retiredBeforeActive + (SyncEpochTransition.entityUnion(if (acceptedStale == null) activeHistory else retainedHistories.flatten()) -
            SyncEpochTransition.entityUnion(next))
        return SyncEpochChain(origin, frozen(all), frozen(ledgers + ledger), retired, acceptedStale, this)
    }

    /** Revalidate a prospective extension of the active graph against every
     * preceding recovery and retired identity. This is a calculation, not
     * publication or a new durable observation. */
    internal fun withActiveHistory(active: Collection<SyncCommit>): SyncEpochChain {
        activeAcceptance?.let { return it.base.completeStale(it, active).also { extended -> extended.requireExtends(this) } }
        if (acceptedStale != null) {
            val last = ledgers.last()
            return requireNotNull(previousEpoch).advance(SyncEpochChainStep(listOf(last.transition.link), active, last.proofs))
                .also { it.requireExtends(this) }
        }
        val all = histories.dropLast(1) + listOf(active.toList())
        return verify(origin, all.first(), ledgers.indices.map { i ->
            SyncEpochChainStep(listOf(ledgers[i].transition.link), all[i + 1], ledgers[i].proofs)
        }, this)
    }

    /** Recheck a late predecessor upload against the full earlier prefix
     * and all already completed receipts. No new coverage is inferred. */
    internal fun withPredecessorHistory(old: Collection<SyncCommit>): SyncEpochChain {
        require(acceptedStale == null && ledgers.isNotEmpty())
        val all = histories.dropLast(2) + listOf(old.toList(), activeHistory)
        return verify(origin, all.first(), ledgers.indices.map { i ->
            SyncEpochChainStep(listOf(ledgers[i].transition.link), all[i + 1], ledgers[i].proofs)
        }, this)
    }

    /** A prospective exact recovery must also satisfy the aggregate chain
     * limits and preserve all prior proofs, not just validate its two epochs. */
    internal fun withRecovery(candidate: SyncRecoveryPreparation.Candidate): SyncEpochChain {
        require(acceptedStale == null)
        val last = requireNotNull(ledgers.lastOrNull())
        require(candidate.proof.linkId == last.transition.link.id && candidate.commit.scope == activeScope &&
            candidate.commit.id == candidate.proof.resultId && candidate.proof !in last.proofs)
        val all = histories.dropLast(1) + listOf(activeHistory + candidate.commit)
        return verify(origin, all.first(), ledgers.indices.map { i ->
            SyncEpochChainStep(listOf(ledgers[i].transition.link), all[i + 1],
                ledgers[i].proofs + if (i == ledgers.lastIndex) listOf(candidate.proof) else emptyList())
        }, this)
    }

    /** Incorporate one exact proved result into the active graph. Not a
     * publication receipt: caller must supply actual observed result rows. */
    internal fun completeStale(plan: SyncStaleAcceptancePlan, active: Collection<SyncCommit>): SyncEpochChain {
        require(staleAcceptances.size < MAX_STALE_ACCEPTANCES && SyncChainManifest.from(this) == SyncChainManifest.from(plan.base))
        val checked = plan.verifyResult(active)
        return SyncEpochChain(origin, frozen(histories.dropLast(1) + listOf(checked)), ledgers, retiredBeforeActive, plan, previousEpoch)
    }

    /** Require the same exact known prefix, including all observed commits
     * and completed proof records. A later full observation may add history
     * but must not silently forget any previously validated evidence. */
    internal fun requireExtends(known: SyncEpochChain) {
        require(origin == known.origin && histories.size >= known.histories.size) { "Missing known epoch chain" }
        require(staleAcceptances.map { it.proof }.take(known.staleAcceptances.size) == known.staleAcceptances.map { it.proof }) { "Missing stale recovery proof" }
        for (i in known.histories.indices) {
            val observed = histories[i].associateBy { it.id }
            require(known.histories[i].all { observed[it.id] == it }) { "Missing known epoch commit" }
        }
        for (i in known.ledgers.indices) {
            val previous = known.ledgers[i]
            val current = ledgers[i]
            require(previous.transition.link == current.transition.link &&
                current.proofs.take(previous.proofs.size) == previous.proofs) { "Missing known epoch or recovery proof" }
        }
    }

    companion object {
        // Prototype replay limits, NOT a compaction or offline-retention
        // policy. Reject excess before replay and never delete data to fit.
        const val MAX_LINKS = 8
        const val MAX_STALE_ACCEPTANCES = 16
        const val MAX_CHAIN_COMMITS = 8192
        private const val MAX_LINK_OBSERVATIONS = 256

        private fun canonical(scope: SyncScope, history: Collection<SyncCommit>): List<SyncCommit> {
            require(SyncHistory.plan(scope, history) !is SyncPlan.Blocked) { "Invalid epoch history" }
            return frozen(history.distinctBy { it.id }.sortedBy { it.id })
        }

        fun verify(origin: SyncScope, initialHistory: Collection<SyncCommit>, steps: List<SyncEpochChainStep>,
            known: SyncEpochChain? = null): SyncEpochChain {
            require(steps.size <= MAX_LINKS && initialHistory.size <= SyncGraph.MAX_OBSERVATIONS) { "Epoch chain limit" }
            val first = canonical(origin, initialHistory)
            require(first.none { it.kind == SyncCommitKind.RECOVERY }) { "Origin requires earlier recovery evidence" }
            require(SyncEpochTransition.withinBudget(first)) { "Origin history limit" }
            var chain = SyncEpochChain(origin, frozen(listOf(first)), emptyList(), emptySet())
            for (step in steps) chain = chain.advance(step)
            known?.let(chain::requireExtends)
            return chain
        }
    }
}
