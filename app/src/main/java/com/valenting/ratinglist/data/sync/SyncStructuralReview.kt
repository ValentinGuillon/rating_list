package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.CardEntity
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.ImageValues

/** Same stable card identity and complete value set for merge and review. */
internal data class SyncCardContent(val row: CardEntity, val values: List<FieldValueEntity>)

internal fun CollectionSnapshot.cardContentMap(): Map<String, SyncCardContent> {
    val byCard = values.groupBy { it.cardId }
    return cards.associate { it.id to SyncCardContent(it, byCard[it.id].orEmpty()) }
}

/** A delete/keep choice is safe only when there is exactly one distinct
 * edited version. Unchanged surviving copies are not competing edits.
 * Do not choose a whole retained branch if doing so could drop a third
 * replica's distinct edits to the same entity. */
internal fun <T> structuralDeletionAlternatives(base: T, tips: List<T>): List<Pair<Int, T>>? {
    val changes = tips.filter { it != base }.distinct()
    if (base == null || changes.size != 2 || changes.none { it == null }) return null
    return tips.mapIndexed { index, value -> index to value }
        .filter { it.second != base }.distinctBy { it.second }
}

/** Exact portable contents of the entity that would survive. For a card,
 * the snapshot contains only that card's values, with its actual template.
 * For a collection, it includes the complete archived and active content. */
internal data class SyncReviewStructure(val snapshot: CollectionSnapshot, val cardOnly: Boolean,
    val dependencyFieldId: String? = null, val dependencyOptionId: String? = null) {
    val imageHashes: Set<String> get() {
        val imageFields = snapshot.fields.filter { it.type == FieldType.IMAGES.name }.map { it.id }.toSet()
        return snapshot.values.filter { it.fieldId in imageFields }
            .flatMap { ImageValues.decode(requireNotNull(it.textValue)) }.toSet()
    }

    private val valuesByCard by lazy { snapshot.values.groupBy { it.cardId }.mapValues { (_, rows) -> rows.associateBy { it.fieldId } } }
    private val orderedFields by lazy { snapshot.fields.sortedWith(compareBy({ it.archived }, { it.position }, { it.id })) }

    fun cardValues(cardId: String): List<SyncReviewDisplay> {
        val values = valuesByCard[cardId].orEmpty()
        return orderedFields.map { snapshot.display(it, values[it.id]) }
    }
}

internal fun CollectionSnapshot.structureDisplay(card: SyncCardContent? = null): SyncReviewDisplay {
    val contents = if (card == null) this else copy(cards = listOf(card.row), values = frozen(card.values))
    return SyncReviewDisplay(collection.name, structure = SyncReviewStructure(contents, card != null))
}
