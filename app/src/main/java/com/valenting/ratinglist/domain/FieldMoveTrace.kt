package com.valenting.ratinglist.domain

/** Each triple records two field IDs and the ID of the field deliberately moved past the other.
 * It is UI-only, saveable metadata, not part of the template or its dirty-state comparison.
 * The most recent crossing owns a pair; a reverted crossing never appears in the net summary.
 */
fun recordFieldMove(trace: List<String>, before: List<String>, after: List<String>, movedId: String? = null): List<String> {
    if (before == after) return trace
    val old = before.withIndex().associate { it.value to it.index }
    val new = after.withIndex().associate { it.value to it.index }
    fun crossed(a: String, b: String): Boolean = (old.getValue(a) < old.getValue(b)) != (new.getValue(a) < new.getValue(b))
    val surviving = old.keys.intersect(new.keys)
    val retained = trace.chunked(3).filter { row ->
        row.size == 3 && row[0] in surviving && row[1] in surviving && !crossed(row[0], row[1])
    }.flatten()
    if (movedId == null || movedId !in surviving) return retained
    return retained + surviving.filter { it != movedId && crossed(movedId, it) }.flatMap { other ->
        listOf(movedId, other, movedId)
    }
}

/** Highlight only attributable, still-changed relative order, never merely shifted positions.
 * Unattributed reorders (e.g. remove/restore) remain visible without guessed highlighting.
 */
fun attributedFieldMoves(before: List<String>, after: List<String>, trace: List<String>): Set<String> {
    val old = before.withIndex().associate { it.value to it.index }
    val new = after.withIndex().associate { it.value to it.index }
    val surviving = old.keys.intersect(new.keys)
    return trace.chunked(3).mapNotNull { row ->
        if (row.size != 3) return@mapNotNull null
        val (a, b, owner) = row
        owner.takeIf { a in surviving && b in surviving && (owner == a || owner == b) &&
            (old.getValue(a) < old.getValue(b)) != (new.getValue(a) < new.getValue(b)) }
    }.toSet()
}
