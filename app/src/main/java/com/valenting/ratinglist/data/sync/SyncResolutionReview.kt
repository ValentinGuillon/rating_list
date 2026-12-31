package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.ChoiceOptionEntity
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.data.local.rawValue
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.ImageValues

internal class SyncResolutionInvalid : IllegalStateException("The selected alternatives cannot form a valid shared profile")

/** A human-readable value, not authority to write arbitrary data. Choice
 * options are carried by stable ID; rendering uses the existing typed UI. */
internal data class SyncReviewDisplay(val raw: String?, val field: FieldEntity? = null,
    val options: List<ChoiceOptionEntity> = emptyList(),
    val dateEntries: List<DateEntryMetadata> = emptyList(),
    val structure: SyncReviewStructure? = null,
    val templateLayout: SyncReviewTemplateLayout? = null,
    val orderedLabels: List<String>? = null) {
    val imageHashes: List<String> get() = if (this.field?.type == FieldType.IMAGES.name && raw != null) ImageValues.decode(raw) else emptyList()
    // Occurrence IDs are essential to resolution but invisible to the user.
    // Do not mistake them for distinguishing human-readable context.
    fun visibleIdentity() = copy(dateEntries = dateEntries.map { it.copy(id = "00000000-0000-0000-0000-000000000000") })
}
internal data class SyncReviewAlternative(val inputIndex: Int, val display: SyncReviewDisplay, val combined: Boolean = false)
internal data class SyncReviewItem(val conflict: SyncConflict, val collectionName: String,
    val cardContext: List<SyncReviewDisplay>, val before: SyncReviewDisplay,
    val alternatives: List<SyncReviewAlternative>, val originalEntryPosition: Int? = null,
    val completeCollection: Boolean = false, val baseKnown: Boolean = true)

/** No journal revision: ordinary read fences advance it even when the
 * exact conflicting inputs and local content have not changed. The actual
 * write checks the freshly captured enrollment, as well as this review. */
internal data class SyncResolutionReview(val accountId: String, val namespace: String,
    val replicaId: String, val appliedCommitId: String, val appliedStateId: String,
    val conflictId: String, val items: List<SyncReviewItem>, val general: Boolean = false) {
    val imageHashes: Set<String> get() = items.flatMap { item ->
        (item.cardContext + item.before + item.alternatives.map { it.display }).flatMap { it.imageHashes }
    }.toSet() + items.flatMap { item ->
        (listOf(item.before) + item.alternatives.map { it.display }).flatMap { it.structure?.imageHashes.orEmpty() }
    }.toSet()

    /** Historical Before/context images are for inspection only. An accepted
     * deletion can make their bytes unavailable. Every selectable alternative
     * and any displayed image still required by a live tip/local head must
     * remain intact; actual resolution re-verifies the remote graph. */
    fun requiredImageHashes(live: Set<String>): Set<String> = imageHashes.intersect(live) +
        items.flatMap { item -> item.alternatives.flatMap { alternative ->
            alternative.display.imageHashes + alternative.display.structure?.imageHashes.orEmpty()
        } }
}
internal data class SyncResolutionRequest(val review: SyncResolutionReview, val selections: Map<SyncConflict, Int>)

private val reviewableTypes = setOf(FieldType.TEXT, FieldType.LONG_TEXT, FieldType.NUMBER,
    FieldType.CHOICE, FieldType.PERIOD, FieldType.DURATION, FieldType.TAGS, FieldType.DATE, FieldType.IMAGES)

internal fun CollectionSnapshot.display(field: FieldEntity, value: FieldValueEntity?) = SyncReviewDisplay(
    value?.rawValue(FieldType.valueOf(field.type)), field, frozen(choiceOptions.filter { it.fieldId == field.id }),
    if (field.type == FieldType.DATE.name) frozen(syncDateOccurrences(value).map { it.metadata }) else emptyList())

private fun occurrenceDisplay(field: FieldEntity, value: SyncDateOccurrence?) = SyncReviewDisplay(
    value?.token, field, dateEntries = listOfNotNull(value?.metadata))

private fun CollectionSnapshot.reviewCardContext(cardId: String): List<SyncReviewDisplay>? {
    // Use the ordinary Primary/Secondary context first. If
    // another card shares it, expand the saved non-image fields.
    // A mere image count cannot identify an image, and identical
    // remaining labels require a more complete future review.
    val previewFields = listOfNotNull(fields.single { it.isPrimary },
        fields.singleOrNull { it.id == collection.secondaryFieldId })
        .filter { it.type != FieldType.IMAGES.name }
    val valuesByCard = values.groupBy { it.cardId }.mapValues { (_, rows) -> rows.associateBy { it.fieldId } }
    fun contextFor(id: String, fields: List<FieldEntity>) = fields.map { f ->
        display(f, valuesByCard[id]?.get(f.id))
    }
    fun uniqueContext(fields: List<FieldEntity>): List<SyncReviewDisplay>? {
        val own = contextFor(cardId, fields)
        val visible = own.map { it.visibleIdentity() }
        return own.takeIf { cards.none { other -> other.id != cardId &&
            contextFor(other.id, fields).map { it.visibleIdentity() } == visible } }
    }
    val fullFields = (previewFields + fields.sortedWith(compareBy({ it.archived }, { it.position }, { it.id })))
        .distinctBy { it.id }.filter { it.type != FieldType.IMAGES.name }
    return uniqueContext(previewFields) ?: uniqueContext(fullFields)
}

