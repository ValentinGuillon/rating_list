package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.domain.nameKeyOrNull

/** Existing names are already accepted. Only a new normalized name can introduce a conflict.
 * Include archived matches so callers can warn without implicitly restoring anything.
 */
internal fun List<CollectionSummary>.matchingCollectionNames(
    name: String, currentId: String? = null, originalName: String? = null,
): List<CollectionSummary> {
    val key = nameKeyOrNull(name) ?: return emptyList()
    if (originalName != null && key == nameKeyOrNull(originalName)) return emptyList()
    return filter { it.id != currentId && it.nameKey == key }
}
