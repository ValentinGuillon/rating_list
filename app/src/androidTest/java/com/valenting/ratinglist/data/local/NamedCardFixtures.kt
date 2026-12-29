package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.FieldValue
import kotlinx.coroutines.flow.first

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

/** Existing round-trip tests explicitly protect nonempty test data first.
 * A memory stream stands in for a successful SAF destination, without bypassing
 * the production receipt check. Dedicated tests exercise the failure paths. */
internal suspend fun CollectionRepository.replaceProfileWithTestBackup(
    profile: com.valenting.ratinglist.data.backup.ProfileBackup, imageDraftId: String? = null) {
    val receipt = if (collections.first().isEmpty()) null else {
        writeBackup(profile.preferences) { java.io.ByteArrayOutputStream() }.also {
            check(it.coversCurrent)
        }.metadata
    }
    replaceProfile(profile, imageDraftId, receipt)
}

/** A new export has its own backup ID and timestamp. Keep all content and
 * logical-head comparisons while testing the new identity separately. */
internal fun assertSameProfileContent(expected: com.valenting.ratinglist.data.backup.ProfileBackup,
    actual: com.valenting.ratinglist.data.backup.ProfileBackup) {
    org.junit.Assert.assertEquals(expected.copy(metadata = null), actual.copy(metadata = null))
    org.junit.Assert.assertEquals(expected.metadata?.head, actual.metadata?.head)
    org.junit.Assert.assertEquals(expected.metadata?.contentHash, actual.metadata?.contentHash)
}
