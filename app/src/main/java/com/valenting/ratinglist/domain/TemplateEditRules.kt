package com.valenting.ratinglist.domain

enum class FieldRemoval { ARCHIVE, DELETE }
data class ChoiceOption(val id: String, val label: String)
/** Stable identities for ordered choices; removals clear only the matching value on save. */
data class ChoiceScaleEdit(val options: List<ChoiceOption>, val replacements: Map<String, String?> = emptyMap()) {
    fun isValid(original: List<ChoiceOption>, originalUsage: Map<String, Int> = emptyMap()): Boolean {
        val ids = options.map { it.id }
        val removed = original.map { it.id }.toSet() - ids.toSet()
        return validChoiceLabels(options.map { it.label }) && ids.all { it.isNotBlank() } && ids.distinct().size == ids.size &&
            replacements.keys == removed && replacements.values.all { it == null }
    }
    fun remove(id: String, replacement: String?, originalIds: Set<String>): ChoiceScaleEdit {
        require(options.any { it.id == id } && options.size > 1)
        require(replacement == null) { "Removing a choice clears its selection" }
        val next = replacements.mapValues { (_, target) -> if (target == id) replacement else target }.toMutableMap()
        if (id in originalIds) next[id] = replacement
        return copy(options = options.filterNot { it.id == id }, replacements = next)
    }
    fun canRemove(id: String, originalUsage: Map<String, Int>): Boolean =
        options.size > 1 && options.any { it.id == id }

    fun move(id: String, offset: Int): ChoiceScaleEdit {
        val from = options.indexOfFirst { it.id == id }; val to = from + offset
        if (from !in options.indices || to !in options.indices) return this
        return copy(options = options.toMutableList().apply { add(to, removeAt(from)) })
    }
    fun usage(id: String, originalUsage: Map<String, Int>): Int = (originalUsage[id] ?: 0) +
        replacements.filterValues { it == id }.keys.sumOf { originalUsage[it] ?: 0 }
}

data class StoredTemplateField(val field: CreationField, val archived: Boolean, val valueCount: Int = 0,
    val optionUsage: Map<String, Int> = emptyMap())

data class ResolvedTemplateField(val draftId: String, val field: CreationField, val stored: StoredTemplateField?, val recovering: Boolean)

