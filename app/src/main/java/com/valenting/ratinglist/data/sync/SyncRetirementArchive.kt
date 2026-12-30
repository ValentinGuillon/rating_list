package com.valenting.ratinglist.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Collections

/** Exact, account-bound archival representation of a fully covered history.
 * This contains the actual canonical commits, including supplemental old
 * commits, not just a set of hashes. Original image bytes are NOT embedded.
 * It is neither a live observation, a new generation nor permission to
 * remove records or originals. An unseen offline edit may still exist. */
internal class SyncRetirementArchive private constructor(
    val target: SyncRemoteTarget, val chain: SyncEpochChain, val head: SyncCommit,
    val manifest: SyncChainManifest, private val encoded: ByteArray
) {
    val id: String = syncBytesHash(encoded)
    val byteSize: Int get() = encoded.size
    val requiredImageHashes: Set<String> get() = chain.requiredImageHashes
    val currentImageHashes: Set<String> get() = head.content.imageHashes
    // Historical-only does NOT mean unused. Other profiles, backups,
    // proposals, offline edits and future recovery can still require them.
    val historicalOnlyImageHashes: Set<String> get() = Collections.unmodifiableSet(requiredImageHashes - currentImageHashes)
    val retiredIdentities: Set<SyncEntityKey> get() = Collections.unmodifiableSet(
        SyncEpochTransition.entityUnion(chain.retainedHistories.flatten()) - syncEntityKeys(head.content))
    fun encode(): ByteArray = encoded.copyOf()

    /** Exact archived coverage of one supplied replica history. No inference
     * about unreported edits, registration, consent or current live state. */
    fun coversExact(scope: SyncScope, local: Collection<SyncCommit>, appliedId: String, hasDeferredLocal: Boolean): Boolean {
        if (hasDeferredLocal || local.isEmpty() || local.size > SyncGraph.MAX_COMMITS ||
            local.map { it.id }.distinct().size != local.size) return false
        val archived = chain.retainedHistories.singleOrNull { it.first().scope == scope }?.associateBy { it.id } ?: return false
        if (local.any { archived[it.id] != it }) return false
        val plan = SyncHistory.plan(scope, local, setOf(appliedId)) as? SyncPlan.Ready ?: return false
        return !plan.newCommit && plan.commit.id == appliedId
    }

    fun requireExact(expectedTarget: SyncRemoteTarget, current: SyncEpochChain) {
        require(target == expectedTarget && head == current.readyHead() && manifest == SyncChainManifest.from(current) &&
            chain.retainedHistories == current.retainedHistories) { "Changed retirement archive scope or history" }
    }

    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 64 * 1024 * 1024
        private const val MAGIC = 0x524C5341 // RLSA
        private val digest = Regex("[0-9a-f]{64}")

        private fun targetHash(target: SyncRemoteTarget): String {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeUTF("RLS-ARCHIVE-TARGET-1")
                out.writeUTF(target.accountId); out.writeUTF(target.namespace)
                out.writeUTF(target.scope.profileId); out.writeUTF(target.scope.epochId)
            }
            return syncBytesHash(bytes.toByteArray())
        }

        private fun cleanHead(target: SyncRemoteTarget, chain: SyncEpochChain): SyncCommit {
            require(chain.origin == target.scope && chain.ledgers.all { it.uncoveredOldIds.isEmpty() }) { "Uncovered archival history" }
            require(chain.staleAcceptances.all { it.target == target }) { "Wrong archive account" }
            val head = requireNotNull(chain.readyHead()) { "Archive requires materialized conflict-free head" }
            require(chain.checkpointAncestry(head.id)?.size == chain.activeHistory.size) { "Archive requires complete active ancestry" }
            return head
        }

        private fun ordered(history: Collection<SyncCommit>): List<SyncCommit> {
            require(history.isNotEmpty() && history.size <= SyncGraph.MAX_COMMITS && history.map { it.id }.distinct().size == history.size)
            return requireNotNull(SyncGraph.build(history.associateBy { it.id })).commits
        }

        private fun DataOutputStream.writeDigest(value: String) {
            require(digest.matches(value)); write(value.toByteArray(Charsets.US_ASCII))
        }
        private fun DataInputStream.readDigest(): String = ByteArray(64).also(::readFully)
            .toString(Charsets.US_ASCII).also { require(digest.matches(it)) }

        /** Sender is responsible for current local/remote receipt checks.
         * Encoding is deterministic, independent of input observation order. */
        fun prepare(target: SyncRemoteTarget, chain: SyncEpochChain): SyncRetirementArchive {
            val head = cleanHead(target, chain)
            val manifest = SyncChainManifest.from(chain)
            val rawManifest = manifest.encode().toByteArray(Charsets.US_ASCII)
            val histories = chain.retainedHistories
            require(histories.indices.all { i -> histories[i].map { it.id }.toSet() == manifest.retainedIds[i] })
            val bytes = ByteArrayOutputStream()
            val budget = SyncHistoryBudget()
            DataOutputStream(bytes).use { out ->
                out.writeInt(MAGIC); out.writeInt(VERSION); out.writeDigest(targetHash(target)); out.writeDigest(head.id)
                out.writeInt(rawManifest.size); out.write(rawManifest)
                histories.forEach { history ->
                    out.writeInt(history.size)
                    val known = mutableMapOf<String, SyncCommit>()
                    for (c in ordered(history)) {
                        require(budget.add(c.content)) { "Archive logical replay limit" }
                        val wire = SyncWireCommit.encode(c, known)
                        require(68L + wire.size <= MAX_BYTES.toLong() - bytes.size()) { "Archive wire limit" }
                        out.writeDigest(c.id); out.writeInt(wire.size); out.write(wire)
                        known[c.id] = c
                    }
                }
            }
            require(bytes.size() <= MAX_BYTES)
            return SyncRetirementArchive(target, chain, head, manifest, bytes.toByteArray())
        }

        /** Independently reconstruct all wire records and proof ancestry.
         * No live history or unverified caller-provided base is required.
         * This validates archival metadata and content, not original bytes
         * referenced by image hashes or the completeness of a live listing. */
        fun verify(bytes: ByteArray, target: SyncRemoteTarget, expectedId: String): SyncRetirementArchive {
            require(bytes.size in 140..MAX_BYTES && digest.matches(expectedId)) { "Wrong archive identity or size" }
            // Hash, parse and retain the same privately owned byte snapshot.
            val snapshot = bytes.copyOf()
            require(syncBytesHash(snapshot) == expectedId) { "Wrong archive identity" }
            val input = DataInputStream(ByteArrayInputStream(snapshot))
            require(input.readInt() == MAGIC && input.readInt() == VERSION && input.readDigest() == targetHash(target)) { "Wrong archive protocol or target" }
            val headId = input.readDigest()
            val manifestSize = input.readInt()
            require(manifestSize in 1..SyncChainManifest.MAX_CHARS && manifestSize <= input.available())
            val raw = ByteArray(manifestSize).also(input::readFully)
            val manifest = SyncChainManifest.decode(raw.toString(Charsets.US_ASCII))
            require(manifest.origin == target.scope && manifest.encode().toByteArray(Charsets.US_ASCII).contentEquals(raw))
            val budget = SyncHistoryBudget()
            val histories = manifest.retainedIds.mapIndexed { index, ids ->
                val count = input.readInt()
                require(count == ids.size && count in 1..SyncGraph.MAX_COMMITS)
                val known = LinkedHashMap<String, SyncCommit>()
                repeat(count) {
                    val id = input.readDigest(); val length = input.readInt()
                    require(id in ids && id !in known && length in 12..SyncWireCommit.MAX_BYTES && length <= input.available())
                    val record = SyncWireCommit.parse(ByteArray(length).also(input::readFully))
                    require(record.scope == manifest.scopes[index])
                    val commit = record.materialize(id, known)
                    require(budget.add(commit.content)) { "Archive logical replay limit" }
                    known[id] = commit
                }
                require(known.keys == ids && ordered(known.values).map { it.id } == known.keys.toList()) { "Noncanonical archive history order" }
                frozen(known.values.sortedBy { it.id })
            }
            require(input.available() == 0) { "Trailing archive bytes" }
            val chain = manifest.replay(histories, target)
            require(SyncChainManifest.from(chain) == manifest && chain.retainedHistories == histories) { "Archive does not reproduce exact history" }
            val head = cleanHead(target, chain)
            require(head.id == headId) { "Wrong archive head" }
            return SyncRetirementArchive(target, chain, head, manifest, snapshot)
        }
    }
}
