package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import java.security.MessageDigest
import java.util.UUID
import java.util.Collections

/** A portable profile identity is not an enrollment. A new epoch requires an
 * explicit join/reset protocol, never a guess based on a backup's timestamp. */
internal data class SyncScope(val profileId: String, val epochId: String) {
    init {
        require(listOf(profileId, epochId).all { UUID.fromString(it).toString() == it })
    }
}

internal enum class SyncCommitKind { ROOT, EDIT, MERGE, RESOLUTION, RECOVERY }

private val syncDigest = Regex("[0-9a-f]{64}")
private fun digest(parts: List<String>): String = MessageDigest.getInstance("SHA-256").digest(
    parts.joinToString("\n").toByteArray(Charsets.UTF_8)
).joinToString("") { "%02x".format(it.toInt() and 255) }

/** Candidate protocol v2. Kind and resolution provenance are part of identity.
 * Constructing a commit verifies its shape, NOT its causal validity. Every
 * received merge/resolution must pass the complete history validator. A
 * RECOVERY is structurally a single-parent change; its external proof must
 * be validated separately before any live application. The historical
 * resolutionOf slot stores the recovery binding for this kind. */
internal class SyncCommit private constructor(val scope: SyncScope, val parents: List<String>,
    val content: SyncContent, val kind: SyncCommitKind, val resolutionOf: String?) {
    val id: String = digest(listOf("rating-list-sync-commit-v$VERSION", scope.profileId, scope.epochId,
        kind.name, resolutionOf ?: "-", content.fingerprint) + parents)

    override fun equals(other: Any?): Boolean = other is SyncCommit && scope == other.scope &&
        parents == other.parents && content == other.content && kind == other.kind && resolutionOf == other.resolutionOf
    override fun hashCode(): Int = id.hashCode()

    companion object {
        const val VERSION = 2
        fun create(scope: SyncScope, parents: Collection<String>, content: SyncContent,
            kind: SyncCommitKind = when (parents.toSet().size) {
                0 -> SyncCommitKind.ROOT
                1 -> SyncCommitKind.EDIT
                else -> SyncCommitKind.MERGE
            }, resolutionOf: String? = null): SyncCommit {
            require(parents.all(syncDigest::matches))
            val canonical = frozen(parents.distinct().sorted())
            require(when (kind) {
                SyncCommitKind.ROOT -> canonical.isEmpty()
                SyncCommitKind.EDIT, SyncCommitKind.RECOVERY -> canonical.size == 1
                SyncCommitKind.MERGE, SyncCommitKind.RESOLUTION -> canonical.size >= 2
            })
            require(if (kind == SyncCommitKind.RESOLUTION || kind == SyncCommitKind.RECOVERY) resolutionOf?.matches(syncDigest) == true else resolutionOf == null)
            return SyncCommit(scope, canonical, content, kind, resolutionOf)
        }
    }
}

internal enum class SyncBlock { NO_HISTORY, WRONG_SCOPE, INCONSISTENT_ID, MISSING_HISTORY, MULTIPLE_ROOTS,
    CHANGED_IDENTITY, REINTRODUCED_ID, AMBIGUOUS_ID_ORIGIN, INVALID_GRAPH, REDUNDANT_PARENT, INVALID_MERGE,
    INVALID_RESOLUTION, STALE_CONFLICT, LIMIT_EXCEEDED, DEFERRED_LOCAL }
internal enum class SyncCausalIssue { AMBIGUOUS_BASE, OVERLAPPING_BRANCHES }

/** A proven base can be a real ancestor or an equivalent join of multiple
 * common ancestors. The latter is not itself an observed remote commit. */
internal data class SyncBase(val frontier: List<SyncCommit>, val content: SyncContent)

