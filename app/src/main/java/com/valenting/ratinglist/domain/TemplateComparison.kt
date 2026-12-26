package com.valenting.ratinglist.domain

/** Both columns retain their actual field order; unaffected fields share a row by ID. */
data class TemplateComparison(
    val collectionRename: TemplateChange.CollectionRenamed?,
    val before: List<TemplateComparisonField>,
    val after: List<TemplateComparisonField>,
    val deletedArchivedFields: List<TemplateComparisonField>,
    val unattributedReorder: Boolean,
    val cardsEmptied: Int,
) {
    val activeRows: List<TemplateComparisonRow> get() = alignComparisonFields(before, after)
    // Previously archived deletions belong to a separate full-width summary section.
    // They never appear as rows in the active Before/After comparison.
}

/** Deliberate moves have two separate rows, as do any unalignable ambiguous moves.
 * Additions/removals have only one row, and aligned cells always share an ID.
 */
data class TemplateComparisonRow(
    val id: String,
    val before: TemplateComparisonField?,
    val after: TemplateComparisonField?,
    val split: Boolean = false,
) {
    // Distinct lazy-list keys for the old and new locations of the same field.
    val key: String get() = if (split) "split-${if (before != null) "before" else "after"}-$id" else id
}

/** Longest order-preserving sequence of common IDs, excluding deliberate moves.
 * Unique field IDs reduce the common-subsequence problem to an increasing
 * subsequence of After indices. The O(n log n) reconstruction avoids a quadratic
 * table for larger templates, and never assigns a move color to an ambiguous ID.
 */
private fun comparisonAnchors(
    before: List<TemplateComparisonField>,
    after: List<TemplateComparisonField>,
): List<String> {
    val afterIndex = after.withIndex().associate { it.value.field.id to it.index }
    val forcedSplit = (before.asSequence() + after.asSequence())
        .filter { it.movedCounterpartPosition != null }.map { it.field.id }.toSet()
    val candidates = before.mapNotNull { cell ->
        val id = cell.field.id
        afterIndex[id]?.takeIf { id !in forcedSplit }?.let { id to it }
    }
    if (candidates.isEmpty()) return emptyList()
    val tails = IntArray(candidates.size)
    val previous = IntArray(candidates.size) { -1 }
    var size = 0
    for (i in candidates.indices) {
        val position = candidates[i].second
        var low = 0
        var high = size
        while (low < high) {
            val mid = (low + high) / 2
            if (candidates[tails[mid]].second < position) low = mid + 1 else high = mid
        }
        if (low > 0) previous[i] = tails[low - 1]
        tails[low] = i
        if (low == size) size++
    }
    val anchors = ArrayList<String>(size)
    var cursor = tails[size - 1]
    while (cursor >= 0) {
        anchors += candidates[cursor].first
        cursor = previous[cursor]
    }
    return anchors.asReversed()
}

/** Merge the two ordered lists around shared anchors. In each gap, emit old-only
 * rows before new-only rows. Both column projections exactly equal their source
 * lists; a moved field is never paired with a different field or placed out of order.
 */
private fun alignComparisonFields(
    before: List<TemplateComparisonField>,
    after: List<TemplateComparisonField>,
): List<TemplateComparisonRow> {
    val common = before.map { it.field.id }.toSet().intersect(after.map { it.field.id }.toSet())
    val anchors = comparisonAnchors(before, after)
    return buildList {
        var old = 0
        var new = 0
        fun emitBefore() {
            val field = before[old++]
            add(TemplateComparisonRow(field.field.id, field, null, field.field.id in common))
        }
        fun emitAfter() {
            val field = after[new++]
            add(TemplateComparisonRow(field.field.id, null, field, field.field.id in common))
        }
        for (id in anchors) {
            while (before[old].field.id != id) emitBefore()
            while (after[new].field.id != id) emitAfter()
            add(TemplateComparisonRow(id, before[old++], after[new++]))
        }
        while (old < before.size) emitBefore()
        while (new < after.size) emitAfter()
    }
}

data class TemplateComparisonField(
    val field: TemplateFieldRef,
    val archived: Boolean,
    val category: TemplateChangeCategory?,
    val sortable: Boolean? = null,
    val roles: Map<TemplateFieldRole, Boolean> = emptyMap(),
    val choices: List<TemplateComparisonChoice>? = null,
    val choiceReordered: Boolean = false,
    val renamedCounterpart: TemplateFieldRef? = null,
    val movedCounterpartPosition: Int? = null,
    val removal: TemplateChange.FieldRemoved? = null,
    val restoredValueCount: Int? = null,
)

data class TemplateComparisonChoice(
    val option: TemplateChoiceRef,
    val category: TemplateChangeCategory?,
    val removedValueCount: Int? = null,
)

/** Render the same resolved state and net changes already used for save/no-op decisions.
 * Include all active fields and any otherwise-hidden permanent archive deletions.
 * No duplicate archive/restore rows and no new save semantics.
 */
