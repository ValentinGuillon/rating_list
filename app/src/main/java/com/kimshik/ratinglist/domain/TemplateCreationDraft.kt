package com.kimshik.ratinglist.domain

/** UI-independent staged creation; nothing here writes to Room. */
data class CreationField(
    val id: String,
    val name: String,
    val type: FieldType = FieldType.TEXT,
    val sortable: Boolean = true,
    val primary: Boolean = false,
    val ratingLabels: List<String> = CollectionRules.defaultRatings,
) {
    fun toFieldDraft() = FieldDraft(name, type, sortable, primary,
        if (type == FieldType.RATING) ratingLabels else emptyList())
}

data class TemplateCreationDraft(
    val name: String,
    val fields: List<CreationField>,
    val secondaryId: String? = null,
) {
    companion object {
        fun initial(primaryName: String) = TemplateCreationDraft("", listOf(CreationField("primary", primaryName, primary = true)))
    }

    fun replace(field: CreationField) = copy(fields = fields.map { if (it.id == field.id) field else it })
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
    fun duplicateFieldIds(): Set<String> = fields.mapNotNull { f -> nameKeyOrNull(f.name)?.let { it to f.id } }
        .groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }.flatten().toSet()
    fun isValid(): Boolean = nameKeyOrNull(name) != null && fields.firstOrNull()?.primary == true && fields.count { it.primary } == 1 &&
        fields.all { nameKeyOrNull(it.name) != null && (!it.primary || (it.type == FieldType.TEXT && it.sortable)) &&
            (it.type != FieldType.RATING || validRatingLabels(it.ratingLabels)) } && duplicateFieldIds().isEmpty() &&
        (secondaryId == null || fields.any { it.id == secondaryId && !it.primary })
    fun secondaryIndex(): Int? = secondaryId?.let { id -> fields.indexOfFirst { it.id == id } }

    // Flat string-only encoding, compatible with Compose's saveable Bundle. Preserves IDs and order.
    fun encode(): List<String> = buildList {
        add(name); add(secondaryId.orEmpty()); add(fields.size.toString())
        fields.forEach { f ->
            add(f.id); add(f.name); add(f.type.name); add(f.sortable.toString()); add(f.primary.toString())
            add(f.ratingLabels.size.toString()); addAll(f.ratingLabels)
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
    return TemplateCreationDraft(name, fields.sortedByDescending { it.primary }, secondary)
}

fun nameKeyOrNull(name: String): String? = try { CollectionRules.nameKey(name) } catch (_: IllegalArgumentException) { null }
fun validRatingLabels(labels: List<String>): Boolean {
    val keys = labels.map { nameKeyOrNull(it) }
    return keys.isNotEmpty() && keys.none { it == null } && keys.distinct().size == keys.size
}
