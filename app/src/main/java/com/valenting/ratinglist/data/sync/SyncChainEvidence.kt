package com.valenting.ratinglist.data.sync

import java.util.Base64

/** A bounded canonical index into verified histories, not a substitute for
 * verifying the actual commits. Stored in separate applied/observed rows so
 * one SQLite cursor row never contains two large manifests. */
internal data class SyncChainManifest private constructor(val origin: SyncScope,
    val ids: List<Set<String>>, val links: List<SyncEpochLink>, val proofs: List<List<SyncRecoveryProof>>, val staleAcceptances: List<SyncStaleAcceptance> = emptyList()) {
    val staleAcceptance: SyncStaleAcceptance? get() = staleAcceptances.lastOrNull()
    // Supplemental commits remain separate from the closed causal graphs.
    val retainedIds: List<Set<String>> get() = ids.mapIndexed { i, set ->
        set + staleAcceptances.filter { it.source == scopes[i] }.flatMap { it.submittedIds }
    }
    val scopes get() = listOf(origin) + links.map { it.successor }
    init {
        require(links.size in 0..SyncEpochChain.MAX_LINKS && ids.size == links.size + 1 && proofs.size == links.size)
        require(ids.all { it.isNotEmpty() && it.size <= SyncGraph.MAX_COMMITS && it.all(digest::matches) })
        require(ids.sumOf { it.size } <= SyncEpochChain.MAX_CHAIN_COMMITS && ids.flatten().distinct().size == ids.sumOf { it.size })
        require(scopes.distinct().size == scopes.size && links.indices.all { links[it].source == scopes[it] })
        require(links.indices.all { i -> links[i].predecessorId in ids[i] && links[i].successorRootId in ids[i + 1] &&
            proofs[i].size <= SyncRecoveryProof.MAX_PROOFS && proofs[i].all { it.linkId == links[i].id && it.resultId in ids[i+1] } &&
            proofs[i].map { it.id }.distinct().size == proofs[i].size })
        require(staleAcceptances.size <= SyncEpochChain.MAX_STALE_ACCEPTANCES &&
            staleAcceptances.map { it.resultId }.distinct().size == staleAcceptances.size &&
            staleAcceptances.map { it.packageId }.distinct().size == staleAcceptances.size)
        val submitted = staleAcceptances.flatMap { it.submittedIds }
        require(submitted.distinct().size == submitted.size && submitted.none { id -> ids.any { id in it } })
        val positions = staleAcceptances.map { receipt ->
            val index = ids.indexOfFirst { receipt.resultId in it }
            require(index > 0 && receipt.baseHeadId in ids[index] && receipt.source in scopes.take(index))
            index
        }
        require(positions == positions.sorted())
        require(retainedIds.sumOf { it.size } <= SyncEpochChain.MAX_CHAIN_COMMITS && retainedIds.all { it.size <= SyncGraph.MAX_COMMITS })
    }
    fun encode(): String = buildString {
        append(when { staleAcceptances.isEmpty() -> "RLS-CHAIN-1\n"; staleAcceptances.any { it.resultId !in ids.last() } -> "RLS-CHAIN-4\n"; staleAcceptances.size == 1 -> "RLS-CHAIN-2\n"; else -> "RLS-CHAIN-3\n" }).append(origin.profileId).append('\n').append(origin.epochId).append('\n')
        append(ids.first().sorted().joinToString(","))
        for (i in links.indices) {
            append('\n').append(b64(links[i].encode())).append('\n')
            append(proofs[i].joinToString(",") { b64(it.encode()) }).append('\n')
            append(ids[i+1].sorted().joinToString(","))
        }
        if (staleAcceptances.isNotEmpty()) append('\n').append(staleAcceptances.joinToString(",") { b64(it.encode()) })
    }.also { require(it.length <= MAX_CHARS) { "Chain evidence limit" } }

    /** Exact prefix including every previously seen commit and completed
     * proof. Later observations can extend a graph, never forget it. */
    fun requireExtends(known: SyncChainManifest) {
        require(origin == known.origin && ids.size >= known.ids.size && links.take(known.links.size) == known.links &&
            known.ids.indices.all { ids[it].containsAll(known.ids[it]) } &&
            known.proofs.indices.all { proofs[it].take(known.proofs[it].size) == known.proofs[it] } &&
            staleAcceptances.take(known.staleAcceptances.size) == known.staleAcceptances) { "Missing known chain evidence" }
    }

    /** Stored historical partitions must be exact; the active graph can
     * additionally contain local edits or a not-yet-published merge. */
    fun replay(histories: List<List<SyncCommit>>, target: SyncRemoteTarget? = null): SyncEpochChain {
        require(histories.size == ids.size && histories.indices.all { i ->
            histories[i].all { it.scope == scopes[i] } && histories[i].map { it.id }.toSet().let {
                if (i == histories.lastIndex) it.containsAll(retainedIds[i]) else it == retainedIds[i]
            }
        }) { "Incomplete stored chain" }
        if (staleAcceptances.isEmpty()) return SyncEpochChain.verify(origin, histories.first(), links.indices.map { i ->
            SyncEpochChainStep(listOf(links[i]), histories[i+1], proofs[i])
        })
        val account = requireNotNull(target) { "Missing stale recovery account" }
        require(account.scope == origin)
        var chain = SyncEpochChain.verify(origin, histories.first().filter { it.id in ids.first() }, emptyList())
        for (index in 1..links.size) {
            val active = if (index == links.size) histories[index] else histories[index].filter { it.id in ids[index] }
            val edge = links[index-1]
            val edgeProofs = proofs[index-1]
            val receipts = staleAcceptances.filter { it.resultId in ids[index] }
            if (receipts.isEmpty()) {
                chain = chain.advance(SyncEpochChainStep(listOf(edge), active, edgeProofs))
                continue
            }
            require(SyncHistory.plan(scopes[index], active) !is SyncPlan.Blocked)
            val graph = requireNotNull(SyncGraph.build(active.associateBy { it.id }))
            var verified: SyncEpochChain? = null
            for (receipt in receipts) {
                val baseActive = graph.commits.filter { graph.isAncestor(it.id, receipt.baseHeadId) }
                val base = verified?.withActiveHistory(baseActive) ?: chain.advance(SyncEpochChainStep(listOf(edge), baseActive, edgeProofs))
                val submitted = histories[scopes.indexOf(receipt.source)].filter { it.id in receipt.submittedIds }
                val plan = SyncStaleAcceptancePlan.reconstruct(account, base, receipt, submitted)
                val resultHistory = graph.commits.filter { graph.isAncestor(it.id, receipt.resultId) }
                verified = base.completeStale(plan, resultHistory)
            }
            chain = requireNotNull(verified).withActiveHistory(active)
        }
        require(SyncChainManifest.from(chain).let { it.requireExtends(this); it.staleAcceptances == staleAcceptances })
        return chain
    }

    companion object {
        // 8,192 SHA-256 IDs and 512 bounded proof records fit below this
        // guard. ASCII only; considerably below a typical 2 MiB CursorWindow.
        const val MAX_CHARS = 900 * 1024
        private val digest = Regex("[0-9a-f]{64}")
        private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun un64(raw: String, max: Int): ByteArray {
            require(raw.length in 1..((max * 4 + 2) / 3))
            return Base64.getUrlDecoder().decode(raw).also { require(it.size <= max && b64(it) == raw) }
        }
        private fun ids(raw: String): Set<String> {
            require(raw.length in 64..(SyncGraph.MAX_COMMITS * 65 - 1))
            val list = raw.split(',')
            require(list == list.distinct().sorted() && list.all(digest::matches))
            return list.toSet()
        }
        fun plain(scope: SyncScope, ids: Set<String>) = SyncChainManifest(scope, listOf(ids), emptyList(), emptyList())
        fun from(chain: SyncEpochChain) = SyncChainManifest(chain.origin,
            chain.histories.map { h -> h.map { it.id }.toSet() }, chain.ledgers.map { it.transition.link }, chain.ledgers.map { it.proofs }, chain.staleAcceptances.map { it.proof })
        fun decode(raw: String): SyncChainManifest {
            require(raw.length <= MAX_CHARS)
            val allLines = raw.split('\n')
            val receipts = when (allLines.first()) {
                "RLS-CHAIN-1" -> emptyList()
                "RLS-CHAIN-2", "RLS-CHAIN-3", "RLS-CHAIN-4" -> {
                    require(allLines.size >= 8)
                    val parts = allLines.last().split(',')
                    require(parts.size in 1..SyncEpochChain.MAX_STALE_ACCEPTANCES &&
                        (allLines.first() == "RLS-CHAIN-4" || (allLines.first() == "RLS-CHAIN-2") == (parts.size == 1)))
                    parts.map { SyncStaleAcceptance.decode(un64(it, SyncStaleAcceptance.MAX_BYTES)) }
                }
                else -> error("Unsupported chain manifest")
            }
            val lines = if (receipts.isEmpty()) allLines else allLines.dropLast(1)
            require(lines.size in 4..(4+3*SyncEpochChain.MAX_LINKS) && (lines.size-4)%3 == 0)
            val origin = SyncScope(lines[1], lines[2])
            val allIds = mutableListOf(ids(lines[3])); val links = mutableListOf<SyncEpochLink>(); val proofs = mutableListOf<List<SyncRecoveryProof>>()
            for (i in 4 until lines.size step 3) {
                links += SyncEpochLink.decode(un64(lines[i], SyncEpochLink.MAX_BYTES))
                val parts = if (lines[i+1].isEmpty()) emptyList() else lines[i+1].split(',')
                require(parts.size <= SyncRecoveryProof.MAX_PROOFS)
                proofs += parts.map { SyncRecoveryProof.decode(un64(it, SyncRecoveryProof.MAX_BYTES)) }
                allIds += ids(lines[i+2])
            }
            return SyncChainManifest(origin, allIds, links, proofs, receipts).also { require(it.encode() == raw) }
        }
    }
}

