package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*

/** A field (including its scale and values), or one Choice option and its
 * dependent slots. Ordinary merge and causal verification are unchanged.
 * Only reviewed resolution projects the chosen slice onto the proven inputs. */
internal class SyncDependencyReview private constructor(
    val conflict: SyncConflict,
    private val base: CollectionSnapshot,
    private val tips: List<CollectionSnapshot>,
    private val field: FieldEntity,
    private val option: ChoiceOptionEntity?,
    private val affectedCards: Set<String>,
    private val alternatives: List<Pair<Int, DependencySlice>>,
) {
    private data class DependencySlice(val field: FieldEntity?, val options: List<ChoiceOptionEntity>,
        val values: List<FieldValueEntity>)

    private fun display(snapshot: CollectionSnapshot): SyncReviewDisplay {
        val target = snapshot.fields.single { it.id == field.id }
        val contents = snapshot.copy(cards = frozen(snapshot.cards.filter { it.id in affectedCards }),
            values = frozen(snapshot.values.filter { it.cardId in affectedCards }))
        return SyncReviewDisplay(target.name, structure = SyncReviewStructure(contents, false,
            dependencyFieldId = target.id, dependencyOptionId = option?.id))
    }

    fun item(): SyncReviewItem = SyncReviewItem(conflict, base.collection.name, emptyList(), display(base),
        frozen(alternatives.map { (index, candidate) ->
            SyncReviewAlternative(index, if (candidate.field == null || (option != null && candidate.options.isEmpty()))
                SyncReviewDisplay(null) else display(tips[index]))
        }))

    /** Other fields, values, card identity, names and metadata remain the
     * authored input. Never synthesize a card or delete an independent card. */
    private fun project(snapshot: CollectionSnapshot, chosen: DependencySlice, layout: CollectionSnapshot): CollectionSnapshot {
        val presentCards = snapshot.cards.map { it.id }.toSet()
        val values = snapshot.values.filterNot { it.fieldId == field.id && (option == null || it.cardId in affectedCards) } +
            chosen.values.filter { it.cardId in presentCards }
        if (option == null) {
            val positions = layout.fields.associate { it.id to it.position }
            val fields = (snapshot.fields.filterNot { it.id == field.id } + listOfNotNull(chosen.field)).map {
                it.copy(position = positions.getValue(it.id))
            }
            val secondary = if (base.collection.secondaryFieldId == field.id) layout.collection.secondaryFieldId
                else snapshot.collection.secondaryFieldId
            return snapshot.copy(collection = snapshot.collection.copy(secondaryFieldId = secondary), fields = fields, values = values,
                choiceOptions = snapshot.choiceOptions.filterNot { it.fieldId == field.id } + chosen.options)
        }
        val positions = layout.choiceOptions.filter { it.fieldId == field.id }.associate { it.id to it.position }
        val options = (snapshot.choiceOptions.filterNot { it.id == option.id } + chosen.options).map {
            if (it.fieldId == field.id) it.copy(position = positions.getValue(it.id)) else it
        }
        return snapshot.copy(choiceOptions = options, values = values)
    }

    fun projected(index: Int): List<CollectionSnapshot> {
        val chosen = alternatives.singleOrNull { it.first == index }?.second ?: throw SyncResolutionInvalid()
        return (listOf(base) + tips).map { project(it, chosen, tips[index]) }
    }

    /** Both scoped alternatives must be accepted by ordinary merge. Another
     * conflict in this collection or a card losing its last value is a barrier. */
    private fun safe(index: Int): Boolean = try {
        val rows = projected(index).map { SyncContent.capture(listOf(it)) }
        SyncMerge.merge(rows.first(), rows.drop(1)) is SyncMergeResult.Merged
    } catch (_: IllegalArgumentException) { false }
      catch (_: IllegalStateException) { false }

    companion object {
        private fun slice(snapshot: CollectionSnapshot, field: FieldEntity, option: ChoiceOptionEntity?, cards: Set<String>): DependencySlice {
            val actual = snapshot.fields.singleOrNull { it.id == field.id }
            return DependencySlice(actual?.copy(position = 0),
                frozen(snapshot.choiceOptions.filter { if (option == null) it.fieldId == field.id else it.id == option.id }
                    .map { if (option == null) it else it.copy(position = 0) }.sortedBy { it.id }),
                frozen(snapshot.values.filter { it.fieldId == field.id && (option == null || it.cardId in cards) }
                    .sortedBy { it.cardId }))
        }

        fun create(conflict: SyncConflict, base: CollectionSnapshot, tips: List<CollectionSnapshot>): SyncDependencyReview? {
            if (conflict.kind != SyncConflictKind.DELETE_EDIT || conflict.target !in setOf(SyncTarget.FIELD, SyncTarget.OPTION) ||
                conflict.collectionId != base.collection.id) return null
            val field = base.fields.singleOrNull { it.id == conflict.fieldId } ?: return null
            val option = if (conflict.target == SyncTarget.OPTION) base.choiceOptions.singleOrNull {
                it.id == conflict.optionId && it.fieldId == field.id
            } ?: return null else null
            val all = listOf(base) + tips
            val baseCardIds = base.cards.map { it.id }.toSet()
            // A missing card could be an explicit deletion or a last-value cascade.
            if (tips.any { branch -> !branch.cards.map { it.id }.toSet().containsAll(baseCardIds) }) return null
            if (base.fields.any { it.id != field.id && it.nameKey == field.nameKey && it.position == field.position && it.archived == field.archived }) return null
            if (option == null) {
                if (field.isPrimary) return null
                // Same field layout except the target deletion; preserve the
                // authored positions. Other field properties remain mergeable.
                fun layout(s: CollectionSnapshot) = s.fields.sortedWith(compareBy({ it.archived }, { it.position }, { it.id }))
                    .map { it.id to it.archived }
                val beforeLayout = layout(base)
                if (tips.any { s ->
                    val f = s.fields.singleOrNull { it.id == field.id }
                    val secondaryConflict = if (base.collection.secondaryFieldId == field.id)
                        s.collection.secondaryFieldId != f?.id else s.collection.secondaryFieldId == field.id
                    secondaryConflict || f?.isPrimary == true || (f != null && f.type != field.type) ||
                        layout(s) != beforeLayout.filter { it.first != field.id || f != null }
                }) return null
                val retainedPositions = base.fields.associate { it.id to it.position }
                if (tips.any { s -> s.fields.any { it.id == field.id } && s.fields.associate { it.id to it.position } != retainedPositions }) return null
            } else {
                if (field.type != "CHOICE" || tips.any { s -> s.fields.singleOrNull { it.id == field.id } != field }) return null
                fun order(s: CollectionSnapshot) = s.choiceOptions.filter { it.fieldId == field.id }.sortedBy { it.position }.map { it.id }
                val beforeOrder = order(base)
                if (tips.any { s -> order(s) != beforeOrder.filter { it != option.id || s.choiceOptions.any { o -> o.id == option.id } } }) return null
            }
            val affectedCards = all.flatMap { s -> s.values.filter { v -> v.fieldId == field.id &&
                (option == null || v.choiceOptionId == option.id) }.map { it.cardId } }.toSet()
            // A deletion only clears slots previously using the removed
            // option. A concurrent new selection may replace a different
            // original option, but never overwrite an independent
            // reassignment on the deleting or surviving branch.
            if (option != null) {
                val oldSlots = base.values.filter { it.fieldId == field.id }.associateBy { it.cardId }
                for (branch in tips) {
                    val slots = branch.values.filter { it.fieldId == field.id }.associateBy { it.cardId }
                    val removed = branch.choiceOptions.none { it.id == option.id }
                    for (id in affectedCards) {
                        val old = oldSlots[id]
                        val current = slots[id]
                        if (removed) {
                            if (current != old?.takeUnless { it.choiceOptionId == option.id }) return null
                        } else if (current != null && current.choiceOptionId != option.id && current != old) return null
                    }
                }
            }
            val before = slice(base, field, option, affectedCards)
            val candidates = tips.map { slice(it, field, option, affectedCards) }
            fun deleted(s: DependencySlice) = if (option == null) s.field == null else s.options.isEmpty()
            val changes = candidates.filter { it != before }.distinct()
            if (changes.size != 2 || changes.count(::deleted) != 1) return null
            val alternatives = candidates.mapIndexed { i, c -> i to c }.filter { it.second != before }.distinctBy { it.second }
            if (option == null && tips.indices.filter { deleted(candidates[it]) }.map { i ->
                tips[i].fields.associate { it.id to it.position }
            }.distinct().size != 1) return null
            val review = SyncDependencyReview(conflict, base, tips, field, option, affectedCards, alternatives)
            return review.takeIf { alternatives.all { a -> it.safe(a.first) } }
        }
    }
}

