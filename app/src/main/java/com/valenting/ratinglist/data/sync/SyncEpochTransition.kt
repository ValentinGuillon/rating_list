package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.BackupLimits
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/** Immutable one-hop checkpoint link. Two devices checkpointing the same
 * predecessor produce exactly the same successor scope, root and link bytes.
 * A different predecessor is NOT a later winner, but a competing proposal. */
internal class SyncEpochLink private constructor(val source: SyncScope, val predecessorId: String,
    val successorRootId: String) {
    init { require(predecessorId.matches(DIGEST) && successorRootId.matches(DIGEST)) }
    val successor: SyncScope = successorOf(source, predecessorId)
    val id: String get() = syncBytesHash(encode())
    override fun equals(other: Any?): Boolean = other is SyncEpochLink && source == other.source &&
        predecessorId == other.predecessorId && successorRootId == other.successorRootId
    override fun hashCode(): Int = id.hashCode()
    fun encode(): ByteArray = listOf("RLS-EPOCH", VERSION.toString(), SyncCommit.VERSION.toString(),
        source.profileId, source.epochId, predecessorId, successor.epochId, successorRootId).joinToString("\n")
        .toByteArray(Charsets.US_ASCII)

    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 512
        private val DIGEST = Regex("[0-9a-f]{64}")

        fun successorOf(source: SyncScope, predecessorId: String): SyncScope {
            require(predecessorId.matches(DIGEST))
            val bytes = MessageDigest.getInstance("SHA-256").digest(
                "rating-list-sync-epoch-v1\n${source.profileId}\n${source.epochId}\n$predecessorId".toByteArray(Charsets.US_ASCII))
            // Deterministic application-defined UUID. Its namespace is bound
            // to the source and exact predecessor; this is not authentication.
            bytes[6] = ((bytes[6].toInt() and 15) or 128).toByte()
            bytes[8] = ((bytes[8].toInt() and 63) or 128).toByte()
            val buffer = ByteBuffer.wrap(bytes)
            return SyncScope(source.profileId, UUID(buffer.long, buffer.long).toString()).also { require(it != source) }
        }

        fun from(predecessor: SyncCommit): SyncEpochLink {
            val next = successorOf(predecessor.scope, predecessor.id)
            val root = SyncCommit.create(next, emptyList(), predecessor.content)
            return SyncEpochLink(predecessor.scope, predecessor.id, root.id)
        }

        fun decode(bytes: ByteArray): SyncEpochLink {
            require(bytes.size in 1..MAX_BYTES)
            val fields = bytes.toString(Charsets.US_ASCII).split('\n')
            require(fields.size == 8 && fields[0] == "RLS-EPOCH" && fields[1] == VERSION.toString() &&
                fields[2] == SyncCommit.VERSION.toString()) { "Unsupported epoch link" }
            val link = SyncEpochLink(SyncScope(fields[3], fields[4]), fields[5], fields[7])
            require(link.successor.epochId == fields[6] && link.encode().contentEquals(bytes)) { "Invalid epoch link" }
            return link
        }
    }
}

internal enum class SyncEpochReviewReason { DEFERRED_LOCAL, OLD_CONFLICT, SUCCESSOR_CONFLICT,
    IDENTITY_COLLISION, RETIRED_ID, CROSS_EPOCH_CONFLICT, RECOVERY_PROOF_REQUIRED }

/** Exact evidence for ONE initial handoff preview. Retain all histories and
 * image references; neither this nor a candidate authorizes applying data,
 * clearing deferred state, acknowledging a frontier or deleting history. */
internal class SyncEpochEvidence internal constructor(val link: SyncEpochLink, old: Collection<SyncCommit>,
    successor: Collection<SyncCommit>, val appliedId: String, val deferredLocal: SyncContent?,
    covered: Set<String>) {
    val oldHistory = frozen(old.distinctBy { it.id }.sortedBy { it.id })
    val successorHistory = frozen(successor.distinctBy { it.id }.sortedBy { it.id })
    val lateOldIds: Set<String> = Collections.unmodifiableSet(oldHistory.map { it.id }.toSet() - covered)
    val oldFrontier: Set<String> = frontier(oldHistory)
    val successorFrontier: Set<String> = frontier(successorHistory)
    val requiredImageHashes: Set<String> = Collections.unmodifiableSet(buildSet {
        (oldHistory + successorHistory).forEach { addAll(it.content.imageHashes) }
        deferredLocal?.let { addAll(it.imageHashes) }
    })
    private fun frontier(history: List<SyncCommit>): Set<String> = Collections.unmodifiableSet(
        history.map { it.id }.toSet() - history.flatMap { it.parents }.toSet())
}

internal sealed interface SyncEpochRecovery {
    data class Candidate(val evidence: SyncEpochEvidence, val content: SyncContent,
        val replicaWasCovered: Boolean) : SyncEpochRecovery
    data class ReviewRequired(val evidence: SyncEpochEvidence, val reason: SyncEpochReviewReason,
        val conflicts: List<SyncConflict> = emptyList()) : SyncEpochRecovery
    data class Blocked(val reason: SyncBlock) : SyncEpochRecovery
}