/** Account-bound, verified input. The transport must still obtain a fresh
 * complete observation; this is not an authentication or network receipt. */
internal data class SyncChainObservation(val target: SyncRemoteTarget, val chain: SyncEpochChain, val readId: String?) {
    constructor(target: SyncRemoteTarget, chain: SyncEpochChain) : this(target, chain, null)
}

internal data class SyncLocalChain(val observed: SyncChainEvidenceRow, val applied: SyncChainEvidenceRow?,
    val archived: List<List<SyncCommit>>) {
    val manifest get() = applied?.let { SyncChainManifest.decode(it.evidence) }
    fun verifyActive(active: List<SyncCommit>): SyncEpochChain? {
        val row = applied ?: return null
        val m = SyncChainManifest.decode(row.evidence)
        return m.replay(archived + listOf(active), SyncRemoteTarget(row.accountId, row.namespace, m.origin))
    }
}

internal data class SyncChainApplication(val observation: SyncChainObservation, val plan: SyncPlan,
    val active: List<SyncCommit>) {
    val requiredImages: Set<String> get() = buildSet {
        addAll(observation.chain.requiredImageHashes)
        active.forEach { addAll(it.content.imageHashes) }
        if (plan is SyncPlan.Ready) addAll(plan.commit.content.imageHashes)
    }
}

