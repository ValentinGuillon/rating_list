package com.valenting.ratinglist.domain

/** A detail-view session is anchored to the order shown when the card was opened. */
object CardNavigation {
    fun neighbor(order: List<String>, current: String, forward: Boolean, surviving: Set<String>): String? {
        val index = order.indexOf(current)
        if (index < 0) return null
        val indices = if (forward) index + 1 until order.size else index - 1 downTo 0
        return indices.firstNotNullOfOrNull { order[it].takeIf(surviving::contains) }
    }

    fun afterDeletion(order: List<String>, current: String, surviving: Set<String>): String? =
        neighbor(order, current, false, surviving) ?: neighbor(order, current, true, surviving)
}
