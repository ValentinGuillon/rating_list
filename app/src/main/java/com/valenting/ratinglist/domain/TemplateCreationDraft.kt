package com.valenting.ratinglist.domain

/** UI-independent staged creation; nothing here writes to Room. */
data class CreationField(
    val id: String,
    val name: String,
    val type: FieldType = FieldType.TEXT,
    val sortable: Boolean = true,
    val primary: Boolean = false,
    val choiceLabels: List<String> = listOf(""),
    val choiceEdit: ChoiceScaleEdit? = null,
) {
    fun toFieldDraft() = FieldDraft(name, type, sortable, primary,
        if (type == FieldType.CHOICE) choiceLabels else emptyList())
}

data class TemplateCreationDraft(
    val name: String,
    val fields: List<CreationField>,
    val secondaryId: String? = null,
    val removals: Map<String, FieldRemoval> = emptyMap(),
) {
    companion object {
        fun initial(primaryName: String, choiceName: String) = TemplateCreationDraft(
            name = "",
            fields = listOf(
                CreationField("primary", primaryName, primary = true),
                CreationField("default-rating", choiceName, type = FieldType.CHOICE, sortable = true, choiceLabels = CollectionRules.defaultRatings),
            ),
            secondaryId = "default-rating",
        )
    }

    fun replace(field: CreationField) = copy(fields = fields.map { if (it.id == field.id) field else it })
    fun selectPrimary(id: String): TemplateCreationDraft {
        val selected = fields.firstOrNull { it.id == id } ?: return this
        if (selected.primary || selected.type !in FieldType.selectable) return this
        return copy(fields = listOf(selected.copy(primary = true, sortable = true)) +
            fields.filterNot { it.id == id }.map { it.copy(primary = false) },
            secondaryId = secondaryId?.takeUnless { it == id })
    }
    fun add() = copy(fields = fields + CreationField(CollectionRules.newId(), ""))
    fun remove(id: String): TemplateCreationDraft {
        if (fields.none { it.id == id && !it.primary }) return this
        return copy(fields = fields.filterNot { it.id == id }, secondaryId = secondaryId?.takeUnless { it == id })
    }
    fun move(id: String, offset: Int): TemplateCreationDraft {
        val from = fields.indexOfFirst { it.id == id }
        val to = from + offset
        // The primary field is fixed at index zero; neither it nor its slot can move.
        if (from !in 1 until fields.size || to !in 1 until fields.size ||
            fields[from].primary || fields[to].primary || from == to) return this
        return copy(fields = fields.toMutableList().apply { add(to, removeAt(from)) })
    }
    private fun duplicateGroups(): Map<String, List<CreationField>> = fields
        .mapNotNull { f -> nameKeyOrNull(f.name)?.let { it to f } }
        .groupBy({ it.first }, { it.second }).filterValues { it.size > 1 }

    fun duplicateFieldIds(): Set<String> = duplicateGroups().values.flatten().map { it.id }.toSet()

    /** Warn only about newly introduced conflicts, not duplicates already accepted in the stored template. */
    fun newDuplicateGroups(original: TemplateCreationDraft? = null): List<List<CreationField>> {
        val previous = original?.duplicateGroups().orEmpty()
        return duplicateGroups().filter { (key, rows) ->
            val oldIds = previous[key].orEmpty().map { it.id }.toSet()
            rows.any { it.id !in oldIds }
        }.values.toList()
    }
    fun isValid(): Boolean = nameKeyOrNull(name) != null && fields.firstOrNull()?.primary == true && fields.count { it.primary } == 1 && fields.map { it.id }.distinct().size == fields.size &&
        fields.all { it.type in FieldType.selectable && nameKeyOrNull(it.name) != null && (!it.primary || (it.type in FieldType.selectable && it.sortable)) &&
            (it.type != FieldType.CHOICE || validChoiceLabels(it.choiceEdit?.options?.map { o -> o.label } ?: it.choiceLabels)) } &&
        (secondaryId == null || fields.any { it.id == secondaryId && !it.primary })
    fun secondaryIndex(): Int? = secondaryId?.let { id -> fields.indexOfFirst { it.id == id } }

    // Flat string-only encoding, compatible with Compose's saveable Bundle. Preserves IDs and order.
    fun encode(): List<String> = buildList {
        add(name); add(secondaryId.orEmpty()); add(fields.size.toString())
        fields.forEach { f ->
            add(f.id); add(f.name); add(f.type.name); add(f.sortable.toString()); add(f.primary.toString())
            add(f.choiceLabels.size.toString()); addAll(f.choiceLabels)
        }
        add(removals.size.toString()); removals.forEach { (id, action) -> add(id); add(action.name) }
        val edits = fields.filter { it.choiceEdit != null }
        add(edits.size.toString()); edits.forEach { f ->
            add(f.id); val edit = requireNotNull(f.choiceEdit)
            add(edit.options.size.toString()); edit.options.forEach { add(it.id); add(it.label) }
            add(edit.replacements.size.toString()); edit.replacements.forEach { (id, target) -> add(id); add(target.orEmpty()) }
        }
    }
}

fun decodeCreationDraft(values: List<String>): TemplateCreationDraft {
    val tokens = values.iterator()
    val name = tokens.next(); val secondary = tokens.next().ifEmpty { null }; val count = tokens.next().toInt()
    val fields = List(count) {
        val id = tokens.next(); val label = tokens.next(); val type = FieldType.valueOf(tokens.next())
        val sortable = tokens.next().toBooleanStrict(); val primary = tokens.next().toBooleanStrict()
        val labels = List(tokens.next().toInt()) { tokens.next() }
        CreationField(id, label, type, sortable, primary, labels)
    }
    // Older in-progress drafts permitted reordering the primary field. Normalize
    // only the restored draft, not any already persisted collection.
    val removals = if (tokens.hasNext()) buildMap { repeat(tokens.next().toInt()) { put(tokens.next(), FieldRemoval.valueOf(tokens.next())) } } else emptyMap()
    val edits = if (tokens.hasNext()) buildMap { repeat(tokens.next().toInt()) {
        val id = tokens.next()
        val options = List(tokens.next().toInt()) { ChoiceOption(tokens.next(), tokens.next()) }
        val replacements = buildMap { repeat(tokens.next().toInt()) { put(tokens.next(), tokens.next().ifEmpty { null }) } }
        put(id, ChoiceScaleEdit(options, replacements))
    } } else emptyMap()
    return TemplateCreationDraft(name, fields.map { it.copy(choiceEdit = edits[it.id]) }.sortedByDescending { it.primary }, secondary, removals)
}

fun nameKeyOrNull(name: String): String? = try { CollectionRules.nameKey(name) } catch (_: IllegalArgumentException) { null }
fun validChoiceLabels(labels: List<String>): Boolean {
    val keys = labels.map { nameKeyOrNull(it) }
    return keys.isNotEmpty() && keys.none { it == null || it == "-" } && keys.distinct().size == keys.size
}