/** At most one dependency decision per collection. A field decision subsumes
 * subordinate option/value/FK conflicts only when ordinary merge proves that
 * every other modification is compatible. */
internal fun dependencyReviews(base: SyncContent, tips: List<SyncContent>, conflicts: List<SyncConflict>): Map<String, SyncDependencyReview> {
    val out = mutableMapOf<String, SyncDependencyReview>()
    // Ordinary merge sometimes reports the dependency as an invalid
    // template rather than a field key (e.g. a new option under a removed
    // field). Derive candidate keys from the actual deletion and require
    // a real conflict in that collection plus both scoped merge proofs.
    for (id in conflicts.mapNotNull { it.collectionId }.distinct()) {
        val collection = base.collections.singleOrNull { it.collection.id == id } ?: continue
        val branches = tips.mapNotNull { it.collections.singleOrNull { s -> s.collection.id == id } }
        if (branches.size != tips.size) continue
        val fieldIds = branches.map { s -> s.fields.map { it.id }.toSet() }
        val optionIds = branches.map { s -> s.choiceOptions.map { it.id }.toSet() }
        val keys = collection.fields.filter { f -> fieldIds.any { f.id !in it } }.map { f ->
            SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.FIELD, id, fieldId = f.id)
        } + collection.choiceOptions.filter { o -> fieldIds.all { o.fieldId in it } && optionIds.any { o.id !in it } }.map { o ->
            SyncConflict(SyncConflictKind.DELETE_EDIT, SyncTarget.OPTION, id, fieldId = o.fieldId, optionId = o.id)
        }
        val reviews = keys.mapNotNull { SyncDependencyReview.create(it, collection, branches) }
        reviews.singleOrNull()?.let { out[collection.collection.id] = it }
    }
    return out
}