/** Only conflicts produced directly by the independent input frontier can
 * use this selection model. A nested/virtual subgroup or unsupported
 * structural/order conflict cannot be resolved by selecting a whole device
 * or pretending a partial review covered it. */
internal fun SyncPlan.Conflicted.reviewItems(): List<SyncReviewItem>? {
    if (!directInputs || conflicts.isEmpty() || involvedTips != tips) return null
    val result = mutableListOf<SyncReviewItem>()
    val dependencies = dependencyReviews(base.content, tips.map { it.content }, conflicts)
    val emittedDependencies = mutableSetOf<String>()
    val layouts = templateLayoutReviews(base.content, tips.map { it.content }, conflicts)
    val emittedLayouts = mutableSetOf<String>()
    val orders = orderReviews(base.content, tips.map { it.content }, conflicts)
    val emittedOrders = mutableSetOf<SyncConflict>()
    for (conflict in conflicts) {
        val order = orders[conflict]
        if (order != null) {
            if (emittedOrders.add(order.conflict)) result += order.item()
            continue
        }
        val layout = layouts[conflict.collectionId]
        if (layout != null) {
            val collection = base.content.collections.single { it.collection.id == conflict.collectionId }
            if (base.content.collections.count { it.collection.nameKey == collection.collection.nameKey } > 1) return null
            if (emittedLayouts.add(collection.collection.id)) result += layout.item()
            continue
        }
        val dependency = dependencies[conflict.collectionId]
        if (dependency != null) {
            val collection = base.content.collections.single { it.collection.id == conflict.collectionId }
            if (base.content.collections.count { it.collection.nameKey == collection.collection.nameKey } > 1) return null
            if (emittedDependencies.add(collection.collection.id)) result += dependency.item()
            continue
        }
        val structural = conflict.kind == SyncConflictKind.DELETE_EDIT && conflict.target in setOf(SyncTarget.CARD, SyncTarget.COLLECTION)
        if (conflict.kind != SyncConflictKind.CONCURRENT_CHANGE && !structural &&
            !(conflict.target == SyncTarget.DATE_ENTRY && conflict.kind == SyncConflictKind.INVALID_COMBINATION)) return null
        val collection = base.content.collections.singleOrNull { it.collection.id == conflict.collectionId } ?: return null
        // The current compact dialog does not distinguish same-name
        // collections. Refuse an ambiguous human review, never prohibit
        // duplicate names in the actual data or merge.
        if (base.content.collections.count { it.collection.nameKey == collection.collection.nameKey } > 1) return null
        val collectionBranches = tips.map { tip -> tip.content.collections.singleOrNull { it.collection.id == conflict.collectionId } }
        if (structural && conflict.target == SyncTarget.COLLECTION) {
            val options = structuralDeletionAlternatives(collection, collectionBranches) ?: return null
            result += SyncReviewItem(conflict, collection.collection.name, emptyList(), collection.structureDisplay(),
                frozen(options.map { (index, snapshot) -> SyncReviewAlternative(index, snapshot?.structureDisplay() ?: SyncReviewDisplay(null)) }))
            continue
        }
        val branches = collectionBranches.map { it ?: return null }
        fun <T> alternatives(before: T, values: List<T>, display: (T) -> SyncReviewDisplay): List<SyncReviewAlternative> =
            values.withIndex().filter { it.value != before }.distinctBy { it.value }
                .map { SyncReviewAlternative(it.index, display(it.value)) }
        val item = when (conflict.target) {
            SyncTarget.NAME -> {
                val before = collection.collection.name
                SyncReviewItem(conflict, before, emptyList(), SyncReviewDisplay(before),
                    alternatives(before, branches.map { it.collection.name }) { SyncReviewDisplay(it) })
            }
            SyncTarget.CARD -> {
                if (!structural) return null
                // A card's retained values must have the same meaning on
                // every branch. Template/delete dependency review is separate.
                if (branches.any { it.fields != collection.fields || it.choiceOptions != collection.choiceOptions ||
                    it.collection.secondaryFieldId != collection.collection.secondaryFieldId }) return null
                val cardId = conflict.cardId ?: return null
                val before = collection.cardContentMap()[cardId] ?: return null
                val options = structuralDeletionAlternatives(before, branches.map { it.cardContentMap()[cardId] }) ?: return null
                val context = collection.reviewCardContext(cardId) ?: return null
                SyncReviewItem(conflict, collection.collection.name, frozen(context), collection.structureDisplay(before),
                    options.map { (index, card) -> SyncReviewAlternative(index,
                        card?.let { branches[index].structureDisplay(it) } ?: SyncReviewDisplay(null)) })
            }
            SyncTarget.VALUE, SyncTarget.DATE_ENTRY -> {
                val field = collection.fields.singleOrNull { it.id == conflict.fieldId } ?: return null
                if (FieldType.valueOf(field.type) !in reviewableTypes ||
                    branches.any { s -> s.fields.singleOrNull { it.id == field.id } != field }) return null
                // The displayed label must mean the same thing on every
                // branch and in the merged template, not just share an ID.
                if (field.type == FieldType.CHOICE.name && branches.any { s ->
                    s.choiceOptions.filter { it.fieldId == field.id } != collection.choiceOptions.filter { it.fieldId == field.id }
                }) return null
                val cardId = conflict.cardId ?: return null
                if (collection.cards.none { it.id == cardId } || branches.any { s -> s.cards.none { it.id == cardId } }) return null
                fun CollectionSnapshot.value() = values.singleOrNull { it.cardId == cardId && it.fieldId == field.id }
                val before = collection.value()
                val context = collection.reviewCardContext(cardId) ?: return null
                if (conflict.target == SyncTarget.DATE_ENTRY) {
                    if (field.type != FieldType.DATE.name || conflict.dateEntryId == null) return null
                    val beforeDates = syncDateOccurrences(before)
                    val entry = beforeDates.singleOrNull { it.metadata.id == conflict.dateEntryId }
                    val candidates = branches.map { branch ->
                        syncDateOccurrences(branch.value()).singleOrNull { it.metadata.id == conflict.dateEntryId }
                    }
                    val options = dateResolutionAlternatives(conflict.kind, entry, candidates) ?: return null
                    SyncReviewItem(conflict, collection.collection.name, frozen(context), occurrenceDisplay(field, entry),
                        options.map { (index, date) -> SyncReviewAlternative(index, occurrenceDisplay(field, date)) },
                        beforeDates.indexOfFirst { it.metadata.id == conflict.dateEntryId }.takeIf { it >= 0 }?.plus(1))
                } else SyncReviewItem(conflict, collection.collection.name, frozen(context), collection.display(field, before),
                    alternatives(before, branches.map { it.value() }) { collection.display(field, it) })
            }
            else -> return null
        }
        if (item.alternatives.size < 2 ||
            item.alternatives.map { it.display.visibleIdentity() }.distinct().size != item.alternatives.size) return null
        result += item.copy(alternatives = frozen(item.alternatives))
    }
    return frozen(result)
}