internal sealed interface SyncPlan {
    /** newCommit means a new reconciliation commit to persist/publish, not
     * proof that it is already durable or that a profile is backed up. */
    data class Ready(val commit: SyncCommit, val newCommit: Boolean) : SyncPlan
    sealed interface Conflict : SyncPlan {
        val tips: List<SyncCommit>
        val involvedTips: List<SyncCommit>
        val baseCommits: List<SyncCommit>
        val conflictId: String get() = conflictIdentity(tips.first().scope, tips.map { it.id })
        /** Minimum conflict pins. Keep complete required history and images
         * as well; this set is NOT a garbage collection whitelist. */
        val requiredImageHashes: Set<String> get() = Collections.unmodifiableSet(
            (tips + involvedTips + baseCommits).flatMap { it.content.imageHashes }.toSet())
    }
    data class Conflicted(val base: SyncBase, override val tips: List<SyncCommit>,
        override val involvedTips: List<SyncCommit>, val conflicts: List<SyncConflict>,
        val directInputs: Boolean = false) : Conflict {
        override val baseCommits: List<SyncCommit> get() = base.frontier
    }
    data class CausalConflict(val reason: SyncCausalIssue, override val baseCommits: List<SyncCommit>,
        override val tips: List<SyncCommit>, override val involvedTips: List<SyncCommit>) : Conflict
    data class Blocked(val reason: SyncBlock) : SyncPlan
}

internal fun conflictIdentity(scope: SyncScope, frontier: Collection<String>): String = digest(
    listOf("rating-list-sync-conflict-v${SyncCommit.VERSION}", scope.profileId, scope.epochId) + frontier.distinct().sorted())

/** Reconcile only a complete known history. Missing parents or required local
 * heads stop application; empty/incomplete listings are not enrollment. */