fun TemplateEditRules.comparison(original: TemplateCreationDraft, draft: TemplateCreationDraft,
    changes: List<TemplateChange> = changes(original, draft)): TemplateComparison {
    require(isValid(draft))
    val resolved = resolve(draft)
    val beforeById = original.fields.mapIndexed { i, f -> f.id to i + 1 }.toMap()
    val afterById = resolved.mapIndexed { i, row -> row.field.id to i + 1 }.toMap()
    val adds = changes.filterIsInstance<TemplateChange.FieldAdded>().associateBy { it.field.id }
    val removes = changes.filterIsInstance<TemplateChange.FieldRemoved>().associateBy { it.field.id }
    val restores = changes.filterIsInstance<TemplateChange.FieldRestored>().associateBy { it.field.id }
    val renames = changes.filterIsInstance<TemplateChange.FieldRenamed>().associateBy { it.after.id }
    val sortables = changes.filterIsInstance<TemplateChange.SortableChanged>().associateBy { it.field.id }
    val order = changes.filterIsInstance<TemplateChange.FieldOrderChanged>().singleOrNull()
    val roles = changes.filterIsInstance<TemplateChange.RoleChanged>()
    val choiceAdds = changes.filterIsInstance<TemplateChange.ChoiceAdded>().groupBy { it.field.id }
    val choiceRemoves = changes.filterIsInstance<TemplateChange.ChoiceRemoved>().groupBy { it.field.id }
    val choiceRenames = changes.filterIsInstance<TemplateChange.ChoiceRenamed>().groupBy { it.field.id }
    val choiceOrders = changes.filterIsInstance<TemplateChange.ChoiceOrderChanged>().map { it.field.id }.toSet()
    val choiceChanges = choiceAdds.keys + choiceRemoves.keys + choiceRenames.keys + choiceOrders
    val moved = order?.movedIds.orEmpty()
    val modified = restores.keys + renames.keys + sortables.keys + moved + choiceChanges +
        roles.flatMap { listOfNotNull(it.before?.id, it.after?.id) }

    fun cell(field: CreationField, position: Int, after: Boolean, archived: Boolean = false): TemplateComparisonField {
        val id = field.id
        val category = when {
            id in removes -> TemplateChangeCategory.REMOVED
            id in adds -> TemplateChangeCategory.ADDED
            id in modified -> TemplateChangeCategory.MODIFIED
            else -> null
        }
        val relevantRoles = if (archived) emptyMap() else roles.filter { it.before?.id == id || it.after?.id == id }
            .associate { it.role to ((if (after) it.after else it.before)?.id == id) }
        // New/removed fields need only the role they actually hold on their existing side.
        val displayRoles = if (id in adds || id in removes || id in restores) relevantRoles.filterValues { it } else relevantRoles
        val options = if (!archived && field.type == FieldType.CHOICE && (id in choiceChanges || id in adds)) {
            val source = field.choiceEdit?.options ?: field.choiceLabels.mapIndexed { i, label -> ChoiceOption("new-$i", label) }
            val added = choiceAdds[id].orEmpty().map { it.option.id }.toSet()
            val removed = choiceRemoves[id].orEmpty().associateBy { it.option.id }
            val renamed = choiceRenames[id].orEmpty().map { it.before.id }.toSet()
            source.mapIndexed { i, option ->
                TemplateComparisonChoice(TemplateChoiceRef(option.id, CollectionRules.name(option.label), i + 1),
                    when {
                        id in adds || option.id in added -> TemplateChangeCategory.ADDED
                        option.id in removed -> TemplateChangeCategory.REMOVED
                        option.id in renamed -> TemplateChangeCategory.MODIFIED
                        else -> null
                    }, removed[option.id]?.valueCount)
            }
        } else null
        return TemplateComparisonField(
            field = TemplateFieldRef(id, CollectionRules.name(field.name), field.type, position),
            archived = archived,
            category = category,
            sortable = field.sortable.takeIf { !archived && (id in adds || id in sortables) },
            roles = displayRoles,
            choices = options,
            choiceReordered = !archived && id in choiceOrders,
            renamedCounterpart = renames[id]?.let { if (after) it.before else it.after },
            movedCounterpartPosition = if (id in moved) (if (after) beforeById else afterById)[id] else null,
            removal = removes[id].takeIf { !after },
            restoredValueCount = restores[id]?.valueCount.takeIf { after && !archived },
        )
    }
    return TemplateComparison(
        collectionRename = changes.filterIsInstance<TemplateChange.CollectionRenamed>().singleOrNull(),
        before = original.fields.mapIndexed { i, f -> cell(f, i + 1, false) },
        after = resolved.mapIndexed { i, row -> cell(row.field, i + 1, true) },
        deletedArchivedFields = storedFields.mapIndexedNotNull { i, stored ->
            if (stored.archived && removes[stored.field.id]?.action == FieldRemoval.DELETE)
                cell(stored.field, i + 1, false, true) else null
        },
        // Even if some moves are known, an archive/restore can introduce another
        // order change that has no trustworthy owner. Do not color guessed moves.
        unattributedReorder = order != null &&
            order.before.filter { it.id !in moved }.map { it.id } != order.after.filter { it.id !in moved }.map { it.id },
        cardsEmptied = changes.filterIsInstance<TemplateChange.CardsEmptied>().singleOrNull()?.count ?: 0,
    )
}
