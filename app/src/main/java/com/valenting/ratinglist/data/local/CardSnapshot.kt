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
    val card = cards.firstOrNull { it.id == cardId }
    val stored = values.filter { it.cardId == cardId }.associateBy { it.fieldId }
    return activeFields().associate { field -> field.id to if (field.isPrimary) card?.name.orEmpty() else {
        val type = FieldType.valueOf(field.type)
        stored[field.id]?.rawValue(type) ?: if (cardId == null) CardValueDraft.defaultValue(type, currentYear) else ""
    } }
}

fun CollectionSnapshot.sortField(): FieldEntity = activeFields().let { active ->
    active.firstOrNull { it.id == collection.sortFieldId && it.sortable } ?: active.single { it.isPrimary }
}

fun CollectionSnapshot.statusFilter(sort: FieldEntity = sortField()): ItemStatus? =
    if (sort.id == collection.sortFieldId && sort.type == FieldType.STATUS.name)
        ItemStatus.entries.firstOrNull { it.name == collection.sortStatus } else null

private fun CollectionSnapshot.browseEntries(sort: FieldEntity): List<BrowsableCard> {
    val type = FieldType.valueOf(sort.type)
    val stored = values.filter { it.fieldId == sort.id }.associateBy { it.cardId }
    return cards.map { card ->
        val value = if (sort.isPrimary) FieldValue.Text(card.name) else
            stored[card.id]?.let { CardValueDraft.parse(type, it.rawValue(type)) }
        BrowsableCard(card.id, card.name, value)
    }
}

private fun CollectionSnapshot.ratingPositions(sort: FieldEntity): Map<String, Int> =
    ratingOptions.filter { it.fieldId == sort.id }.associate { it.id to it.position }

fun CollectionSnapshot.sortValueCount(sort: FieldEntity): Int =
    CardBrowsing.filledCount(browseEntries(sort), ratingPositions(sort))

fun CollectionSnapshot.browseCards(query: String, sort: FieldEntity = sortField(),
    descending: Boolean = collection.descending && sort.id == collection.sortFieldId,
    status: ItemStatus? = statusFilter(sort)): List<CardEntity> {
    val byId = cards.associateBy { it.id }
    return CardBrowsing.ordered(browseEntries(sort), query, descending, ratingPositions(sort), status).map { byId.getValue(it.id) }
}
