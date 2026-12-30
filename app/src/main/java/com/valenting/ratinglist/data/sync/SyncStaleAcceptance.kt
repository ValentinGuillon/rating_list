package com.valenting.ratinglist.data.sync

import java.util.Collections

/** A result claim, not consent or a receipt of local application. The packet
 * and actual result commit must both be verified. Retain the exact old IDs
 * without inserting them into the closed original remote epoch graph. */
internal class SyncStaleAcceptance private constructor(
    val packageId: String, val source: SyncScope, val sourceAppliedId: String,
    val baseHeadId: String, val resultId: String, submitted: Set<String>
) {
    val submittedIds: Set<String> = Collections.unmodifiableSet(submitted.toSet())
    init {
        require(listOf(packageId, sourceAppliedId, baseHeadId, resultId).all(digest::matches))
        require(baseHeadId != resultId && submittedIds.isNotEmpty() && submittedIds.size <= SyncGraph.MAX_COMMITS && submittedIds.all(digest::matches))
    }
    fun encode(): ByteArray = listOf("RLS-STALE-ACCEPT-1", packageId, source.profileId, source.epochId,
        sourceAppliedId, baseHeadId, resultId, submittedIds.sorted().joinToString(",")).joinToString("\n")
        .toByteArray(Charsets.US_ASCII).also { require(it.size <= MAX_BYTES) }
    val id: String get() = syncBytesHash(encode())
    override fun equals(other: Any?) = other is SyncStaleAcceptance && id == other.id
    override fun hashCode() = id.hashCode()

    companion object {
        const val MAX_BYTES = 136 * 1024
        private val digest = Regex("[0-9a-f]{64}")
        fun decode(bytes: ByteArray): SyncStaleAcceptance {
            require(bytes.size in 1..MAX_BYTES)
            val parts = bytes.toString(Charsets.US_ASCII).split('\n')
            require(parts.size == 8 && parts[0] == "RLS-STALE-ACCEPT-1")
            val ids = parts[7].split(',')
            require(ids.size <= SyncGraph.MAX_COMMITS && ids == ids.distinct().sorted())
            return SyncStaleAcceptance(parts[1], SyncScope(parts[2], parts[3]), parts[4], parts[5], parts[6], ids.toSet())
                .also { require(it.encode().contentEquals(bytes)) }
        }
        internal fun from(packet: SyncStaleRecoveryPackage, result: SyncCommit) = SyncStaleAcceptance(
            packet.id, packet.source, packet.sourceAppliedId, packet.remoteHeadId, result.id, packet.coveredCandidateIds)
    }
}

/** Verified bounded acceptance plan. Prior accepted results remain in the
 * exact base, including their supplemental commits and proof markers.
 * Earlier-epoch receipts remain evidence, not new active-epoch introductions. */