/** Require fully applied and acknowledged remote observations before
 * offering a choice. Evidence from a failed/incomplete read is a barrier. */
internal fun SyncJournalSnapshot.reviewResolution(general: Boolean = false): SyncResolutionReview? {
    val conflict = plan as? SyncPlan.Conflict ?: return null
    if (pendingIds.isNotEmpty() || deferredLocal != null) return null
    val chain = localChain ?: return null
    val fence = chainReadFence ?: return null
    if (chain.applied != chain.observed.copy(slot = "applied") || fence.overflow) return null
    val verified = chain.verifyActive(commits) ?: return null
    val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, verified.origin)
    if (verified.activeScope != conflict.tips.first().scope || fence.required != SyncChainReadFence.recordKeys(target, verified)) return null
    val precise = if (general) null else (conflict as? SyncPlan.Conflicted)?.reviewItems()
    val items = precise ?: SyncGeneralReview.build(conflict)?.items ?: return null
    return SyncResolutionReview(enrollment.accountId, enrollment.namespace, enrollment.replicaId,
        enrollment.appliedCommitId, enrollment.appliedStateId, conflict.conflictId, items, general = precise == null)
}

/** Recompute the result of ALL decisions together, including compatible
 * edits outside those slots. No unresolved/invalid combination is applied. */
internal fun SyncJournalSnapshot.resolutionCommit(request: SyncResolutionRequest): SyncCommit {
    val review = reviewResolution(request.review.general) ?: throw SyncJournalStale()
    if (review != request.review) throw SyncJournalStale()
    val conflict = plan as SyncPlan.Conflict
    val choices = request.selections
    if (choices.keys != review.items.map { it.conflict }.toSet() || review.items.any { item ->
        item.alternatives.none { it.inputIndex == choices[item.conflict] }
    }) throw SyncResolutionInvalid()
    val content = if (review.general) {
        (SyncGeneralReview.build(conflict) ?: throw SyncResolutionInvalid()).resolve(choices)
    } else {
        val precise = conflict as? SyncPlan.Conflicted ?: throw SyncResolutionInvalid()
        (SyncMerge.mergeReviewed(precise.base.content, precise.tips.map { it.content }, choices)
            as? SyncMergeResult.Merged)?.content ?: throw SyncResolutionInvalid()
    }
    val resolved = SyncHistory.resolveReviewedProfile(conflict.tips.first().scope, commits, conflict.conflictId,
        content, setOf(applied.id))
    if (resolved is SyncPlan.Blocked) {
        if (resolved.reason == SyncBlock.LIMIT_EXCEEDED) throw SyncJournalLimit()
        throw SyncResolutionInvalid()
    }
    return (resolved as? SyncPlan.Ready)?.commit ?: throw SyncResolutionInvalid()
}
