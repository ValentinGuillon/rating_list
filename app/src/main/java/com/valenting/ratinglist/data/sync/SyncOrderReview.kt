package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CollectionSnapshot

/** A reviewed order choice changes only the slots of existing stable IDs.
 * Ordinary merging still reconciles every label, role, value and other order.
 * Restrict projection to unchanged membership, with an ordinary validated
 * merge proving each displayed outcome. */
internal class SyncOrderReview private constructor(
    val conflict: SyncConflict,
    private val before: SyncReviewDisplay,
    private val collectionName: String,
    private val alternatives: List<Alternative>,
    private val projectOrder: (SyncContent, List<String>) -> SyncContent
) {
    private data class Alternative(val index: Int, val order: List<String>, val display: SyncReviewDisplay)

    fun project(content: SyncContent, index: Int): SyncContent = projectOrder(content,
        alternatives.singleOrNull { it.index == index }?.order ?: throw SyncResolutionInvalid())

    fun item() = SyncReviewItem(conflict, collectionName, emptyList(), before,
        frozen(alternatives.map { SyncReviewAlternative(it.index, it.display) }))

    companion object {
        private fun create(key: SyncConflict, base: SyncContent, tips: List<SyncContent>, collectionName: String,
            order: (SyncContent) -> List<String>, project: (SyncContent, List<String>) -> SyncContent,
            display: (SyncContent) -> SyncReviewDisplay?): SyncOrderReview? {
            val original = order(base)
            val changed = tips.map(order).withIndex().filter { it.value != original }.distinctBy { it.value }
            if (changed.size < 2) return null
            val before = display(base) ?: return null
            val choices = changed.map { (index, selected) ->
                // Project the same relative order into every input, including
                // the base. This removes ONLY the explicitly reviewed ordering
                // disagreement. It cannot authorize changed membership.
                val merged = SyncMerge.merge(project(base, selected), tips.map { project(it, selected) })
                    as? SyncMergeResult.Merged ?: return null
                if (order(merged.content) != selected) return null
                Alternative(index, frozen(selected), display(merged.content) ?: return null)
            }
            if (choices.map { it.display.orderedLabels }.distinct().size != choices.size) return null
            return SyncOrderReview(key, before, collectionName, frozen(choices), project)
        }

        fun collections(key: SyncConflict, base: SyncContent, tips: List<SyncContent>): SyncOrderReview? {
            fun membership(content: SyncContent) = content.collections.associate { it.collection.id to it.collection.archived }
            fun active(content: SyncContent) = content.collections.filterNot { it.collection.archived }.sortedBy { it.collection.creationOrder }
            fun archivedSlots(content: SyncContent) = content.collections.filter { it.collection.archived }
                .associate { it.collection.id to it.collection.creationOrder }
            val slots = active(base).map { it.collection.creationOrder }
            // Actual Home reorder permutes the existing active slots without
            // touching archives. Restore/append/normalization are not reorder.
            if (tips.any { membership(it) != membership(base) || archivedSlots(it) != archivedSlots(base) ||
                    active(it).map { s -> s.collection.creationOrder } != slots }) return null
            fun order(content: SyncContent) = active(content).map { it.collection.id }
            fun project(content: SyncContent, selected: List<String>): SyncContent {
                val positions = selected.zip(slots).toMap()
                return SyncContent.capture(content.collections.map { s ->
                    positions[s.collection.id]?.let { slot -> s.copy(collection = s.collection.copy(creationOrder = slot)) } ?: s
                })
            }
            fun display(content: SyncContent): SyncReviewDisplay? {
                val rows = active(content).map { it.collection }
                if (rows.map { it.nameKey }.distinct().size != rows.size) return null
                return SyncReviewDisplay(null, orderedLabels = frozen(rows.map { it.name }))
            }
            return create(key, base, tips, "", ::order, ::project, ::display)
        }

        fun scale(key: SyncConflict, base: CollectionSnapshot, tips: List<CollectionSnapshot>): SyncOrderReview? {
            val fieldId = key.fieldId ?: return null
            val originalField = base.fields.singleOrNull { it.id == fieldId && it.type == "CHOICE" } ?: return null
            fun options(s: CollectionSnapshot) = s.choiceOptions.filter { it.fieldId == fieldId }.sortedBy { it.position }
            val ids = options(base).map { it.id }.toSet()
            if (tips.any { s -> s.fields.singleOrNull { it.id == fieldId }?.let { it.type == "CHOICE" && it.archived == originalField.archived } != true ||
                    options(s).map { it.id }.toSet() != ids }) return null
            // The proof is scoped to one collection; applying the selected
            // projection later leaves all other collections untouched.
            fun order(content: SyncContent) = options(content.collections.single()).map { it.id }
            fun project(content: SyncContent, selected: List<String>): SyncContent {
                val positions = selected.withIndex().associate { it.value to it.index }
                return SyncContent.capture(content.collections.map { s ->
                    if (s.collection.id != base.collection.id) s else s.copy(choiceOptions = s.choiceOptions.map { o ->
                        positions[o.id]?.let { o.copy(position = it) } ?: o
                    })
                })
            }
            fun display(content: SyncContent): SyncReviewDisplay? {
                val s = content.collections.single()
                val field = s.fields.single { it.id == fieldId }
                if (s.fields.count { it.nameKey == field.nameKey && it.type == field.type && it.archived == field.archived } != 1) return null
                return SyncReviewDisplay(null, field = field, orderedLabels = frozen(options(s).map { it.label }))
            }
            return create(key, SyncContent.capture(listOf(base)), tips.map { SyncContent.capture(listOf(it)) },
                base.collection.name, ::order, ::project, ::display)
        }
    }
}

/** Each order conflict group is represented exactly once. Never infer a
 * choice from numerical slot collisions without proving the original scope. */
internal fun orderReviews(base: SyncContent, tips: List<SyncContent>, conflicts: List<SyncConflict>): Map<SyncConflict, SyncOrderReview> {
    if (conflicts.isEmpty()) return emptyMap()
    if (conflicts.all { it.kind == SyncConflictKind.COLLECTION_ORDER && it.target == SyncTarget.ORDER }) {
        val review = SyncOrderReview.collections(conflicts.first(), base, tips) ?: return emptyMap()
        return conflicts.associateWith { review }
    }
    val result = mutableMapOf<SyncConflict, SyncOrderReview>()
    for ((id, group) in conflicts.filter { it.collectionId != null }.groupBy { requireNotNull(it.collectionId) }) {
        val key = group.singleOrNull()?.takeIf { it.kind == SyncConflictKind.ENTRY_ORDER && it.target == SyncTarget.FIELD } ?: continue
        val before = base.collections.singleOrNull { it.collection.id == id } ?: continue
        if (base.collections.count { it.collection.nameKey == before.collection.nameKey } != 1) continue
        val branches = tips.mapNotNull { it.collections.singleOrNull { s -> s.collection.id == id } }
        if (branches.size != tips.size) continue
        val review = SyncOrderReview.scale(key, before, branches) ?: continue
        result[key] = review
    }
    return result
}
