package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.*

fun CollectionSnapshot.activeFields(): List<FieldEntity> = fields.filterNot { it.archived }.sortedBy { it.position }

fun FieldValueEntity.rawValue(type: FieldType): String = when (type) {
    FieldType.TEXT, FieldType.LONG_TEXT, FieldType.YEARS, FieldType.MONTH_YEAR, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS, FieldType.DURATION -> textValue.orEmpty()
    FieldType.NUMBER -> NumberValues.decode(numberValue.orEmpty()).joinToString("\n") { it.toPlainString() }
    FieldType.YEAR -> firstYear?.toString().orEmpty()
    FieldType.YEAR_PERIOD -> CardValueDraft.period(firstYear, latestYear)
    FieldType.CHOICE -> choiceOptionId.orEmpty()
    FieldType.TAGS, FieldType.IMAGES -> textValue.orEmpty()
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
    val secondary = secondaryField()
    val secondaryType = secondary?.let { FieldType.valueOf(it.type) }
    val secondaryStored = secondary?.let { field -> values.filter { it.fieldId == field.id }.associateBy { it.cardId } }.orEmpty()
    val labels = choiceOptions.filter { it.fieldId == primary.id }.associate { it.id to it.label }
    return cards.map { card ->
        val value = stored[card.id]?.let { CardValueDraft.parse(type, it.rawValue(type)) }
        val raw = primaryStored[card.id]?.rawValue(primaryType).orEmpty()
        val primaryValue = if (sort.id == primary.id) value else CardValueDraft.parse(primaryType, raw)
        val search = primaryDisplay?.invoke(raw) ?: if (primaryType == FieldType.CHOICE) labels[raw].orEmpty() else if (primaryType == FieldType.TAGS) TagValues.decode(raw).joinToString(", ") else if (primaryType == FieldType.IMAGES) "" else raw
        val secondaryValue = secondaryType?.let { t -> secondaryStored[card.id]?.let { CardValueDraft.parse(t, it.rawValue(t)) } }
        BrowsableCard(card.id, search, value, primaryValue, card.addedAt, secondaryValue)
    }
}

fun CollectionSnapshot.secondaryField(): FieldEntity? = activeFields().firstOrNull { it.id == collection.secondaryFieldId && !it.isPrimary }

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
        FieldType.valueOf(primaryField().type), tagFilter, requireAllTags, secondaryType = secondaryField()?.let { FieldType.valueOf(it.type) }, imageSort = sort.type == FieldType.IMAGES.name).map { byId.getValue(it.id) }
}


/** Added is not a real field; the Primary is the quick-search target in that mode. */
fun CollectionSnapshot.sortTargetId(): String = if (collection.sortFieldId == ADDED_SORT) ADDED_SORT else sortField().id
fun CollectionSnapshot.targetType(target: String): FieldType = if (target == ADDED_SORT) FieldType.TEXT
    else FieldType.valueOf(activeFields().single { it.id == target }.type)
fun CollectionSnapshot.targetDescending(): Boolean = if (sortTargetId() == ADDED_SORT) collection.descending else sortDescending()

fun CollectionSnapshot.sanitizedSearch(criteria: Map<String, SearchCriterion>): Map<String, SearchCriterion> {
    val active = activeFields().associateBy { it.id }
    return criteria.mapNotNull { (id, criterion) ->
        val field = active[id] ?: return@mapNotNull null
        if (!criterion.accepts(FieldType.valueOf(field.type))) return@mapNotNull null
        val retained = when (criterion) {
            is SearchCriterion.Choices -> criterion.copy(ids = criterion.ids.intersect(choiceOptions.filter { it.fieldId == id }.map { it.id }.toSet()))
            is SearchCriterion.Tags -> criterion.copy(keys = criterion.keys.intersect(tagVocabulary(id).map(TagValues::key).toSet()))
            else -> criterion
        }
        if (retained.active) id to retained else null
    }.toMap()
}

fun CollectionSnapshot.savedSearch(): Map<String, SearchCriterion> {
    val token = collection.searchCriteria
    if (token != null) return sanitizedSearch(SearchCodec.decode(token))
    // Existing internal filter APIs remain isolated from the new UI. Project their
    // effective values into the same shared search state if present.
    val field = sortField()
    val choice = choiceFilter(field)
    val tags = tagFilter(field)
    return when {
        choice != null -> mapOf(field.id to SearchCriterion.Choices(setOf(choice)))
        tags.isNotEmpty() -> mapOf(field.id to SearchCriterion.Tags(tags, tagFilterRequiresAll(field)))
        else -> emptyMap()
    }
}

data class BrowsingResult(val cards: List<CardEntity>, val filledIds: Set<String>) {
    val randomCandidates: List<CardEntity> get() = cards.filter { it.id in filledIds }
}

fun CollectionSnapshot.advancedBrowse(target: String, descending: Boolean, options: SortOptions,
    criteria: Map<String, SearchCriterion>, now: java.time.LocalDateTime): BrowsingResult {
    val active = activeFields().associateBy { it.id }
    val sort = if (target == ADDED_SORT) primaryField() else active.getValue(target)
    val checked = sanitizedSearch(criteria)
    val indexed = values.associateBy { it.cardId to it.fieldId }
    val entries = browseEntries(sort)
    val filled = if (target == ADDED_SORT) cards.filter { it.addedAt != null }.map { it.id }.toSet()
        else if (options.relativeDate) entries.filter { CardBrowsing.hasRelativeDateOccurrence(it.value, options, now) }.map { it.id }.toSet()
        else entries.filter { it.value != null }.map { it.id }.toSet()
    val matching = entries.filter { entry -> checked.all { (id, criterion) ->
        val type = FieldType.valueOf(active.getValue(id).type)
        val value = indexed[entry.id to id]?.let { CardValueDraft.parse(type, it.rawValue(type)) }
        criterion.matches(value, now)
    } }
    val byId = cards.associateBy { it.id }
    val ordered = CardBrowsing.ordered(matching, "", descending, choicePositions(),
        primaryType = FieldType.valueOf(primaryField().type), options = options, now = now, added = target == ADDED_SORT, secondaryType = secondaryField()?.let { FieldType.valueOf(it.type) }, imageSort = target != ADDED_SORT && sort.type == FieldType.IMAGES.name)
    return BrowsingResult(ordered.map { byId.getValue(it.id) }, filled)
}