/** One verified edge, not an epoch selection or a durable recovery receipt.
 * Complete original ancestry is required; the checkpoint does not allow
 * pruning it. A later hop requires a separately verified complete prefix. */
internal class SyncEpochTransition private constructor(val link: SyncEpochLink, val checkpoint: SyncCheckpoint,
    old: List<SyncCommit>, successor: List<SyncCommit>, covered: Set<String>,
    private val coveredKeys: Set<SyncEntityKey>, private val prefix: SyncEpochChain?) {
    /** The existing durable receipt format only supports standalone edges.
     * Never persist a chain-bound transition through those older APIs. */
    internal val isChainBound: Boolean get() = prefix != null
    val oldHistory = frozen(old)
    val successorHistory = frozen(successor)
    val coveredIds: Set<String> = Collections.unmodifiableSet(covered.toSet())
    val lateRemoteIds: Set<String> = Collections.unmodifiableSet(old.map { it.id }.toSet() - coveredIds)

    /** Local history can include unpublished old-epoch edits, even when the
     * device was never online after the checkpoint. Deferred content is an
     * explicitly retained alternative, not a claimed causal commit. The
     * caller must supply the actual verified live snapshot if deferred.
     * Never reuse this initial-handoff merge as a second recovery after any
     * old changes have already been imported: that needs durable receipts. */
    fun preview(localHistory: Collection<SyncCommit>, appliedId: String,
        deferredLocal: SyncContent? = null): SyncEpochRecovery {
        val local = SyncHistory.plan(link.source, localHistory, setOf(appliedId))
        if (local is SyncPlan.Blocked) return SyncEpochRecovery.Blocked(local.reason)
        val allOld = oldHistory + localHistory
        val oldPlan = SyncHistory.plan(link.source, allOld, setOf(appliedId, link.predecessorId))
        if (oldPlan is SyncPlan.Blocked) return SyncEpochRecovery.Blocked(oldPlan.reason)
        val nextPlan = SyncHistory.plan(link.successor, successorHistory, setOf(link.successorRootId))
        if (nextPlan is SyncPlan.Blocked) return SyncEpochRecovery.Blocked(nextPlan.reason)
        if (!withinBudget(allOld + successorHistory, deferredLocal)) return SyncEpochRecovery.Blocked(SyncBlock.LIMIT_EXCEEDED)
        // A chain-bound transition is for proof-aware planning, not the
        // standalone initial-handoff preview (which accepts extra local old
        // commits without the earlier chain evidence).
        val evidence = SyncEpochEvidence(link, allOld, successorHistory, appliedId, deferredLocal, coveredIds)
        fun review(reason: SyncEpochReviewReason, plan: SyncPlan? = null) = SyncEpochRecovery.ReviewRequired(
            evidence, reason, (plan as? SyncPlan.Conflicted)?.conflicts.orEmpty())
        if (deferredLocal != null) return review(SyncEpochReviewReason.DEFERRED_LOCAL)
        if (prefix != null || (allOld + successorHistory).any { it.kind == SyncCommitKind.RECOVERY })
            return review(SyncEpochReviewReason.RECOVERY_PROOF_REQUIRED)
        if (oldPlan is SyncPlan.Conflict) return review(SyncEpochReviewReason.OLD_CONFLICT, oldPlan)
        if (nextPlan is SyncPlan.Conflict) return review(SyncEpochReviewReason.SUCCESSOR_CONFLICT, nextPlan)
        val old = (oldPlan as SyncPlan.Ready).commit.content
        val next = (nextPlan as SyncPlan.Ready).commit.content
        val base = checkpoint.predecessor.content
        val baseKeys = syncEntityKeys(base)
        // Both independently introduced the same ID, even if subsequently
        // deleted or apparently identical. Do not equate creations by name or
        // content. IDs retired at the checkpoint cannot be auto-resurrected.
        val oldNew = entityUnion(allOld) - coveredKeys
        val successorNew = entityUnion(successorHistory) - baseKeys
        if (oldNew.any { it in successorNew }) return review(SyncEpochReviewReason.IDENTITY_COLLISION)
        if (syncEntityKeys(old).any { it in coveredKeys && it !in baseKeys }) return review(SyncEpochReviewReason.RETIRED_ID)
        val result = when {
            old == base -> SyncMergeResult.Merged(next)
            next == base || old == next -> SyncMergeResult.Merged(old)
            else -> SyncMerge.merge(base, listOf(old, next))
        }
        return when (val merged = result) {
            is SyncMergeResult.Merged -> SyncEpochRecovery.Candidate(evidence, merged.content,
                localHistory.all { it.id in coveredIds })
            is SyncMergeResult.Conflicted -> SyncEpochRecovery.ReviewRequired(evidence,
                SyncEpochReviewReason.CROSS_EPOCH_CONFLICT, merged.conflicts)
        }
    }

    /** Recheck a prospective recovery against the SAME verified prefix.
     * This is a calculation only, never permission to apply or publish. */
    internal fun withSuccessor(successor: Collection<SyncCommit>): SyncEpochTransition =
        if (prefix == null) verify(link, oldHistory, successor) else verifyFollowing(prefix, link, successor)

    companion object {
        /** Validate both complete graphs, exact predecessor ancestry, exact
         * successor root, and the IDs retired by the covered old history.
         * Late old commits remain outside the coverage proof. */
        fun verify(link: SyncEpochLink, old: Collection<SyncCommit>, successor: Collection<SyncCommit>): SyncEpochTransition =
            verifyWithPrefix(link, old, successor, null)

        /** The old graph is taken from the verified prefix, not supplied by a
         * caller separately. Standalone validation remains fail-closed. */
        internal fun verifyFollowing(prefix: SyncEpochChain, link: SyncEpochLink,
            successor: Collection<SyncCommit>): SyncEpochTransition =
            verifyWithPrefix(link, prefix.activeHistory, successor, prefix)

        private fun verifyWithPrefix(link: SyncEpochLink, old: Collection<SyncCommit>, successor: Collection<SyncCommit>,
            prefix: SyncEpochChain?): SyncEpochTransition {
            require(prefix != null || old.none { it.kind == SyncCommitKind.RECOVERY }) { "Earlier recovery proof chain required" }
            require(prefix == null || (prefix.activeScope == link.source &&
                prefix.histories.none { it.first().scope == link.successor })) { "Wrong checkpoint prefix" }
            prefix?.requireNextBudget(successor)
            require(SyncHistory.plan(link.source, old, setOf(link.predecessorId)) !is SyncPlan.Blocked) { "Invalid predecessor history" }
            require(SyncHistory.plan(link.successor, successor, setOf(link.successorRootId)) !is SyncPlan.Blocked) { "Invalid successor history" }
            require(withinBudget(old + successor)) { "Combined epoch history limit" }
            val before = old.associateBy { it.id }
            val graph = requireNotNull(SyncGraph.build(before))
            val predecessor = before.getValue(link.predecessorId)
            require(SyncEpochLink.from(predecessor) == link) { "Checkpoint root identity mismatch" }
            val covered = graph.commits.filter { graph.isAncestor(it.id, predecessor.id) }
            val ids = covered.map { it.id }.toSet()
            val checkpoint = requireNotNull(if (prefix == null)
                SyncCheckpoint.prepare(link.source, covered, predecessor.id, ids, false, link.successor.epochId)
                else SyncCheckpoint.prepareFollowing(prefix, predecessor.id, link.successor.epochId)) { "Invalid checkpoint ancestry" }
            val after = successor.distinctBy { it.id }.sortedBy { it.id }
            require(after.single { it.kind == SyncCommitKind.ROOT } == checkpoint.successorRoot) { "Wrong successor root" }
            val coveredKeys = entityUnion(covered)
            val supplementalKeys = if (prefix?.acceptedStale != null) entityUnion(prefix.retainedHistories.dropLast(1).flatten()) else emptySet()
            val retired = ((coveredKeys + supplementalKeys) - syncEntityKeys(predecessor.content)) + prefix?.retiredBeforeActive.orEmpty()
            require(entityUnion(after).none { it in retired }) { "Successor reintroduces retired entity" }
            return SyncEpochTransition(link, checkpoint, graph.commits, after, ids, coveredKeys, prefix)
        }

        internal fun entityUnion(commits: Collection<SyncCommit>): Set<SyncEntityKey> = buildSet {
            val seen = mutableSetOf<String>()
            for (c in commits) if (seen.add(c.content.fingerprint)) addAll(syncEntityKeys(c.content))
        }

        internal fun withinBudget(commits: Collection<SyncCommit>, extra: SyncContent? = null): Boolean {
            val budget = SyncHistoryBudget()
            return commits.all { budget.add(it.content) } && (extra == null || budget.add(extra))
        }
    }
}

/** Shared logical replay budget. A decoder must account for reconstructed
 * content, not merely the compressed/delta wire bytes. Once exhausted, it
 * cannot accept later inputs. */
internal class SyncHistoryBudget {
    private val seen = mutableSetOf<String>()
    private val images = mutableSetOf<String>()
    private var bytes = 0L
    private var rows = 0L
    private var exhausted = false
    fun add(content: SyncContent): Boolean {
        if (exhausted) return false
        if (!seen.add(content.fingerprint)) return true
        bytes += try { SyncContentCodec.encodedSize(content).toLong() }
        catch (_: SyncEncodingLimit) { exhausted = true; return false }
        images.addAll(content.imageHashes)
        rows += content.collections.sumOf { 1L + it.fields.size + it.cards.size + it.choiceOptions.size + it.values.size }
        exhausted = bytes > 128L * 1024 * 1024 || rows > 1_000_000L || images.size > BackupLimits.MAX_IMAGE_COUNT
        return !exhausted
    }
}
