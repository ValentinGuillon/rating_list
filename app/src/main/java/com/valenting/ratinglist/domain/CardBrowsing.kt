package com.valenting.ratinglist.domain

import java.text.Normalizer
import java.util.Locale
import java.time.LocalDateTime
import java.math.BigInteger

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
    val primaryValue: FieldValue? = primary.takeIf { it.isNotBlank() }?.let { FieldValue.Text(it) }, val creationOrder: Long? = null)

/** Typed sort and optional Choice filtering. Missing sort values are included last in either direction.
 * Only the chosen field is reversed, never the default primary tie-breaker. */
object CardBrowsing {
    private data class Row(val card: BrowsableCard, val primaryKey: Comparable<*>?, val sortKey: Comparable<*>?)

    private fun <T : Comparable<T>> select(values: List<T>, order: EntryOrder): T? = when (order) {
        EntryOrder.FIRST -> values.firstOrNull()
        EntryOrder.LAST -> values.lastOrNull()
        EntryOrder.MINIMUM, EntryOrder.ALPHABETICAL -> values.minOrNull()
        EntryOrder.MAXIMUM -> values.maxOrNull()
    }

    private data class DurationKey(val minimum: BigInteger, val maximum: BigInteger) : Comparable<DurationKey> {
        override fun compareTo(other: DurationKey): Int = minimum.compareTo(other.minimum).takeIf { it != 0 }
            ?: maximum.compareTo(other.maximum)
    }

    private fun periodKey(values: List<PartialPeriod>, options: SortOptions, now: LocalDateTime): Comparable<*>? {
        fun <T : Comparable<T>> choose(project: (PartialPeriod) -> T?): T? = when (options.entry) {
            EntryOrder.FIRST -> values.firstOrNull()?.let(project)
            EntryOrder.LAST -> values.lastOrNull()?.let(project)
            else -> select(values.mapNotNull(project), options.entry)
        }
        return when (options.axis) {
            PeriodAxis.START -> choose { it.first }
            PeriodAxis.END -> choose { it.resolvedEnd(now) }
            PeriodAxis.DURATION -> choose { it.durationAt(now)?.let { range -> DurationKey(range.minimumSeconds, range.maximumSeconds) } }
        }
    }

    private fun key(value: FieldValue?, choicePositions: Map<String, Int>, options: SortOptions? = null,
        now: LocalDateTime = LocalDateTime.now()): Comparable<*>? = when (value) {
        null -> null
        is FieldValue.Text -> value.value.takeUnless { it.isBlank() }?.let(::browseTextKey)
        is FieldValue.Numbers -> select(value.values, options?.entry ?: EntryOrder.FIRST)
        is FieldValue.Year -> value.value
        is FieldValue.MonthYear -> value.year * 12 + value.month
        is FieldValue.Years -> value.values.minOrNull()
        is FieldValue.Date -> value.value
        is FieldValue.Dates -> select(value.values, options?.entry ?: EntryOrder.MINIMUM)
        is FieldValue.YearPeriod -> value.first
        is FieldValue.Period -> periodKey(listOf(value.value), options ?: SortOptions.initial(FieldType.PERIOD), now)
        is FieldValue.Periods -> periodKey(value.values, options ?: SortOptions.initial(FieldType.PERIOD), now)
        is FieldValue.Durations -> select(value.values.map { it.comparisonSeconds }, options?.entry ?: EntryOrder.FIRST)
        is FieldValue.Choice -> choicePositions[value.optionId]
        is FieldValue.Tags -> select(value.values.map(::browseTextKey), options?.entry ?: EntryOrder.ALPHABETICAL)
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
        requireAllTags: Boolean = false, options: SortOptions? = null,
        now: LocalDateTime = LocalDateTime.now(), added: Boolean = false): List<BrowsableCard> {
        val needle = browseTextKey(query.trim())
        val rows = cards.mapNotNull { card ->
            val primaryKey = browseTextKey(card.primary)
            val sortKey = if (added) card.creationOrder else key(card.value, choicePositions, options, now)
            if (needle !in primaryKey ||
                (choiceFilter != null && (card.value as? FieldValue.Choice)?.optionId != choiceFilter) ||
                !TagValues.matches((card.value as? FieldValue.Tags)?.values.orEmpty(), tagFilter, requireAllTags)) null
            else Row(card, key(card.primaryValue, choicePositions, now = now), sortKey)
        }
        return rows.sortedWith { a, b ->
            val x = a.sortKey; val y = b.sortKey
            val main = when {
                x == null && y == null -> if (added) 0 else (a.card.value == null).compareTo(b.card.value == null)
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
