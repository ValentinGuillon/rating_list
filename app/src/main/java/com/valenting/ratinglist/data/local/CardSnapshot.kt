package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.*
import java.math.BigDecimal

fun CollectionSnapshot.activeFields(): List<FieldEntity> = fields.filterNot { it.archived }.sortedBy { it.position }

fun FieldValueEntity.rawValue(type: FieldType): String = when (type) {
    FieldType.TEXT, FieldType.LONG_TEXT, FieldType.YEARS, FieldType.MONTH_YEAR, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS -> textValue.orEmpty()
    FieldType.NUMBER -> numberValue?.let { BigDecimal(it).toPlainString() }.orEmpty()
    FieldType.YEAR -> firstYear?.toString().orEmpty()
    FieldType.YEAR_PERIOD -> CardValueDraft.period(firstYear, latestYear)
    FieldType.RATING -> ratingOptionId.orEmpty()
    FieldType.STATUS -> statusValue.orEmpty()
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

fun CollectionSnapshot.statusFilter(sort: FieldEntity = sortField()): ItemStatus? =
    if (sort.id == collection.sortFieldId && sort.type == FieldType.STATUS.name)
        ItemStatus.entries.firstOrNull { it.name == collection.sortStatus } else null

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

fun CollectionSnapshot.sortDescending(sort: FieldEntity = sortField()): Boolean =
    if (sort.id == collection.sortFieldId) collection.descending else FieldType.valueOf(sort.type).defaultSortDescending()

/** Raw values are canonical; the UI may supply a localized, visible search representation. */
private fun CollectionSnapshot.browseEntries(sort: FieldEntity, primaryDisplay: ((String) -> String)? = null): List<BrowsableCard> {
    val primary = primaryField()
    val type = FieldType.valueOf(sort.type)
    val primaryType = FieldType.valueOf(primary.type)
    val stored = values.filter { it.fieldId == sort.id }.associateBy { it.cardId }
    val primaryStored = if (sort.id == primary.id) stored else values.filter { it.fieldId == primary.id }.associateBy { it.cardId }
    val labels = ratingOptions.filter { it.fieldId == primary.id }.associate { it.id to it.label }
    return cards.map { card ->
        val value = stored[card.id]?.let { CardValueDraft.parse(type, it.rawValue(type)) }
        val raw = primaryStored[card.id]?.rawValue(primaryType).orEmpty()
        val primaryValue = if (sort.id == primary.id) value else CardValueDraft.parse(primaryType, raw)
        val search = primaryDisplay?.invoke(raw) ?: if (primaryType == FieldType.RATING) labels[raw].orEmpty() else raw
        BrowsableCard(card.id, search, value, primaryValue)
    }
}

private fun CollectionSnapshot.ratingPositions(): Map<String, Int> = ratingOptions.associate { it.id to it.position }

fun CollectionSnapshot.sortValueCount(sort: FieldEntity): Int =
    CardBrowsing.filledCount(browseEntries(sort), ratingPositions())

fun CollectionSnapshot.browseCards(query: String, sort: FieldEntity = sortField(),
    descending: Boolean = sortDescending(sort), status: ItemStatus? = statusFilter(sort),
    primaryDisplay: ((String) -> String)? = null): List<CardEntity> {
    val byId = cards.associateBy { it.id }
    return CardBrowsing.ordered(browseEntries(sort, primaryDisplay), query, descending, ratingPositions(), status,
        FieldType.valueOf(primaryField().type)).map { byId.getValue(it.id) }
}
