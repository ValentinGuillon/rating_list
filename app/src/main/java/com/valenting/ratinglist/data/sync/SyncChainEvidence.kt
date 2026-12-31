package com.valenting.ratinglist.data.sync

/** Bounded canonical index of the verified current generation. Its existing
 * four-line public encoding is unchanged. Earlier multi-epoch/proposal
 * encodings are unsupported, never interpreted as an empty history. */
internal data class SyncChainManifest private constructor(val origin: SyncScope, val ids: Set<String>) {
    init { require(ids.isNotEmpty() && ids.size <= SyncGraph.MAX_COMMITS && ids.all(digest::matches)) }

    fun encode(): String = listOf("RLS-CHAIN-1", origin.profileId, origin.epochId, ids.sorted().joinToString(","))
        .joinToString("\n").also { require(it.length <= MAX_CHARS) }

    fun requireExtends(known: SyncChainManifest) {
        require(origin == known.origin && ids.containsAll(known.ids)) { "Missing known chain evidence" }
    }

    /** Additional local, unpublished descendants may extend the observed set. */
    fun replay(history: List<SyncCommit>): SyncEpochChain {
        require(history.all { it.scope == origin } && history.map { it.id }.toSet().containsAll(ids)) { "Incomplete stored chain" }
        return SyncEpochChain.verify(origin, history)
    }

    companion object {
        const val MAX_CHARS = 900 * 1024
        private val digest = Regex("[0-9a-f]{64}")
        fun plain(scope: SyncScope, ids: Set<String>) = SyncChainManifest(scope, ids.toSet())
        fun from(chain: SyncEpochChain) = plain(chain.origin, chain.activeHistory.map { it.id }.toSet())
        fun decode(raw: String): SyncChainManifest {
            require(raw.length <= MAX_CHARS)
            val lines = raw.split('\n')
            require(lines.size == 4 && lines.first() == "RLS-CHAIN-1") { "Unsupported chain manifest" }
            require(lines[3].length in 64..(SyncGraph.MAX_COMMITS * 65 - 1))
            val ids = lines[3].split(',')
            require(ids == ids.distinct().sorted() && ids.all(digest::matches))
            return plain(SyncScope(lines[1], lines[2]), ids.toSet()).also { require(it.encode() == raw) }
        }
    }
}

/** Account-bound, verified input. The transport must still obtain a fresh
 * complete observation; this is not an authentication or network receipt. */
internal data class SyncChainObservation(val target: SyncRemoteTarget, val chain: SyncEpochChain,
    val readId: String? = null, val omittedImages: Set<String> = emptySet()) {
    init { require(omittedImages == chain.omittedOriginals(omittedImages)) }
    val requiredImages: Set<String> get() = chain.requiredImageHashes - omittedImages
}

internal data class SyncLocalChain(val observed: SyncChainEvidenceRow, val applied: SyncChainEvidenceRow?) {
    val manifest get() = applied?.let { SyncChainManifest.decode(it.evidence) }
    fun verifyActive(active: List<SyncCommit>): SyncEpochChain? {
        val row = applied ?: return null
        val m = SyncChainManifest.decode(row.evidence)
        return m.replay(active)
    }
}

internal data class SyncChainApplication(val observation: SyncChainObservation, val plan: SyncPlan,
    val active: List<SyncCommit>, val locallyAppliedImages: Set<String> = emptySet()) {
    val requiredImages: Set<String> get() = buildSet {
        addAll(observation.requiredImages)
        addAll(syncRequiredOriginals(observation.chain.activeScope, active, observation.omittedImages))
        // A conflict may leave the old materialized local profile on screen.
        // Do not discard its originals simply because the remote removed them.
        addAll(locallyAppliedImages)
    }
}

internal fun SyncJournalSnapshot.chainObservationRow(observation: SyncChainObservation): SyncChainEvidenceRow {
    val row = enrollment
    val remote = observation.chain
    if (observation.target != SyncRemoteTarget(row.accountId, row.namespace, remote.origin) || remote.origin.profileId != row.profileId)
        throw SyncJournalStale()
    val fence = chainReadFence
    if (fence == null) {
        if (observation.readId != null) throw SyncJournalStale()
    } else fence.requireCovered(observation.target, remote, observation.readId)
    val manifest = SyncChainManifest.from(remote)
    localChain?.let { manifest.requireExtends(SyncChainManifest.decode(it.observed.evidence)) }
    val scope = SyncScope(row.profileId, row.epochId)
    if (scope != manifest.origin) throw SyncEpochRecoveryRequired()
    val known = remote.activeHistory.associateBy { it.id }
    // An observation does not acknowledge pending local edits.
    if (commits.filterNot { it.id in pendingIds }.any { known[it.id] != it }) throw SyncEpochRecoveryRequired()
    return SyncChainEvidenceRow(slot = "observed", accountId = row.accountId, namespace = row.namespace,
        replicaId = row.replicaId, evidence = manifest.encode())
}

internal fun SyncJournalSnapshot.prepareChain(observation: SyncChainObservation): SyncChainApplication {
    if (deferredLocal != null) throw SyncJournalDeferred()
    if (chainObservationRow(observation) != localChain?.observed) throw SyncJournalStale()
    val remote = observation.chain
    val scope = SyncScope(enrollment.profileId, enrollment.epochId)
    if (scope != remote.origin) throw SyncEpochRecoveryRequired()
    val active = (commits + remote.activeHistory).also { all ->
        require(all.groupBy { it.id }.values.all { entries -> entries.all { it == entries.first() } })
    }.distinctBy { it.id }
    val manifest = SyncChainManifest.from(remote)
    manifest.replay(active)
    val plan = SyncHistory.plan(remote.activeScope, active, setOf(applied.id))
    if (plan is SyncPlan.Blocked) throw SyncJournalBlocked(plan.reason)
    val materialized = if (plan is SyncPlan.Ready && plan.newCommit) active + plan.commit else active
    manifest.replay(materialized)
    return SyncChainApplication(observation, plan, frozen(materialized), applied.content.imageHashes)
}
