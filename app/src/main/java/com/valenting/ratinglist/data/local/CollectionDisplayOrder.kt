package com.valenting.ratinglist.data.local

/** The stored creationOrder key is now a user-editable display slot. Active
 * slots are unique and remain disjoint from archived slots. IDs, not names,
 * identify rows; no other column is part of the reorder operation. */
internal fun collectionOrderUpdates(active: List<CollectionEntity>, originalIds: List<String>,
    orderedIds: List<String>): Map<String, Long> {
    require(active.none { it.archived })
    require(active.map { it.id } == originalIds) { "Collection order changed during editing" }
    require(orderedIds.size == originalIds.size && orderedIds.toSet() == originalIds.toSet()) {
        "Collection order must contain every visible active collection exactly once"
    }
    val byId = active.associateBy { it.id }
    return orderedIds.mapIndexedNotNull { index, id ->
        val slot = active[index].creationOrder
        (id to slot).takeIf { byId.getValue(id).creationOrder != slot }
    }.toMap()
}