internal class SyncStaleAcceptancePlan private constructor(val target: SyncRemoteTarget,
    val base: SyncEpochChain, val packet: SyncStaleRecoveryPackage, val commit: SyncCommit,
    val proof: SyncStaleAcceptance) {
    val requiredImages: Set<String> get() = packet.requiredImageHashes

    /** Require actual materialized result bytes, preserve existing graph,
     * forbid unproved marked changes, and reserve even identities introduced
     * and removed inside the imported packet. Later ordinary descendants and
     * branches are allowed, with the usual graph/merge validation. */
    fun verifyResult(active: Collection<SyncCommit>): List<SyncCommit> {
        require(active.size <= SyncGraph.MAX_OBSERVATIONS && active.groupBy { it.id }.values.all { group -> group.all { it == group.first() } })
        val observed = active.associateBy { it.id }
        require(base.activeHistory.all { observed[it.id] == it } && observed[commit.id] == commit) { "Missing stale recovery result or base" }
        val permitted = base.activeHistory.filter { it.kind == SyncCommitKind.RECOVERY }.map { it.id }.toSet() + commit.id
        require(observed.values.filter { it.kind == SyncCommitKind.RECOVERY }.map { it.id }.toSet() == permitted) { "Missing or competing stale recovery proof" }
        require(SyncHistory.plan(base.activeScope, active) !is SyncPlan.Blocked) { "Invalid stale recovery result history" }
        val graph = requireNotNull(SyncGraph.build(observed))
        val prior = base.retainedHistories.dropLast(1).flatten()
        require(prior.size + observed.size + packet.unpublished.size <= SyncEpochChain.MAX_CHAIN_COMMITS &&
            SyncEpochTransition.withinBudget(prior + observed.values + packet.unpublished)) { "Combined stale recovery history limit" }
        // Preserve the original owner of every identity introduced inside
        // any supplemental history, even if the latest recovery removed it.
        val reserved = mutableMapOf<SyncEntityKey, String>()
        for (accepted in (base.staleAcceptances + this).filter { it.commit.scope == base.activeScope }) {
            val source = accepted.base.retainedHistories.single { it.first().scope == accepted.packet.source }
            val introduced = SyncEpochTransition.entityUnion(accepted.packet.unpublished) - SyncEpochTransition.entityUnion(source)
            for (key in introduced) require(reserved.put(key, accepted.commit.id) == null) { "Repeated stale identity origin" }
        }
        val keys = mutableMapOf<String, Set<SyncEntityKey>>()
        for (c in graph.commits) {
            val current = syncEntityKeys(c.content)
            require(current.none { it in base.retiredBeforeActive }) { "Previously retired identity in stale recovery history" }
            val inherited = c.parents.flatMap { keys.getValue(it) }.toSet()
            require((current - inherited).all { key -> reserved[key]?.let { it == c.id } ?: true }) { "Independently reused stale recovery identity" }
            keys[c.id] = current
        }
        return frozen(graph.commits.sortedBy { it.id })
    }

    companion object {
        private fun fromVerified(target: SyncRemoteTarget, base: SyncEpochChain, packet: SyncStaleRecoveryPackage): SyncStaleAcceptancePlan {
            require(base.staleAcceptances.size < SyncEpochChain.MAX_STALE_ACCEPTANCES && base.origin == target.scope && base.readyHead()?.id == packet.remoteHeadId)
            require(base.ledgers.all { it.uncoveredOldIds.isEmpty() })
            val binding = syncBytesHash("RLS-STALE-RESULT-1\n${packet.id}".toByteArray(Charsets.US_ASCII))
            val commit = SyncCommit.create(base.activeScope, listOf(packet.remoteHeadId), packet.content, SyncCommitKind.RECOVERY, binding)
            val plan = SyncStaleAcceptancePlan(target, base, packet, commit, SyncStaleAcceptance.from(packet, commit))
            SyncChainManifest.from(base.completeStale(plan, base.activeHistory + commit)).encode() // preflight durable evidence size
            return plan
        }
        fun prepare(target: SyncRemoteTarget, base: SyncEpochChain, bytes: ByteArray) =
            fromVerified(target, base, SyncStaleRecoveryPackage.verify(bytes, target, base))

        /** Independently reconstruct the original canonical package from the
         * exact old committed rows and exact base. Missing or substituted
         * old rows, wrong account or a forged result all fail closed. */
        fun reconstruct(target: SyncRemoteTarget, base: SyncEpochChain, proof: SyncStaleAcceptance,
            submitted: List<SyncCommit>): SyncStaleAcceptancePlan {
            require(submitted.map { it.id }.toSet() == proof.submittedIds && submitted.size == proof.submittedIds.size)
            val packet = SyncStaleRecoveryPackage.reconstruct(target, base, proof.source, proof.sourceAppliedId, submitted)
            val plan = fromVerified(target, base, packet)
            require(plan.proof == proof) { "Wrong stale acceptance proof" }
            return plan
        }
    }
}
