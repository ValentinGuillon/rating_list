package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.*

fun CollectionSnapshot.activeFields(): List<FieldEntity> = fields.filterNot { it.archived }.sortedBy { it.position }

fun FieldValueEntity.rawValue(type: FieldType): String = when (type) {
    FieldType.TEXT, FieldType.LONG_TEXT, FieldType.YEARS, FieldType.MONTH_YEAR, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS, FieldType.DURATION -> textValue.orEmpty()
    FieldType.NUMBER -> NumberValues.decode(numberValue.orEmpty()).joinToString("\n") { it.toPlainString() }
    FieldType.YEAR -> firstYear?.toString().orEmpty()
    FieldType.YEAR_PERIOD -> CardValueDraft.period(firstYear, latestYear)
    FieldType.CHOICE -> choiceOptionId.orEmpty()
    FieldType.TAGS -> textValue.orEmpty()
}

fun CollectionSnapshot.cardDraft(cardId: String?, currentYear: Int = java.time.Year.now().value): Map<String, String> {
    val stored = values.filter { it.cardId == cardId }.associateBy { it.fieldId }
    return activeFields().associate { field ->
        val type = FieldType.valueOf(field.type)
        field.id to (stored[field.id]?.rawValue(type) ?: if (cardId == null) CardValueDraft.defaultValue(type, currentYear) else "")
    }
}

fun CollectionSnapshot.sortField(): FieldEntity = activeFields().let { active ->
    active.firstOrNull { it.id == collection.sortFieldId && it.sortable } ?: active.single { it.isPrimary }
}

fun CollectionSnapshot.choiceFilter(sort: FieldEntity = sortField()): String? =
    if (sort.id == collection.sortFieldId && sort.type == FieldType.CHOICE.name)
        collection.sortChoiceId?.takeIf { id -> choiceOptions.any { it.fieldId == sort.id && it.id == id } } else null

/** A vocabulary is a projection of saved values, including retained archived content. */
fun CollectionSnapshot.tagVocabulary(fieldId: String): List<String> {
    if (fields.none { it.id == fieldId && it.type == FieldType.TAGS.name }) return emptyList()
    return TagValues.vocabulary(values.filter { it.fieldId == fieldId }
        .flatMap { TagValues.decode(it.textValue.orEmpty()) })
}

fun CollectionSnapshot.tagFilter(sort: FieldEntity = sortField()): Set<String> =
    if (sort.id == collection.sortFieldId && sort.type == FieldType.TAGS.name) {
        val known = tagVocabulary(sort.id).map(TagValues::key).toSet()
        TagValues.filterKeys(collection.sortTagKeys.takeIf(TagValues::isCurrentFilterToken)).intersect(known)
    } else emptySet()

fun CollectionSnapshot.tagFilterRequiresAll(sort: FieldEntity = sortField()): Boolean =
    sort.id == collection.sortFieldId && sort.type == FieldType.TAGS.name &&
        TagValues.filterRequiresAll(collection.sortTagKeys)

fun CollectionSnapshot.sortFilterToken(sort: FieldEntity = sortField()): String? =
    if (sort.type == FieldType.TAGS.name) TagValues.filterToken(tagFilter(sort), tagFilterRequiresAll(sort)) else choiceFilter(sort)

fun CollectionSnapshot.primaryField(): FieldEntity = activeFields().single { it.isPrimary }

fun CollectionSnapshot.primaryRaw(cardId: String): String {
    val primary = primaryField()
    return values.firstOrNull { it.cardId == cardId && it.fieldId == primary.id }
        ?.rawValue(FieldType.valueOf(primary.type)).orEmpty()
}

fun CollectionSnapshot.primaryDuplicateCount(cardId: String?, value: FieldValue?): Int {
    val key = primaryEqualityKey(value) ?: return 0
    val primary = primaryField()
    val type = FieldType.valueOf(primary.type)
    return values.count { it.fieldId == primary.id && it.cardId != cardId &&
        primaryEqualityKey(CardValueDraft.parse(type, it.rawValue(type))) == key }
}

/** An existing card's accepted primary identity is not a new conflict.
 * Use the same typed equality for inline feedback and save confirmation. */
fun CollectionSnapshot.newPrimaryDuplicateCount(cardId: String?, value: FieldValue?): Int {
    val key = primaryEqualityKey(value) ?: return 0
    if (cardId != null) {
        val type = FieldType.valueOf(primaryField().type)
        val original = CardValueDraft.parse(type, primaryRaw(cardId))
        if (key == primaryEqualityKey(original)) return 0
    }
    return primaryDuplicateCount(cardId, value)
}

fun CollectionSnapshot.sortDescending(sort: FieldEntity = sortField()): Boolean =
    if (sort.id == collection.sortFieldId) collection.descending else FieldType.valueOf(sort.type).defaultSortDescending()

/** Raw values are canonical; the UI may supply a localized, visible search representation. */
private fun CollectionSnapshot.browseEntries(sort: FieldEntity, primaryDisplay: ((String) -> String)? = null): List<BrowsableCard> {
    val primary = primaryField()
    val type = FieldType.valueOf(sort.type)
    val primaryType = FieldType.valueOf(primary.type)
    val stored = values.filter { it.fieldId == sort.id }.associateBy { it.cardId }
    val primaryStored = if (sort.id == primary.id) stored else values.filter { it.fieldId == primary.id }.associateBy { it.cardId }
    val labels = choiceOptions.filter { it.fieldId == primary.id }.associate { it.id to it.label }
    return cards.map { card ->
        val value = stored[card.id]?.let { CardValueDraft.parse(type, it.rawValue(type)) }
        val raw = primaryStored[card.id]?.rawValue(primaryType).orEmpty()
        val primaryValue = if (sort.id == primary.id) value else CardValueDraft.parse(primaryType, raw)
        val search = primaryDisplay?.invoke(raw) ?: if (primaryType == FieldType.CHOICE) labels[raw].orEmpty() else if (primaryType == FieldType.TAGS) TagValues.decode(raw).joinToString(", ") else raw
        BrowsableCard(card.id, search, value, primaryValue)
    }
}

private fun CollectionSnapshot.choicePositions(): Map<String, Int> = choiceOptions.associate { it.id to it.position }

fun CollectionSnapshot.sortValueCount(sort: FieldEntity): Int =
    CardBrowsing.filledCount(browseEntries(sort), choicePositions())

fun CollectionSnapshot.browseCards(query: String, sort: FieldEntity = sortField(),
    descending: Boolean = sortDescending(sort), choiceFilter: String? = choiceFilter(sort),
    tagFilter: Set<String> = tagFilter(sort),
    requireAllTags: Boolean = tagFilterRequiresAll(sort),
    primaryDisplay: ((String) -> String)? = null): List<CardEntity> {
    val byId = cards.associateBy { it.id }
    return CardBrowsing.ordered(browseEntries(sort, primaryDisplay), query, descending, choicePositions(), choiceFilter,
        FieldType.valueOf(primaryField().type), tagFilter, requireAllTags).map { byId.getValue(it.id) }
}