/** A pure resolver used by UI and the transactional repository. Existing records are never implicitly replaced. */
class TemplateEditRules(val storedFields: List<StoredTemplateField>,
    private val valuedFieldsByCard: Map<String, Set<String>> = emptyMap(),
    private val choiceValuesByCard: Map<String, Map<String, String>> = emptyMap()) {
    fun cardsEmptiedByDeletion(draft: TemplateCreationDraft): Set<String> {
        val deleted = draft.removals.filterValues { it == FieldRemoval.DELETE }.keys
        val removedOptions = resolve(draft).mapNotNull { row ->
            val old = row.stored?.field?.choiceEdit ?: return@mapNotNull null
            val next = row.field.choiceEdit ?: return@mapNotNull null
            row.field.id to (old.options.map { it.id }.toSet() - next.options.map { it.id }.toSet())
        }.toMap()
        return valuedFieldsByCard.filter { (cardId, ids) -> ids.isNotEmpty() && ids.all { fieldId ->
            fieldId in deleted || choiceValuesByCard[cardId]?.get(fieldId)?.let { it in removedOptions[fieldId].orEmpty() } == true
        } }.keys
    }
    private val byId = storedFields.associateBy { it.field.id }
    fun initial(name: String, secondary: String?) = TemplateCreationDraft(name,
        storedFields.filterNot { it.archived }.map { it.field }.sortedByDescending { it.primary }, secondary)
    fun stored(id: String) = byId[id]
    fun archiveCandidates(draft: TemplateCreationDraft): List<StoredTemplateField> = storedFields.filter {
        it.field.id !in draft.fields.map { f -> f.id } && draft.removals[it.field.id] != FieldRemoval.DELETE &&
            (it.archived || draft.removals[it.field.id] == FieldRemoval.ARCHIVE)
    }
    fun resolve(draft: TemplateCreationDraft): List<ResolvedTemplateField> {
        return draft.fields.map { f ->
            val saved = byId[f.id]
            val recovering = saved != null && (saved.archived || draft.removals[saved.field.id] == FieldRemoval.ARCHIVE)
            val effective = if (saved == null) f else f.copy(type = saved.field.type,
                sortable = f.primary || f.sortable, choiceLabels = saved.field.choiceLabels,
                choiceEdit = f.choiceEdit ?: saved.field.choiceEdit)
            ResolvedTemplateField(f.id, effective, saved, recovering)
        }
    }
    fun matchingArchives(draft: TemplateCreationDraft, draftId: String): List<StoredTemplateField> {
        if (draftId in byId) return emptyList()
        val row = draft.fields.firstOrNull { it.id == draftId } ?: return emptyList()
        val key = nameKeyOrNull(row.name) ?: return emptyList()
        return archiveCandidates(draft).filter { nameKeyOrNull(it.field.name) == key &&
            (!row.primary || it.field.type in FieldType.selectable) }
    }

    fun restoreInto(draft: TemplateCreationDraft, draftId: String, archivedId: String): TemplateCreationDraft {
        val original = matchingArchives(draft, draftId).firstOrNull { it.field.id == archivedId } ?: return draft
        val replaced = draft.fields.single { it.id == draftId }
        if (replaced.primary && original.field.type !in FieldType.selectable) return draft
        return draft.copy(fields = draft.fields.map {
            if (it.id == draftId) original.field.copy(primary = replaced.primary,
                sortable = replaced.primary || original.field.sortable) else it
        },
            secondaryId = if (draft.secondaryId == draftId) archivedId else draft.secondaryId,
            removals = draft.removals - archivedId)
    }

    fun remove(draft: TemplateCreationDraft, id: String, action: FieldRemoval): TemplateCreationDraft {
        val f = draft.fields.firstOrNull { it.id == id } ?: return draft
        if (f.primary) return draft
        val original = byId[id]
        val next = draft.remove(id)
        return when {
            original == null -> next
            original.archived && action == FieldRemoval.ARCHIVE -> next.copy(removals = next.removals - id)
            else -> next.copy(removals = next.removals + (id to action))
        }
    }
    fun restore(draft: TemplateCreationDraft, id: String): TemplateCreationDraft {
        val original = archiveCandidates(draft).firstOrNull { it.field.id == id } ?: return draft
        if (resolve(draft).any { it.stored?.field?.id == id }) return draft
        return draft.copy(fields = draft.fields + original.field.copy(primary = false), removals = draft.removals - id)
    }
    fun deleteArchived(draft: TemplateCreationDraft, id: String): TemplateCreationDraft {
        if (archiveCandidates(draft).none { it.field.id == id }) return draft
        if (resolve(draft).any { it.stored?.field?.id == id }) return draft
        return draft.copy(removals = draft.removals + (id to FieldRemoval.DELETE))
    }
    fun isValid(draft: TemplateCreationDraft): Boolean {
        if (!draft.isValid()) return false
        if (draft.fields.map { it.id }.distinct().size != draft.fields.size) return false
        if (storedFields.count { it.field.primary && !it.archived } != 1) return false
        if (draft.removals.keys.any { it !in byId }) return false
        val resolved = resolve(draft)
        if (!draft.copy(fields = resolved.map { it.field }).isValid()) return false
        val kept = resolved.mapNotNull { it.stored?.field?.id }.toSet()
        if (storedFields.any { !it.archived && it.field.id !in kept && it.field.id !in draft.removals }) return false
        if (draft.removals.any { (id, action) -> action == FieldRemoval.DELETE && id in kept }) return false
        return resolved.all { row ->
            val old = row.stored?.field
            val raw = draft.fields.first { it.id == row.draftId }
            // Old field type never changes. The primary designation belongs to the draft.
            (old == null || raw.type == old.type) &&
                (old == null || old.type != FieldType.CHOICE || row.field.choiceEdit?.isValid(requireNotNull(old.choiceEdit).options, row.stored.optionUsage) == true) &&
                (old != null || raw.choiceEdit == null)
        }
    }
}