internal object SyncHistory {
    fun plan(scope: SyncScope, commits: Collection<SyncCommit>, requiredHeads: Set<String> = emptySet()): SyncPlan {
        if (commits.size > SyncGraph.MAX_OBSERVATIONS) return SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED)
        val byId = mutableMapOf<String, SyncCommit>()
        for (c in commits) {
            if (c.scope != scope) return SyncPlan.Blocked(SyncBlock.WRONG_SCOPE)
            val old = byId.putIfAbsent(c.id, c)
            if (old != null && old != c) return SyncPlan.Blocked(SyncBlock.INCONSISTENT_ID)
        }
        if (byId.isEmpty()) return SyncPlan.Blocked(if (requiredHeads.isEmpty()) SyncBlock.NO_HISTORY else SyncBlock.MISSING_HISTORY)
        if (byId.size > SyncGraph.MAX_COMMITS || byId.values.any { it.parents.size > SyncGraph.MAX_FRONTIER } ||
            byId.values.sumOf { it.parents.size.toLong() } > SyncGraph.MAX_EDGES)
            return SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED)
        if (!byId.keys.containsAll(requiredHeads) || byId.values.any { !byId.keys.containsAll(it.parents) })
            return SyncPlan.Blocked(SyncBlock.MISSING_HISTORY)
        if (byId.values.count { it.parents.isEmpty() } != 1) return SyncPlan.Blocked(SyncBlock.MULTIPLE_ROOTS)
        val graph = SyncGraph.build(byId) ?: return SyncPlan.Blocked(SyncBlock.INVALID_GRAPH)
        if (graph.hasRedundantParents()) return SyncPlan.Blocked(SyncBlock.REDUNDANT_PARENT)
        if (!stableIdentities(graph.commits)) return SyncPlan.Blocked(SyncBlock.CHANGED_IDENTITY)
        identityOriginProblem(graph)?.let { return SyncPlan.Blocked(it) }
        return graph.plan(scope)
    }

    /** Pure whole-profile resolution primitive, not a UI action or proof of
     * consent. A future caller must obtain explicit review of the COMPLETE
     * resulting profile (including independent changes), then atomically
     * recheck the local/observed frontier before persisting it. No default
     * winner and no resolution of incomplete or invalid history. */
    fun resolveReviewedProfile(scope: SyncScope, commits: Collection<SyncCommit>, expectedConflictId: String,
        reviewed: SyncContent, requiredHeads: Set<String> = emptySet()): SyncPlan {
        val current = plan(scope, commits, requiredHeads)
        if (current is SyncPlan.Blocked) return current
        if (current !is SyncPlan.Conflict || current.conflictId != expectedConflictId)
            return SyncPlan.Blocked(SyncBlock.STALE_CONFLICT)
        val candidate = SyncCommit.create(scope, current.tips.map { it.id }, reviewed,
            SyncCommitKind.RESOLUTION, current.conflictId)
        val checked = plan(scope, commits + candidate, requiredHeads)
        return if (checked is SyncPlan.Ready && checked.commit == candidate) SyncPlan.Ready(candidate, true) else checked
    }

    /** An entity has one causal introduction within this epoch. Archive keeps
     * its ID; an explicit resolution may retain an ID present in a parent.
     * Clearing/refilling a value slot is not introducing an entity. Reusing an
     * ID from an unrelated branch is not proven to be the same creation. */
    private fun identityOriginProblem(graph: SyncGraph): SyncBlock? {
        val entities = mutableMapOf<String, Set<SyncEntityKey>>()
        val origins = mutableMapOf<SyncEntityKey, String>()
        for (c in graph.commits) {
            val current = syncEntityKeys(c.content)
            val inherited = c.parents.flatMap { entities.getValue(it) }.toSet()
            for (key in current - inherited) {
                val previous = origins.putIfAbsent(key, c.id) ?: continue
                return if (graph.isAncestor(previous, c.id)) SyncBlock.REINTRODUCED_ID
                    else SyncBlock.AMBIGUOUS_ID_ORIGIN
            }
            entities[c.id] = current
        }
        return null
    }

    /** Existing field types and entity ownership never change. Check across
     * the history, not just the selected base (including deleted rows). */
    private fun stableIdentities(commits: Collection<SyncCommit>): Boolean {
        val fields = mutableMapOf<String, Pair<String, String>>()
        val cards = mutableMapOf<String, String>()
        val options = mutableMapOf<String, String>()
        val dates = mutableMapOf<String, Pair<String, String>>()
        fun <T> same(map: MutableMap<String, T>, id: String, identity: T): Boolean =
            map.putIfAbsent(id, identity).let { it == null || it == identity }
        for (commit in commits) for (s in commit.content.collections) {
            if (s.fields.any { !same(fields, it.id, it.collectionId to it.type) } ||
                s.cards.any { !same(cards, it.id, it.collectionId) } ||
                s.choiceOptions.any { !same(options, it.id, it.fieldId) }) return false
            for (v in s.values) for (entry in v.dateEntryMetadata?.let(DateEntryMetadataCodec::decode).orEmpty()) {
                if (!same(dates, entry.id, v.cardId to v.fieldId)) return false
            }
        }
        return true
    }
}

/** Identity keys used both within an epoch and when verifying a checkpoint.
 * Field value slots are not entities; Date occurrences are. */
internal enum class SyncEntityKind { COLLECTION, FIELD, CARD, OPTION, DATE }
internal data class SyncEntityKey(val kind: SyncEntityKind, val id: String)
internal fun syncEntityKeys(content: SyncContent): Set<SyncEntityKey> = buildSet {
    for (s in content.collections) {
        add(SyncEntityKey(SyncEntityKind.COLLECTION, s.collection.id))
        s.fields.forEach { add(SyncEntityKey(SyncEntityKind.FIELD, it.id)) }
        s.cards.forEach { add(SyncEntityKey(SyncEntityKind.CARD, it.id)) }
        s.choiceOptions.forEach { add(SyncEntityKey(SyncEntityKind.OPTION, it.id)) }
        s.values.forEach { v -> v.dateEntryMetadata?.let(DateEntryMetadataCodec::decode).orEmpty().forEach {
            add(SyncEntityKey(SyncEntityKind.DATE, it.id))
        } }
    }
}
