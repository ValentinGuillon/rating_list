package com.valenting.ratinglist.domain

/** Adjacent moves retain stable collection IDs, even when names are identical. */
internal fun moveCollection(order: List<String>, id: String, direction: Int): List<String> {
    require(direction == -1 || direction == 1)
    val index = order.indexOf(id)
    val target = index + direction
    if (index < 0 || target !in order.indices) return order
    return order.toMutableList().apply { this[index] = this[target]; this[target] = id }
}
