package com.valenting.ratinglist.domain

/** A field label alone is not an identity: duplicate labels and types are allowed. */
data class TemplateFieldRef(val id: String, val name: String, val type: FieldType, val position: Int)
data class TemplateRatingRef(val id: String, val label: String, val position: Int)
enum class TemplateChangeCategory { ADDED, REMOVED, MODIFIED }
enum class TemplateFieldRole { PRIMARY, SECONDARY }

/** Net changes relative to the original snapshot, not a history of editor actions. */
sealed class TemplateChange(val category: TemplateChangeCategory) {
    data class CollectionRenamed(val before: String, val after: String) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class FieldAdded(val field: TemplateFieldRef, val sortable: Boolean, val ratings: List<String>) : TemplateChange(TemplateChangeCategory.ADDED)
    data class FieldRemoved(val field: TemplateFieldRef, val action: FieldRemoval, val valueCount: Int, val wasArchived: Boolean) : TemplateChange(TemplateChangeCategory.REMOVED)
    data class FieldRestored(val field: TemplateFieldRef, val valueCount: Int) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class FieldRenamed(val before: TemplateFieldRef, val after: TemplateFieldRef) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class SortableChanged(val field: TemplateFieldRef, val before: Boolean, val after: Boolean) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class CardsEmptied(val count: Int) : TemplateChange(TemplateChangeCategory.REMOVED)
    data class FieldOrderChanged(val before: List<TemplateFieldRef>, val after: List<TemplateFieldRef>,
        val movedIds: Set<String> = emptySet()) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class RoleChanged(val role: TemplateFieldRole, val before: TemplateFieldRef?, val after: TemplateFieldRef?) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class RatingAdded(val field: TemplateFieldRef, val option: TemplateRatingRef) : TemplateChange(TemplateChangeCategory.ADDED)
    data class RatingRemoved(val field: TemplateFieldRef, val option: TemplateRatingRef, val valueCount: Int) : TemplateChange(TemplateChangeCategory.REMOVED)
    data class RatingRenamed(val field: TemplateFieldRef, val before: TemplateRatingRef, val after: TemplateRatingRef) : TemplateChange(TemplateChangeCategory.MODIFIED)
    data class RatingOrderChanged(val field: TemplateFieldRef, val before: List<TemplateRatingRef>, val after: List<TemplateRatingRef>) : TemplateChange(TemplateChangeCategory.MODIFIED)
}

/** Compare the same resolved fields and normalized labels that the repository saves.
 * Call only for a valid update; creation has its own existing confirmation rules.
 */
fun TemplateEditRules.changes(original: TemplateCreationDraft, draft: TemplateCreationDraft,
    moveTrace: List<String> = emptyList()): List<TemplateChange> {
    require(isValid(draft))
    fun fieldRef(field: CreationField, position: Int) =
        TemplateFieldRef(field.id, CollectionRules.name(field.name), field.type, position)
    fun ratingRefs(options: List<RatingChoice>) = options.mapIndexed { index, option ->
        TemplateRatingRef(option.id, CollectionRules.name(option.label), index + 1)
    }
    val before = original.fields.mapIndexed { index, field -> fieldRef(field, index + 1) }
    val beforeById = before.associateBy { it.id }
    val storedRefs = storedFields.mapIndexed { index, stored ->
        beforeById[stored.field.id] ?: fieldRef(stored.field, index + 1)
    }.associateBy { it.id }
    val resolved = resolve(draft)
    val after = resolved.mapIndexed { index, row -> fieldRef(row.field, index + 1) }
    val afterById = after.associateBy { it.id }
    return buildList {
        val oldName = CollectionRules.name(original.name)
        val newName = CollectionRules.name(draft.name)
        if (oldName != newName) add(TemplateChange.CollectionRenamed(oldName, newName))
        // A field added and removed in the same session has no stored identity and no net effect.
        for (stored in storedFields) {
            val id = stored.field.id
            if (id in afterById) continue
            val action = draft.removals[id]
            if (action == FieldRemoval.DELETE || !stored.archived && action == FieldRemoval.ARCHIVE) {
                add(TemplateChange.FieldRemoved(storedRefs.getValue(id), requireNotNull(action), stored.valueCount, stored.archived))
            }
        }
        for (row in resolved) {
            val field = row.field
            val ref = afterById.getValue(field.id)
            val stored = row.stored
            if (stored == null) {
                add(TemplateChange.FieldAdded(ref, field.sortable,
                    if (field.type == FieldType.RATING) field.ratingLabels.map(CollectionRules::name) else emptyList()))
                continue
            }
            // A staged archive followed by restoration of an originally active field is not a restoration on disk.
            if (stored.archived) add(TemplateChange.FieldRestored(ref, stored.valueCount))
            val old = storedRefs.getValue(field.id)
            if (old.name != ref.name) add(TemplateChange.FieldRenamed(old, ref))
            if (stored.field.sortable != field.sortable) add(TemplateChange.SortableChanged(ref, stored.field.sortable, field.sortable))
            if (field.type != FieldType.RATING) continue
            val oldOptions = ratingRefs(requireNotNull(stored.field.ratingEdit).options)
            val newOptions = ratingRefs(requireNotNull(field.ratingEdit).options)
            val oldOptionsById = oldOptions.associateBy { it.id }
            val newOptionsById = newOptions.associateBy { it.id }
            oldOptions.filter { it.id !in newOptionsById }.forEach { option ->
                add(TemplateChange.RatingRemoved(ref, option, stored.optionUsage[option.id] ?: 0))
            }
            newOptions.forEach { option ->
                val previous = oldOptionsById[option.id]
                if (previous == null) add(TemplateChange.RatingAdded(ref, option))
                else if (previous.label != option.label) add(TemplateChange.RatingRenamed(ref, previous, option))
            }
            // Insertion/deletion shifts positions, but is not itself a reorder of surviving options.
            val commonOld = oldOptions.filter { it.id in newOptionsById }
            val commonNew = newOptions.filter { it.id in oldOptionsById }
            if (commonOld.map { it.id } != commonNew.map { it.id }) add(TemplateChange.RatingOrderChanged(ref, commonOld, commonNew))
        }
        val emptied = cardsEmptiedByDeletion(draft).size
        if (emptied > 0) add(TemplateChange.CardsEmptied(emptied))
        val commonOld = before.filter { it.id in afterById }
        val commonNew = after.filter { it.id in beforeById }
        if (commonOld.map { it.id } != commonNew.map { it.id }) add(TemplateChange.FieldOrderChanged(commonOld, commonNew,
            attributedFieldMoves(commonOld.map { it.id }, commonNew.map { it.id }, moveTrace)))
        val oldPrimary = original.fields.single { it.primary }.id
        val newPrimary = resolved.single { it.field.primary }.field.id
        if (oldPrimary != newPrimary) add(TemplateChange.RoleChanged(TemplateFieldRole.PRIMARY, beforeById[oldPrimary], afterById[newPrimary]))
        if (original.secondaryId != draft.secondaryId) add(TemplateChange.RoleChanged(TemplateFieldRole.SECONDARY, beforeById[original.secondaryId], afterById[draft.secondaryId]))
    }.sortedBy { it.category.ordinal }
}
