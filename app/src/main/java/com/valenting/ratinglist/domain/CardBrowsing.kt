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

/** Natural comparator direction for Default mode. Choice stores its highest rank at position zero. */
fun FieldType.defaultSortDescending(): Boolean = when (this) {
    FieldType.TEXT, FieldType.LONG_TEXT, FieldType.CHOICE, FieldType.TAGS -> false
    FieldType.NUMBER, FieldType.YEAR, FieldType.MONTH_YEAR, FieldType.YEARS,
    FieldType.YEAR_PERIOD, FieldType.DATE, FieldType.DATES, FieldType.PERIOD, FieldType.PERIODS, FieldType.DURATION -> true
}

/** The arrow represents the displayed order, not the underlying numeric rank.
 * For Choice an ascending position index means highest-to-lowest option order. */
fun FieldType.sortOrderIsDescending(descending: Boolean): Boolean =
    if (this == FieldType.CHOICE) !descending else descending

/** The existing persisted comparator direction also encodes the collection's mode. */
fun FieldType.isReverseSortMode(descending: Boolean): Boolean = descending != defaultSortDescending()

fun FieldType.sortDescendingForMode(reverseMode: Boolean): Boolean = defaultSortDescending() != reverseMode

/** Preserve Default/Reverse across fields even when their natural directions differ. */
fun sortDirectionForSelection(currentType: FieldType, currentDescending: Boolean,
    selectedType: FieldType): Boolean = selectedType.sortDescendingForMode(currentType.isReverseSortMode(currentDescending))

data class BrowsableCard(val id: String, val primary: String, val value: FieldValue?,
    val primaryValue: FieldValue? = primary.takeIf { it.isNotBlank() }?.let { FieldValue.Text(it) })

/** Typed sort and optional Choice filtering. Missing sort values are included last in either direction.
 * Only the chosen field is reversed, never the default primary tie-breaker. */
object CardBrowsing {
    private data class Row(val card: BrowsableCard, val primaryKey: Comparable<*>?, val sortKey: Comparable<*>?)

    private fun key(value: FieldValue?, choicePositions: Map<String, Int>): Comparable<*>? = when (value) {
        null -> null
        is FieldValue.Text -> value.value.takeUnless { it.isBlank() }?.let(::browseTextKey)
        is FieldValue.Numbers -> value.values.firstOrNull()
        is FieldValue.Year -> value.value
        is FieldValue.MonthYear -> value.year * 12 + value.month
        is FieldValue.Years -> value.values.minOrNull()
        is FieldValue.Date -> value.value
        is FieldValue.Dates -> value.values.minOrNull()
        is FieldValue.YearPeriod -> value.first
        is FieldValue.Period -> value.value.first
        is FieldValue.Periods -> value.values.minOfOrNull { it.first }
        is FieldValue.Durations -> value.values.firstOrNull()?.comparisonSeconds
        is FieldValue.Choice -> choicePositions[value.optionId]
        is FieldValue.Tags -> value.values.firstOrNull()?.let(::browseTextKey)
    }

    // All non-null keys in a collection come from a single validated field type.
    @Suppress("UNCHECKED_CAST")
    private fun compare(a: Comparable<*>, b: Comparable<*>): Int = (a as Comparable<Any>).compareTo(b)

    private fun compareDirected(a: Comparable<*>, b: Comparable<*>, descending: Boolean): Int =
        if (a is PartialDate && b is PartialDate) a.compareForSort(b, descending)
        else if (descending) compare(b, a) else compare(a, b)

    fun filledCount(cards: List<BrowsableCard>, choicePositions: Map<String, Int> = emptyMap()): Int =
        cards.count { key(it.value, choicePositions) != null }

    fun ordered(cards: List<BrowsableCard>, query: String, descending: Boolean,
        choicePositions: Map<String, Int> = emptyMap(), choiceFilter: String? = null,
        primaryType: FieldType = FieldType.TEXT, tagFilter: Set<String> = emptySet(),
        requireAllTags: Boolean = false): List<BrowsableCard> {
        val needle = browseTextKey(query.trim())
        val rows = cards.mapNotNull { card ->
            val primaryKey = browseTextKey(card.primary)
            val sortKey = key(card.value, choicePositions)
            if (needle !in primaryKey ||
                (choiceFilter != null && (card.value as? FieldValue.Choice)?.optionId != choiceFilter) ||
                !TagValues.matches((card.value as? FieldValue.Tags)?.values.orEmpty(), tagFilter, requireAllTags)) null
            else Row(card, key(card.primaryValue, choicePositions), sortKey)
        }
        return rows.sortedWith { a, b ->
            val x = a.sortKey; val y = b.sortKey
            val main = when {
                x == null && y == null -> 0
                x == null -> 1
                y == null -> -1
                else -> compareDirected(x, y, descending)
            }
            if (main != 0) main else {
                val xPrimary = a.primaryKey; val yPrimary = b.primaryKey
                val primary = when {
                    xPrimary == null && yPrimary == null -> 0
                    xPrimary == null -> 1
                    yPrimary == null -> -1
                    else -> compareDirected(xPrimary, yPrimary, primaryType.defaultSortDescending())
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
