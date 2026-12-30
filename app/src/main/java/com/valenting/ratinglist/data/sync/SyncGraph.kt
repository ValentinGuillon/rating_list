package com.valenting.ratinglist.data.sync

import java.util.BitSet
import java.util.PriorityQueue

/** Complete, bounded in-memory graph. All causal checks use actual parent
 * links, never revision numbers or timestamps. Limits are prototype guards,
 * not a retention policy; exceeding one must preserve data and block safely. */
internal class SyncGraph private constructor(val commits: List<SyncCommit>,
    private val byId: Map<String, SyncCommit>, private val index: Map<String, Int>,
    private val ancestors: List<BitSet>) {
    private val memo = mutableMapOf<List<String>, Outcome>()
    private var work = 0
    private val humanChanges = BitSet(commits.size).apply {
        commits.forEachIndexed { i, c -> if (c.kind != SyncCommitKind.MERGE) set(i) }
    }

    private sealed interface Outcome {
        data class Combined(val content: SyncContent) : Outcome
        data class Values(val base: SyncBase, val involved: List<SyncCommit>, val conflicts: List<SyncConflict>,
            val directInputs: Boolean) : Outcome
        data class Causal(val reason: SyncCausalIssue, val bases: List<SyncCommit>, val involved: List<SyncCommit>) : Outcome
        data object Limit : Outcome
    }

    private fun bits(id: String) = ancestors[index.getValue(id)]
    private fun BitSet.copyBits() = clone() as BitSet
    private fun BitSet.indices(): Sequence<Int> = sequence {
        var bit = nextSetBit(0)
        while (bit >= 0) { yield(bit); bit = nextSetBit(bit + 1) }
    }
    fun isAncestor(a: String, b: String) = bits(b)[index.getValue(a)]

    fun hasRedundantParents(): Boolean = commits.any { c ->
        c.parents.any { a -> c.parents.any { b -> a != b && isAncestor(a, b) } }
    }

    /** Maximal members of an ancestor-closed set: every nonmaximal member
     * is a direct parent of another member somewhere in this closed set. */
    private fun frontier(closed: BitSet): List<String> {
        val result = closed.copyBits()
        for (i in closed.indices()) for (p in commits[i].parents) result.clear(index.getValue(p))
        return result.indices().map { commits[it].id }.sorted().toList()
    }

    fun plan(scope: SyncScope): SyncPlan {
        // Validate ALL claimed multi-parent commits, including non-tip ones.
        // Topological order ensures every input of a claim is already checked.
        for (c in commits) {
            if (c.parents.size < 2) continue
            val expected = reconcile(c.parents)
            if (expected is Outcome.Limit) return SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED)
            when (c.kind) {
                SyncCommitKind.MERGE -> if (expected !is Outcome.Combined || expected.content != c.content)
                    return SyncPlan.Blocked(SyncBlock.INVALID_MERGE)
                SyncCommitKind.RESOLUTION -> if ((expected !is Outcome.Values && expected !is Outcome.Causal) ||
                    c.resolutionOf != conflictIdentity(scope, c.parents)) return SyncPlan.Blocked(SyncBlock.INVALID_RESOLUTION)
                else -> return SyncPlan.Blocked(SyncBlock.INVALID_GRAPH)
            }
        }
        val tips = frontier(BitSet(commits.size).apply { set(0, commits.size) })
        if (tips.size == 1) return SyncPlan.Ready(byId.getValue(tips.single()), false)
        val rows = frozen(tips.map(byId::getValue))
        return when (val result = reconcile(tips)) {
            is Outcome.Combined -> {
                // Do not return an unpublishable candidate at the graph cap.
                if (commits.size >= MAX_COMMITS || commits.sumOf { it.parents.size.toLong() } + tips.size > MAX_EDGES)
                    SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED)
                else SyncPlan.Ready(SyncCommit.create(scope, tips, result.content), true)
            }
            is Outcome.Values -> SyncPlan.Conflicted(result.base, rows, result.involved, result.conflicts,
                result.directInputs && result.involved == rows)
            is Outcome.Causal -> SyncPlan.CausalConflict(result.reason, result.bases, rows, result.involved)
            Outcome.Limit -> SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED)
        }
    }

    private fun reconcile(ids: List<String>, depth: Int = 0): Outcome {
        val key = ids.sorted()
        memo[key]?.let { return it }
        if (key.size > MAX_FRONTIER || depth >= MAX_DEPTH || ++work > MAX_RECONCILIATIONS) return Outcome.Limit
        val result = combine(key, depth)
        memo[key] = result
        return result
    }

    private fun combine(ids: List<String>, depth: Int): Outcome {
        val tips = frozen(ids.map(byId::getValue))
        // Never flatten a previously merged tip into its parents: this can
        // resurrect an edit shared with a different tip that later reverted it.
        if (tips.all { it.content == tips.first().content }) return Outcome.Combined(tips.first().content)
        val common = bits(ids.first()).copyBits()
        ids.drop(1).forEach { common.and(bits(it)) }
        val bases = frozen(frontier(common).map(byId::getValue))
        val base = if (bases.size == 1) SyncBase(bases, bases.single().content) else {
            // A virtual base is safe here only if the common frontier merges
            // uniquely AND every tip actually descends from a verified pure
            // automatic join of those same causal inputs and same content.
            // No hypothetical base inferred from arbitrary criss-cross edits.
            val joined = reconcile(bases.map { it.id }, depth + 1)
            if (joined is Outcome.Limit) return joined
            if (joined !is Outcome.Combined || ids.any { !hasEquivalentJoin(it, common, joined.content) })
                return Outcome.Causal(SyncCausalIssue.AMBIGUOUS_BASE, bases, tips)
            SyncBase(bases, joined.content)
        }
        // Partition by shared history *outside* the common ancestry. Resolve
        // each disjoint subgroup against its more specific common base first.
        // This is a safe decomposition, not arbitrary pairwise merge folding.
        val exclusive = ids.map { bits(it).copyBits().apply { andNot(common) } }
        val groups = components(exclusive)
        if (groups.size == 1) return Outcome.Causal(SyncCausalIssue.OVERLAPPING_BRANCHES, bases, tips)
        val contents = mutableListOf<SyncContent>()
        for (group in groups) {
            val result = if (group.size == 1) Outcome.Combined(tips[group.single()].content)
                else reconcile(group.map { ids[it] }, depth + 1)
            if (result !is Outcome.Combined) return result
            contents += result.content
        }
        return when (val result = SyncMerge.merge(base.content, contents)) {
            is SyncMergeResult.Merged -> Outcome.Combined(result.content)
            is SyncMergeResult.Conflicted -> Outcome.Values(base, tips, result.conflicts, groups.all { it.size == 1 })
        }
    }

    private fun hasEquivalentJoin(tip: String, common: BitSet, content: SyncContent): Boolean {
        for (i in bits(tip).indices()) {
            val c = commits[i]
            if (c.kind != SyncCommitKind.MERGE || c.content != content) continue
            val known = ancestors[i]
            if (!common.copyBits().apply { andNot(known) }.isEmpty) continue
            // All additional nodes on this path must be automatic merges,
            // never extra user edits or conflict resolutions.
            if (known.copyBits().apply { andNot(common); and(humanChanges) }.isEmpty) return true
        }
        return false
    }

    private fun components(exclusive: List<BitSet>): List<List<Int>> {
        val unseen = exclusive.indices.toMutableSet()
        val groups = mutableListOf<List<Int>>()
        while (unseen.isNotEmpty()) {
            val start = unseen.first()
            unseen.remove(start)
            val group = mutableListOf(start)
            var cursor = 0
            while (cursor < group.size) {
                val next = group[cursor++]
                val connected = unseen.filter { exclusive[next].intersects(exclusive[it]) }
                unseen.removeAll(connected.toSet())
                group.addAll(connected)
            }
            groups += group.sorted()
        }
        return groups
    }

    companion object {
        const val MAX_COMMITS = 2048
        const val MAX_OBSERVATIONS = 8192
        const val MAX_FRONTIER = 64
        const val MAX_EDGES = 32768L
        private const val MAX_DEPTH = 32
        private const val MAX_RECONCILIATIONS = 4096

        fun build(byId: Map<String, SyncCommit>): SyncGraph? {
            val children = mutableMapOf<String, MutableList<String>>()
            val degrees = byId.mapValues { it.value.parents.size }.toMutableMap()
            for (c in byId.values) for (p in c.parents) children.getOrPut(p) { mutableListOf() }.add(c.id)
            val ready = PriorityQueue<String>().apply { addAll(degrees.filterValues { it == 0 }.keys) }
            val ordered = mutableListOf<SyncCommit>()
            val index = mutableMapOf<String, Int>()
            val ancestors = mutableListOf<BitSet>()
            while (ready.isNotEmpty()) {
                val id = ready.remove()
                val c = byId.getValue(id)
                val bits = BitSet(byId.size).apply {
                    set(ordered.size)
                    c.parents.forEach { or(ancestors[index.getValue(it)]) }
                }
                index[id] = ordered.size
                ordered += c
                ancestors += bits
                for (child in children[id].orEmpty()) {
                    val left = degrees.getValue(child) - 1
                    degrees[child] = left
                    if (left == 0) ready.add(child)
                }
            }
            if (ordered.size != byId.size) return null
            return SyncGraph(frozen(ordered), byId, index, ancestors)
        }
    }
}
