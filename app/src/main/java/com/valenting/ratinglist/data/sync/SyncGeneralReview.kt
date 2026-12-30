package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CollectionSnapshot

/** Exceptional, explicitly reviewed resolution for a complete verified
 * frontier. Keep the fine-grained review as the default. Do not invent a
 * common base for overlapping/ambiguous histories. In that case even a
 * seemingly independent change may represent a deletion or a reversion. */
internal class SyncGeneralReview private constructor(
    val items: List<SyncReviewItem>,
    private val fixed: List<CollectionSnapshot>,
    private val collections: Map<SyncConflict, List<CollectionSnapshot?>>,
    private val fixedOrder: List<String>?,
    private val orderChoices: List<List<String>>,
    private val sourceOrders: List<Map<String, Long>>
) {
    fun resolve(selections: Map<SyncConflict, Int>): SyncContent {
        if (selections.keys != items.map { it.conflict }.toSet()) throw SyncResolutionInvalid()
        for (item in items) if (item.alternatives.none { it.inputIndex == selections[item.conflict] }) throw SyncResolutionInvalid()
        val selected = fixed + collections.mapNotNull { (key, options) -> options[selections.getValue(key)] }
        val ids = selected.map { it.collection.id }.toSet()
        val order = (fixedOrder ?: orderChoices[selections.getValue(orderKey)]).filter { it in ids }
        if (order.toSet() != ids || order.size != selected.size) throw SyncResolutionInvalid()
        // Reuse authored slots if they represent this exact order. When
        // combining different membership/order, compact slots only as needed.
        val slots = sourceOrders.firstOrNull { positions ->
            positions.keys.containsAll(ids) && ids.sortedBy { positions.getValue(it) } == order
        } ?: order.withIndex().associate { it.value to it.index.toLong() + 1 }
        return try {
            SyncContent.capture(selected.map { row -> row.copy(collection = row.collection.copy(
                creationOrder = slots.getValue(row.collection.id))) })
        } catch (_: IllegalArgumentException) { throw SyncResolutionInvalid() }
          catch (_: IllegalStateException) { throw SyncResolutionInvalid() }
    }

    companion object {
        private val orderKey = SyncConflict(SyncConflictKind.COLLECTION_ORDER, SyncTarget.ORDER)
        private fun CollectionSnapshot.normalized() = copy(collection = collection.copy(creationOrder = 1L))
        private fun part(row: CollectionSnapshot?) = SyncContent.capture(listOfNotNull(row))
        private fun SyncContent.byCollection() = collections.associate { it.collection.id to it.normalized() }
        private fun SyncContent.order() = collections.sortedBy { it.collection.creationOrder }.map { it.collection.id }
        private fun SyncContent.slots() = collections.associate { it.collection.id to it.collection.creationOrder }

        fun build(plan: SyncPlan.Conflict): SyncGeneralReview? {
            val direct = (plan as? SyncPlan.Conflicted)?.takeIf { it.directInputs && it.involvedTips == it.tips }
            val base = direct?.base?.content
            val tips = plan.tips.map { it.content }
            val before = base?.byCollection().orEmpty()
            val branches = tips.map { it.byCollection() }
            val ids = (before.keys + branches.flatMap { it.keys }).sorted()
            val fixed = mutableListOf<CollectionSnapshot>()
            val choices = linkedMapOf<SyncConflict, List<CollectionSnapshot?>>()
            val items = mutableListOf<SyncReviewItem>()
            val labels = linkedMapOf<String, String>()
            for (id in ids) {
                val b = before[id]
                val versions = branches.map { it[id] }
                // Proven direct input: run the existing merge for this
                // collection with order handled separately. With no proven
                // base, retain only agreement, never infer deletions.
                val beforePart = if (base != null) part(b) else null
                val parts = versions.map(::part)
                val merged = if (versions.distinct().size == 1) SyncMergeResult.Merged(parts.first())
                    else if (beforePart != null) SyncMerge.merge(beforePart, parts) else null
                if (merged is SyncMergeResult.Merged) {
                    merged.content.collections.singleOrNull()?.let { fixed += it; labels[id] = it.collection.name }
                    continue
                }
                // Prefer the normal compatible merge with a branch's actual
                // conflicting properties. Fall back to the exact authored
                // collection only where those dependencies cannot combine.
                // Every offered outcome is a complete, validated collection.
                val options = mutableListOf<Pair<CollectionSnapshot?, Boolean>>()
                for (index in versions.indices) {
                    val candidate = beforePart?.let { SyncMerge.reviewCandidate(it, parts, index) }
                    val row = if (candidate == null) versions[index] else candidate.collections.singleOrNull()
                    if (options.none { it.first == row }) options += row to (candidate != null)
                }
                // Do not offer a redundant lossy authored version when the
                // same input has a valid combined candidate. Every input
                // still contributes an alternative (possibly coalesced).
                // A sole result still requires explicit confirmation.
                val key = SyncConflict(SyncConflictKind.INVALID_COMBINATION, SyncTarget.COLLECTION, id)
                choices[key] = frozen(options.map { it.first })
                val name = b?.collection?.name ?: versions.firstNotNullOf { it }.collection.name
                // An ordinal is used for order references, even if names
                // collide; complete contents remain independently inspectable.
                labels[id] = (options.mapNotNull { it.first?.collection?.name }.distinct().joinToString(" / ")).ifEmpty { name }
                items += SyncReviewItem(key, name, emptyList(), b?.structureDisplay() ?: SyncReviewDisplay(null),
                    frozen(options.mapIndexed { index, (row, combined) -> SyncReviewAlternative(index,
                        row?.structureDisplay() ?: SyncReviewDisplay(null), combined = combined) }),
                    completeCollection = true, baseKnown = base != null)
            }
            val possible = labels.keys.toSet()
            val baseOrder = base?.order().orEmpty()
            val branchOrders = tips.map { it.order() }
            val automatic = SyncSequence.merge(baseOrder, branchOrders, possible)
            // Without a proven base, this is only an order compatible with
            // every authored relative sequence (empty base, union constraints).
            // If not possible, show explicit complete orders; missing IDs are
            // appended in stable order, and absent selections are filtered.
            val orders = if (automatic != null) emptyList() else branchOrders.map { order ->
                order.filter { it in possible } + (possible - order.toSet()).sorted()
            }.distinct()
            // Show a concrete order decision if needed, even a sole
            // compatible result when order is the only original conflict.
            val reviewOrder = if (automatic == null) orders else if (items.isEmpty()) listOf(automatic) else emptyList()
            val fixedOrder = if (reviewOrder.isEmpty()) automatic else null
            val numberedLabels = labels.keys.sorted().withIndex().associate { (index, id) -> id to "[${index + 1}] ${labels.getValue(id)}" }
            // Add matching reference numbers to the affected collections.
            val numbered = items.map { item -> item.copy(collectionName = numberedLabels.getValue(requireNotNull(item.conflict.collectionId))) }.toMutableList()
            if (fixedOrder == null) {
                if (reviewOrder.isEmpty()) return null
                numbered += SyncReviewItem(orderKey, "", emptyList(), SyncReviewDisplay(null,
                    orderedLabels = baseOrder.filter { it in possible }.map(numberedLabels::getValue)),
                    frozen(reviewOrder.mapIndexed { index, order -> SyncReviewAlternative(index,
                        SyncReviewDisplay(null, orderedLabels = order.map(numberedLabels::getValue))) }), baseKnown = base != null)
            }
            // A real conflict must require an explicit choice, never turn a
            // previously blocked causal plan into an unreviewed auto-merge.
            if (numbered.isEmpty()) return null
            return SyncGeneralReview(frozen(numbered), frozen(fixed), choices, fixedOrder, frozen(reviewOrder),
                (listOfNotNull(base) + tips).map { it.slots() })
        }
    }
}
