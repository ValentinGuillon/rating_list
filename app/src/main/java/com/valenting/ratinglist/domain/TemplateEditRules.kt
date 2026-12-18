package com.valenting.ratinglist.domain

enum class FieldRemoval { ARCHIVE, DELETE }
data class RatingChoice(val id: String, val label: String)
/** Stable IDs for an existing scale. A scale with any referencing card is read-only. */
data class RatingScaleEdit(val options: List<RatingChoice>, val replacements: Map<String, String?> = emptyMap()) {
    fun isValid(original: List<RatingChoice>, originalUsage: Map<String, Int> = emptyMap()): Boolean {
        if (originalUsage.values.any { it > 0 }) return options == original && replacements.isEmpty()
        val ids = options.map { it.id }
        val removed = original.map { it.id }.toSet() - ids.toSet()
        return validRatingLabels(options.map { it.label }) && ids.all { it.isNotBlank() } && ids.distinct().size == ids.size &&
            replacements.keys == removed && replacements.values.all { it == null } &&
            removed.none { (originalUsage[it] ?: 0) > 0 }
    }
    fun remove(id: String, replacement: String?, originalIds: Set<String>): RatingScaleEdit {
        require(options.any { it.id == id } && options.size > 1)
        require(replacement == null || (replacement != id && options.any { it.id == replacement }))
        val next = replacements.mapValues { (_, target) -> if (target == id) replacement else target }.toMutableMap()
        if (id in originalIds) next[id] = replacement
        return copy(options = options.filterNot { it.id == id }, replacements = next)
    }
    fun canRemove(id: String, originalUsage: Map<String, Int>): Boolean =
        options.size > 1 && options.any { it.id == id } && originalUsage.values.none { it > 0 }

    fun move(id: String, offset: Int): RatingScaleEdit {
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
class TemplateEditRules(val storedFields: List<StoredTemplateField>) {
    private val byId = storedFields.associateBy { it.field.id }
    fun initial(name: String, secondary: String?) = TemplateCreationDraft(name,
        storedFields.filterNot { it.archived }.map { it.field }.sortedByDescending { it.primary }, secondary)
    fun stored(id: String) = byId[id]
    fun archiveCandidates(draft: TemplateCreationDraft): List<StoredTemplateField> = storedFields.filter {
        it.field.id !in draft.fields.map { f -> f.id } && draft.removals[it.field.id] != FieldRemoval.DELETE &&
            (it.archived || draft.removals[it.field.id] == FieldRemoval.ARCHIVE)
    }
    fun resolve(draft: TemplateCreationDraft): List<ResolvedTemplateField> {
        val candidates = archiveCandidates(draft)
        return draft.fields.map { f ->
            val original = byId[f.id]
            val match = if (original == null) candidates.firstOrNull { nameKeyOrNull(it.field.name) == nameKeyOrNull(f.name) } else null
            val saved = original ?: match
            val recovering = saved != null && (saved.archived || draft.removals[saved.field.id] == FieldRemoval.ARCHIVE)
            val effective = if (saved == null) f else f.copy(type = saved.field.type, primary = saved.field.primary,
                sortable = saved.field.primary || f.sortable, ratingLabels = saved.field.ratingLabels,
                ratingEdit = if (recovering || match != null) saved.field.ratingEdit else f.ratingEdit ?: saved.field.ratingEdit)
            ResolvedTemplateField(f.id, effective, saved, recovering)
        }
    }
    fun conflicts(draft: TemplateCreationDraft): Set<String> {
        val resolved = resolve(draft)
        val used = resolved.mapNotNull { it.stored?.field?.id }.toSet()
        val reserved = archiveCandidates(draft).filter { it.field.id !in used }.mapNotNull { nameKeyOrNull(it.field.name) }.toSet()
        return draft.duplicateFieldIds() + resolved.filter { nameKeyOrNull(it.field.name) in reserved }.map { it.draftId } +
            resolved.filter { row -> row.stored != null && resolved.count { it.stored?.field?.id == row.stored.field.id } > 1 }.map { it.draftId }
    }
    fun remove(draft: TemplateCreationDraft, id: String, action: FieldRemoval): TemplateCreationDraft {
        val f = draft.fields.firstOrNull { it.id == id } ?: return draft
        if (f.primary) return draft
        val original = byId[id]
        // A newly typed archived match is only a pending recovery. Removing that row cancels it.
        val next = draft.remove(id)
        return when {
            original == null -> next
            original.archived && action == FieldRemoval.ARCHIVE -> next.copy(removals = next.removals - id)
            else -> next.copy(removals = next.removals + (id to action))
        }
    }
    fun restore(draft: TemplateCreationDraft, id: String): TemplateCreationDraft {
        val original = archiveCandidates(draft).firstOrNull { it.field.id == id } ?: return draft
        // A same-name new row is already proposing restoration; don't duplicate it.
        if (resolve(draft).any { it.stored?.field?.id == id }) return draft
        return draft.copy(fields = draft.fields + original.field, removals = draft.removals - id)
    }
    fun deleteArchived(draft: TemplateCreationDraft, id: String): TemplateCreationDraft {
        if (archiveCandidates(draft).none { it.field.id == id }) return draft
        if (resolve(draft).any { it.stored?.field?.id == id }) return draft
        return draft.copy(removals = draft.removals + (id to FieldRemoval.DELETE))
    }
    fun isValid(draft: TemplateCreationDraft): Boolean {
        if (!draft.isValid() || conflicts(draft).isNotEmpty()) return false
        if (draft.fields.map { it.id }.distinct().size != draft.fields.size) return false
        val primary = storedFields.singleOrNull { it.field.primary } ?: return false
        if (draft.fields.firstOrNull()?.id != primary.field.id) return false
        if (draft.removals.keys.any { it !in byId || byId[it]?.field?.primary == true }) return false
        val resolved = resolve(draft)
        val kept = resolved.mapNotNull { it.stored?.field?.id }.toSet()
        if (storedFields.any { !it.archived && it.field.id !in kept && it.field.id !in draft.removals }) return false
        if (draft.removals.any { (id, action) -> action == FieldRemoval.DELETE && id in kept }) return false
        return resolved.all { row ->
            val old = row.stored?.field
            val raw = draft.fields.first { it.id == row.draftId }
            // Old field type/primary role never change; implicit recovery inherits them.
            (old == null || raw.id != old.id || (raw.type == old.type && raw.primary == old.primary)) &&
                (old == null || old.type != FieldType.RATING || row.field.ratingEdit?.isValid(requireNotNull(old.ratingEdit).options, row.stored.optionUsage) == true) &&
                (old != null || raw.ratingEdit == null)
        }
    }
}
