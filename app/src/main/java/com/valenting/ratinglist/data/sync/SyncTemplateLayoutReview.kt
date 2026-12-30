package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldEntity

/** Layout is only order and roles; membership, labels, sortability, options
 * and values are still reconciled by the ordinary merge. */
internal data class SyncTemplateLayout(val active: List<String>, val archived: List<String>, val secondary: String?) {
    val primary: String get() = active.first()
}

private fun CollectionSnapshot.layout(): SyncTemplateLayout {
    fun order(archived: Boolean) = frozen(fields.filter { it.archived == archived }
        .sortedWith(compareBy({ it.position }, { it.id })).map { it.id })
    return SyncTemplateLayout(order(false), order(true), collection.secondaryFieldId)
}

internal data class SyncReviewTemplateLayout(val fields: List<FieldEntity>, val secondaryId: String?)
private fun CollectionSnapshot.layoutDisplay() = SyncReviewDisplay(null, templateLayout = SyncReviewTemplateLayout(
    frozen(fields.sortedWith(compareBy({ it.archived }, { it.position }, { it.id }))), collection.secondaryFieldId))

/** A unique edit to a component survives either decision. When a component
 * genuinely competes, only an authored changed alternative is selectable. */
private class LayoutComponent<T>(private val base: T, private val branches: List<T>) {
    val changes = branches.filter { it != base }.distinct()
    val possible: List<T> = changes.ifEmpty { listOf(base) }
    fun allowed(index: Int): Boolean = changes.size <= 1 || branches[index] != base
    fun value(index: Int): T = if (changes.size <= 1) possible.single() else branches[index]
}

internal class SyncTemplateLayoutReview private constructor(
    val conflict: SyncConflict, private val before: CollectionSnapshot,
    private val alternatives: List<Alternative>
) {
    private data class Alternative(val index: Int, val layout: SyncTemplateLayout, val result: CollectionSnapshot)

    fun selected(index: Int): SyncTemplateLayout = alternatives.singleOrNull { it.index == index }?.layout
        ?: throw SyncResolutionInvalid()

    fun item() = SyncReviewItem(conflict, before.collection.name, emptyList(), before.layoutDisplay(),
        frozen(alternatives.map { SyncReviewAlternative(it.index, it.result.layoutDisplay()) }))

    companion object {
        fun create(key: SyncConflict, base: CollectionSnapshot, tips: List<CollectionSnapshot>): SyncTemplateLayoutReview? {
            // Fixed membership and archive groups: adding/removing fields or
            // changing types/archive state requires a different dependency review.
            fun membership(s: CollectionSnapshot) = s.fields.associate { it.id to (it.type to it.archived) }
            if (tips.any { membership(it) != membership(base) }) return null
            val before = base.layout()
            val branches = tips.map { it.layout() }
            val active = LayoutComponent(before.active, branches.map { it.active })
            val archived = LayoutComponent(before.archived, branches.map { it.archived })
            val secondary = LayoutComponent(before.secondary, branches.map { it.secondary })
            // If independent combinations could put Secondary in Primary,
            // the active layout and roles are an inseparable authored choice.
            // This also covers the automatic clearing of a promoted Secondary.
            val coupled = active.possible.any { order -> secondary.possible.any { it == order.first() } } ||
                (before.secondary != null && branches.any { it.primary == before.secondary && it.secondary == null } &&
                    active.changes.size > 1)
            val roles = LayoutComponent(before.active to before.secondary, branches.map { it.active to it.secondary })
            if (active.changes.size <= 1 && archived.changes.size <= 1 && secondary.changes.size <= 1 && !coupled) return null
            val candidates = mutableListOf<Pair<Int, SyncTemplateLayout>>()
            for (i in branches.indices) {
                if (!archived.allowed(i)) continue
                if (coupled && !roles.allowed(i)) continue
                if (!coupled && (!active.allowed(i) || !secondary.allowed(i))) continue
                val (order, second) = if (coupled) roles.value(i) else active.value(i) to secondary.value(i)
                val layout = SyncTemplateLayout(order, archived.value(i), second)
                if (second == layout.primary) return null
                candidates += i to layout
            }
            val distinct = candidates.distinctBy { it.second }
            if (distinct.size < 2) return null
            // A branch with a distinct change in any competing component must
            // have an eligible representative; do not omit a third alternative
            // simply because another component on that branch is unchanged.
            fun <T> covered(component: LayoutComponent<T>, get: (SyncTemplateLayout) -> T): Boolean =
                component.changes.size <= 1 || distinct.map { get(it.second) }.toSet().containsAll(component.changes)
            if (!covered(archived) { it.archived } || if (coupled) !covered(roles) { it.active to it.secondary }
                else !covered(active) { it.active } || !covered(secondary) { it.secondary }) return null
            // Do not present an ambiguous pair of independently competing
            // components as a single branch selector. Those need separate review.
            val competing = (if (coupled) listOf(roles.changes.size) else listOf(active.changes.size, secondary.changes.size)) + archived.changes.size
            if (competing.count { it > 1 } != 1) return null
            val baseContent = SyncContent.capture(listOf(base))
            val tipContents = tips.map { SyncContent.capture(listOf(it)) }
            val alternatives = distinct.map { (index, layout) ->
                val merged = SyncMerge.mergeTemplateLayouts(baseContent, tipContents, mapOf(base.collection.id to layout))
                    as? SyncMergeResult.Merged ?: return null
                val result = merged.content.collections.single()
                // Same-name/type fields are legal, but a layout review must
                // identify them independently of the position being chosen.
                fun identifiable(s: CollectionSnapshot) = s.fields.map { Triple(it.nameKey, it.type, it.archived) }.distinct().size == s.fields.size
                if (!identifiable(base) || !identifiable(result)) return null
                Alternative(index, layout, result)
            }
            if (alternatives.map { it.result.layoutDisplay() }.distinct().size != alternatives.size) return null
            return SyncTemplateLayoutReview(key, base, frozen(alternatives))
        }
    }
}

/** Only proven original direct-frontier conflicts can produce layout choices.
 * All alternatives must pass the full ordinary merge of their collection. */
internal fun templateLayoutReviews(base: SyncContent, tips: List<SyncContent>, conflicts: List<SyncConflict>): Map<String, SyncTemplateLayoutReview> {
    val result = mutableMapOf<String, SyncTemplateLayoutReview>()
    for ((id, group) in conflicts.filter { it.collectionId != null }.groupBy { requireNotNull(it.collectionId) }) {
        if (group.any { it.target != SyncTarget.TEMPLATE || it.kind !in setOf(SyncConflictKind.CONCURRENT_CHANGE,
                SyncConflictKind.ENTRY_ORDER, SyncConflictKind.INVALID_COMBINATION) }) continue
        val before = base.collections.singleOrNull { it.collection.id == id } ?: continue
        val branches = tips.mapNotNull { it.collections.singleOrNull { s -> s.collection.id == id } }
        if (branches.size != tips.size) continue
        val review = SyncTemplateLayoutReview.create(group.first(), before, branches) ?: continue
        result[id] = review
    }
    return result
}