internal fun SyncJournalSnapshot.chainObservationRow(observation: SyncChainObservation): SyncChainEvidenceRow {
    // Legacy one-hop prototype receipts are not silently converted or erased.
    if (epochReceipt != null || recoveryReceipt != null || handoffObservation != null) throw SyncEpochRecoveryRequired()
    val row = enrollment
    val remote = observation.chain
    if (observation.target != SyncRemoteTarget(row.accountId, row.namespace, remote.origin) || remote.origin.profileId != row.profileId)
        throw SyncJournalStale()
    if (remote.acceptedStale?.target?.let { it != observation.target } == true) throw SyncJournalStale()
    val fence = chainReadFence
    if (fence == null) {
        if (remote.acceptedStale != null || observation.readId != null) throw SyncJournalStale()
    } else fence.requireCovered(observation.target, remote, observation.readId)
    val manifest = SyncChainManifest.from(remote)
    localChain?.let { manifest.requireExtends(SyncChainManifest.decode(it.observed.evidence)) }
    val scope = SyncScope(row.profileId, row.epochId)
    val index = manifest.scopes.indexOf(scope)
    if (index < 0 || (localChain == null && index != 0)) throw SyncEpochRecoveryRequired()
    val known = remote.retainedHistories[index].associateBy { it.id }
    // Observing a future epoch does not acknowledge pending local edits.
    if (commits.filterNot { it.id in pendingIds }.any { known[it.id] != it }) throw SyncEpochRecoveryRequired()
    return SyncChainEvidenceRow(slot = "observed", accountId = row.accountId, namespace = row.namespace,
        replicaId = row.replicaId, evidence = manifest.encode())
}

internal fun SyncJournalSnapshot.prepareChain(observation: SyncChainObservation): SyncChainApplication {
    if (deferredLocal != null) throw SyncJournalDeferred()
    if (chainObservationRow(observation) != localChain?.observed) throw SyncJournalStale()
    val remote = observation.chain
    if (remote.ledgers.any { it.uncoveredOldIds.isNotEmpty() }) throw SyncEpochRecoveryRequired()
    val scope = SyncScope(enrollment.profileId, enrollment.epochId)
    val index = remote.histories.indexOfFirst { it.first().scope == scope }
    val old = remote.retainedHistories[index].associateBy { it.id }
    val crossing = scope != remote.activeScope
    if (crossing && commits.any { old[it.id] != it }) throw SyncEpochRecoveryRequired()
    val active = if (crossing) remote.activeHistory else (commits + remote.activeHistory).also { all ->
        require(all.groupBy { it.id }.values.all { entries -> entries.all { it == entries.first() } })
    }.distinctBy { it.id }
    val manifest = SyncChainManifest.from(remote)
    manifest.replay(remote.retainedHistories.dropLast(1) + listOf(active), observation.target)
    val plan = SyncHistory.plan(remote.activeScope, active, if (crossing) emptySet() else setOf(applied.id))
    if (plan is SyncPlan.Blocked) throw SyncJournalBlocked(plan.reason)
    // Crossing epochs is allowed only onto an actual remotely materialized
    // head. Conflicts/new merges within the active epoch retain local work.
    if (crossing && (plan !is SyncPlan.Ready || plan.newCommit)) throw SyncEpochRecoveryRequired()
    val materialized = if (plan is SyncPlan.Ready && plan.newCommit) active + plan.commit else active
    manifest.replay(remote.retainedHistories.dropLast(1) + listOf(materialized), observation.target)
    return SyncChainApplication(observation, plan, frozen(materialized))
}
