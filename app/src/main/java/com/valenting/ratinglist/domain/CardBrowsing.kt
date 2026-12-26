package com.valenting.ratinglist.domain

import java.text.Normalizer
import java.util.Locale

private val combiningMarks = Regex("\\p{M}+")

/** Search ignores case and diacritics; names/values themselves are never changed. */
fun browseTextKey(text: String): String {
    val lower = text.lowercase(Locale.ROOT)
    // ASCII contains no combining marks and is already in NFD form.
    if (lower.all { it.code < 128 }) return lower
    return Normalizer.normalize(lower, Normalizer.Form.NFD).replace(combiningMarks, "")
}

/** Natural comparator direction for Default mode. Rating stores its highest rank at position zero. */
fun FieldType.defaultSortDescending(): Boolean = when (this) {
    FieldType.TEXT, FieldType.LONG_TEXT, FieldType.RATING, FieldType.STATUS -> false
    FieldType.NUMBER, FieldType.YEAR, FieldType.MONTH_YEAR, FieldType.YEARS,
    FieldType.YEAR_PERIOD, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS -> true
}

/** The arrow represents the displayed order, not the underlying numeric rank.
 * For Rating an ascending position index means highest-to-lowest rating. */
fun FieldType.sortOrderIsDescending(descending: Boolean): Boolean =
    if (this == FieldType.RATING) !descending else descending

/** The existing persisted comparator direction also encodes the collection's mode. */
fun FieldType.isReverseSortMode(descending: Boolean): Boolean = descending != defaultSortDescending()

fun FieldType.sortDescendingForMode(reverseMode: Boolean): Boolean = defaultSortDescending() != reverseMode

/** Preserve Default/Reverse across fields even when their natural directions differ. */
fun sortDirectionForSelection(currentType: FieldType, currentDescending: Boolean,
    selectedType: FieldType): Boolean = selectedType.sortDescendingForMode(currentType.isReverseSortMode(currentDescending))

data class BrowsableCard(val id: String, val primary: String, val value: FieldValue?,
    val primaryValue: FieldValue? = primary.takeIf { it.isNotBlank() }?.let { FieldValue.Text(it) })

/** Typed sort and optional Status filtering. Missing sort values are included last in either direction.
 * Only the chosen field is reversed, never the default primary tie-breaker. */
object CardBrowsing {
    private data class Row(val card: BrowsableCard, val primaryKey: Comparable<*>?, val sortKey: Comparable<*>?)

    private fun key(value: FieldValue?, ratingPositions: Map<String, Int>): Comparable<*>? = when (value) {
        null -> null
        is FieldValue.Text -> value.value.takeUnless { it.isBlank() }?.let(::browseTextKey)
        is FieldValue.Number -> value.value
        is FieldValue.Year -> value.value
        is FieldValue.MonthYear -> value.year * 12 + value.month
        is FieldValue.Years -> value.values.minOrNull()
        is FieldValue.Date -> value.value.orderKey
        is FieldValue.Dates -> value.values.minOrNull()?.orderKey
        is FieldValue.YearPeriod -> value.first
        is FieldValue.Period -> value.value.first.orderKey
        is FieldValue.Periods -> value.values.minOfOrNull { it.first.orderKey }
        is FieldValue.Rating -> ratingPositions[value.optionId]
        is FieldValue.Status -> when (value.value) {
            ItemStatus.CANCELED -> 0
            ItemStatus.COMPLETED -> 1
            ItemStatus.ONGOING -> 2
        }
    }

    // All non-null keys in a collection come from a single validated field type.
    @Suppress("UNCHECKED_CAST")
    private fun compare(a: Comparable<*>, b: Comparable<*>): Int = (a as Comparable<Any>).compareTo(b)

    fun filledCount(cards: List<BrowsableCard>, ratingPositions: Map<String, Int> = emptyMap()): Int =
        cards.count { key(it.value, ratingPositions) != null }

    fun ordered(cards: List<BrowsableCard>, query: String, descending: Boolean,
        ratingPositions: Map<String, Int> = emptyMap(), statusFilter: ItemStatus? = null,
        primaryType: FieldType = FieldType.TEXT): List<BrowsableCard> {
        val needle = browseTextKey(query.trim())
        val rows = cards.mapNotNull { card ->
            val primaryKey = browseTextKey(card.primary)
            val sortKey = key(card.value, ratingPositions)
            if (needle !in primaryKey ||
                (statusFilter != null && (card.value as? FieldValue.Status)?.value != statusFilter)) null
            else Row(card, key(card.primaryValue, ratingPositions), sortKey)
        }
        return rows.sortedWith { a, b ->
            val x = a.sortKey; val y = b.sortKey
            val main = when {
                x == null && y == null -> 0
                x == null -> 1
                y == null -> -1
                descending -> compare(y, x)
                else -> compare(x, y)
            }
            if (main != 0) main else {
                val xPrimary = a.primaryKey; val yPrimary = b.primaryKey
                val primary = when {
                    xPrimary == null && yPrimary == null -> 0
                    xPrimary == null -> 1
                    yPrimary == null -> -1
                    primaryType.defaultSortDescending() -> compare(yPrimary, xPrimary)
                    else -> compare(xPrimary, yPrimary)
                }
                if (primary != 0) primary else {
                    // Preserve the existing normalized original-text tie-break (including accents).
                    val original = if (primaryType == FieldType.TEXT || primaryType == FieldType.LONG_TEXT)
                        (primaryEqualityKey(a.card.primaryValue) as? String).orEmpty()
                            .compareTo((primaryEqualityKey(b.card.primaryValue) as? String).orEmpty()) else 0
                    if (original != 0) original else a.card.id.compareTo(b.card.id)
                }
            }
        }.map { it.card }
    }
}
