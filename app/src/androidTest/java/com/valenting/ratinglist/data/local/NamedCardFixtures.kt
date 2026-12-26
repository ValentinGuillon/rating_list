package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.FieldValue

/** Keep historical Text-card fixtures readable; production uses only the typed-value API. */
internal suspend fun CollectionRepository.createNamedCard(collectionId: String, name: String,
    values: Map<String, FieldValue?> = emptyMap()): String {
    val primary = requireNotNull(snapshot(collectionId)).primaryField()
    return createCard(collectionId, values + (primary.id to FieldValue.Text(CollectionRules.name(name))))
}

internal suspend fun CollectionRepository.updateNamedCard(cardId: String, name: String,
    changes: Map<String, FieldValue?> = emptyMap()) {
    val current = collectionsSnapshotForCard(cardId)
    updateCard(cardId, changes + (current.primaryField().id to FieldValue.Text(CollectionRules.name(name))))
}

private suspend fun CollectionRepository.collectionsSnapshotForCard(cardId: String): CollectionSnapshot {
    // These are tiny isolated fixture databases. No production query is needed for test setup.
    return exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences()).collections.single { s -> s.cards.any { it.id == cardId } }
}
