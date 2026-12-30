package com.valenting.ratinglist.data.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Collections

/** Transferable, independently checkable proposal for compatible, unpublished
 * old-epoch work. Not an applied commit, consent, receipt, enrollment or
 * permission to overwrite data. It never amends a closed remote history.
 * Exact chain binding intentionally requires re-review after any new change. */
internal class SyncStaleRecoveryPackage private constructor(
    val source: SyncScope, val sourceAppliedId: String, val acknowledgedSourceId: String,
    val remoteHeadId: String, val sourceHeadId: String, val content: SyncContent,
    unpublished: List<SyncCommit>, requiredImages: Set<String>, private val encoded: ByteArray
) {
    val unpublished = frozen(unpublished)
    // Submitted IDs only; no receipt or actual coverage is implied.
    val coveredCandidateIds: Set<String> = Collections.unmodifiableSet(unpublished.map { it.id }.toSet())
    val requiredImageHashes: Set<String> = Collections.unmodifiableSet(requiredImages.toSet())
    val id: String = syncBytesHash(encoded)
    val byteSize: Int get() = encoded.size
    fun encode(): ByteArray = encoded.copyOf()

    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 32 * 1024 * 1024
        private const val MAGIC = 0x524C5350 // RLSP
        private val digest = Regex("[0-9a-f]{64}")

        private fun targetHash(target: SyncRemoteTarget): String {
            // Domain separation and length prefixes; no device label, token,
            // preferences, activation or local backup receipt in this packet.
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeUTF("RLS-STALE-TARGET-1")
                out.writeUTF(target.accountId); out.writeUTF(target.namespace)
                out.writeUTF(target.scope.profileId); out.writeUTF(target.scope.epochId)
            }
            return syncBytesHash(bytes.toByteArray())
        }
        private fun chainHash(chain: SyncEpochChain) = syncBytesHash(
            SyncChainManifest.from(chain).encode().toByteArray(Charsets.US_ASCII))

        /** Sender must obtain this from the exact current checked journal.
         * Include all unseen commits, not just the tip or resulting content. */
        fun prepare(review: SyncStaleRecoveryReview): SyncStaleRecoveryPackage {
            require(review.reason == SyncStaleReviewReason.COMPATIBLE_PREVIEW && review.local.deferredLocal == null)
            val remote = review.observation.chain
            val source = remote.retainedHistories[review.sourceIndex]
            val sourceIds = source.map { it.id }.toSet()
            val extra = review.local.commits.filterNot { it.id in sourceIds }
            val packet = build(review.observation.target, remote, review.sourceIndex, review.local.applied.id, extra)
            require(packet.content == review.preview && packet.coveredCandidateIds == review.uncoveredLocalIds &&
                packet.acknowledgedSourceId == review.acknowledgedSource.id && packet.remoteHeadId == review.remoteHead?.id &&
                packet.requiredImageHashes == review.requiredImageHashes)
            return packet
        }

        internal fun reconstruct(target: SyncRemoteTarget, chain: SyncEpochChain, source: SyncScope,
            applied: String, extra: List<SyncCommit>): SyncStaleRecoveryPackage =
            build(target, chain, chain.histories.indexOfFirst { it.first().scope == source }, applied, extra)

        private fun build(target: SyncRemoteTarget, chain: SyncEpochChain, index: Int,
            applied: String, extra: List<SyncCommit>): SyncStaleRecoveryPackage {
            require(chain.staleAcceptances.size < SyncEpochChain.MAX_STALE_ACCEPTANCES && target.scope == chain.origin && index in 0 until chain.histories.lastIndex)
            val history = chain.retainedHistories[index]
            val scope = history.first().scope
            val known = history.associateBy { it.id }
            require(extra.isNotEmpty() && extra.size <= SyncGraph.MAX_COMMITS && extra.map { it.id }.distinct().size == extra.size &&
                extra.all { it.scope == scope && it.id !in known && it.kind != SyncCommitKind.RECOVERY })
            val combined = history + extra
            val checked = calculateStaleRecovery(chain, index, extra, applied)
            require(checked.reason == SyncStaleReviewReason.COMPATIBLE_PREVIEW) { "Incompatible stale recovery proposal" }
            val content = requireNotNull(checked.preview)
            val sourceHead = (checked.plan as SyncPlan.Ready).commit.id
            val base = chain.acknowledgedSource(index).id
            val remoteHead = requireNotNull(chain.readyHead()).id
            val all = combined.associateBy { it.id }
            val graph = requireNotNull(SyncGraph.build(all))
            val ordered = graph.commits.filter { it.id !in known }
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(MAGIC); out.writeInt(VERSION)
                out.writeUTF(targetHash(target)); out.writeUTF(chainHash(chain))
                out.writeUTF(scope.epochId); out.writeUTF(applied); out.writeUTF(base)
                out.writeUTF(remoteHead); out.writeUTF(sourceHead); out.writeUTF(content.fingerprint)
                out.writeInt(ordered.size)
                for (commit in ordered) {
                    val payload = SyncWireCommit.encode(commit, all)
                    // Include worst-case ID/length framing in the bound.
                    if (payload.size.toLong() + bytes.size() + 70L > MAX_BYTES) throw SyncEncodingLimit()
                    out.writeUTF(commit.id); out.writeInt(payload.size); out.write(payload)
                }
            }
            val images = buildSet {
                addAll(chain.requiredImageHashes)
                ordered.forEach { addAll(it.content.imageHashes) }
                addAll(content.imageHashes)
            }
            return SyncStaleRecoveryPackage(scope, applied, base, remoteHead, sourceHead, content,
                ordered, images, bytes.toByteArray())
        }

        /** Receiver reconstructs all submitted commits against the exact
         * verified closed epoch, checks actual merge semantics and canonical
         * packet bytes. No sender-side local state is trusted. The supplied
         * IDs prove only the explicitly submitted work, never other unseen
         * work on that phone. A newer chain must get a new proposal. */
        fun verify(bytes: ByteArray, target: SyncRemoteTarget, chain: SyncEpochChain): SyncStaleRecoveryPackage {
            require(bytes.size in 12..MAX_BYTES && target.scope == chain.origin)
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readInt() == MAGIC && input.readInt() == VERSION) { "Unsupported stale recovery package" }
            require(input.readUTF() == targetHash(target) && input.readUTF() == chainHash(chain)) { "Changed recovery account or history" }
            val scope = SyncScope(chain.origin.profileId, input.readUTF())
            val index = chain.histories.indexOfFirst { it.first().scope == scope }
            require(index in 0 until chain.histories.lastIndex)
            val applied = input.readUTF(); val base = input.readUTF(); val head = input.readUTF()
            val sourceHead = input.readUTF(); val resultHash = input.readUTF()
            require(listOf(applied, base, head, sourceHead, resultHash).all(digest::matches))
            require(base == chain.acknowledgedSource(index).id && head == chain.readyHead()?.id)
            val known = chain.retainedHistories[index].associateBy { it.id }.toMutableMap()
            val count = input.readInt()
            require(count in 1..(SyncGraph.MAX_COMMITS - known.size))
            val budget = SyncHistoryBudget()
            require(chain.retainedHistories.flatten().all { budget.add(it.content) })
            val extra = ArrayList<SyncCommit>(count)
            repeat(count) {
                val id = input.readUTF(); val length = input.readInt()
                require(digest.matches(id) && id !in known && length in 12..SyncWireCommit.MAX_BYTES && length <= input.available())
                val payload = ByteArray(length); input.readFully(payload)
                val record = SyncWireCommit.parse(payload)
                require(record.scope == scope && record.kind != SyncCommitKind.ROOT && record.kind != SyncCommitKind.RECOVERY)
                val commit = record.materialize(id, known)
                require(budget.add(commit.content)) { "Stale recovery replay limit" }
                known[id] = commit; extra += commit
            }
            require(input.available() == 0)
            val packet = build(target, chain, index, applied, extra)
            require(packet.sourceHeadId == sourceHead && packet.content.fingerprint == resultHash &&
                packet.encoded.contentEquals(bytes)) { "Invalid or noncanonical stale recovery package" }
            return packet
        }
    }
}
