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
    FieldType.TEXT, FieldType.LONG_TEXT, FieldType.CHOICE, FieldType.TAGS, FieldType.IMAGES -> false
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
    val primaryValue: FieldValue? = primary.takeIf { it.isNotBlank() }?.let { FieldValue.Text(it) }, val addedAt: Long? = null,
    val secondaryValue: FieldValue? = null)

/** Typed sort and optional Choice filtering. Missing sort values are included last in either direction.
 * Only the chosen field is reversed, never the default primary tie-breaker. */
object CardBrowsing {
    private data class Row(val card: BrowsableCard, val primaryKey: Comparable<*>?, val sortKey: Comparable<*>?,
        val secondaryKey: Comparable<*>?)

    private fun <T : Comparable<T>> select(values: List<T>, order: EntryOrder): T? = when (order) {
        EntryOrder.FIRST -> values.firstOrNull()
        EntryOrder.LAST -> values.lastOrNull()
        EntryOrder.MINIMUM, EntryOrder.ALPHABETICAL -> values.minOrNull()
        EntryOrder.MAXIMUM -> values.maxOrNull()
        EntryOrder.FUTURE, EntryOrder.PAST -> error("Relative sorting is only valid for Date(s)")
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

    private fun dateKey(values: List<PartialDate>, options: SortOptions?, now: LocalDateTime): Comparable<*>? =
        if (options?.relativeDate == true) {
            // DATE's persisted Default mode is descending; negate distance so it
            // remains nearest-first without changing the shared direction mode.
            RelativeDateSorting.closest(values, now, options.entry == EntryOrder.FUTURE)?.negate()
        } else select(values, options?.entry ?: EntryOrder.MINIMUM)

    /** Relative strategies alone can make a populated Date field ineligible. */
    fun hasRelativeDateOccurrence(value: FieldValue?, options: SortOptions, now: LocalDateTime): Boolean =
        when (value) {
            is FieldValue.Date -> dateKey(listOf(value.value), options, now) != null
            is FieldValue.Dates -> dateKey(value.values, options, now) != null
            else -> false
        }

    private fun key(value: FieldValue?, choicePositions: Map<String, Int>, options: SortOptions? = null,
        now: LocalDateTime = LocalDateTime.now()): Comparable<*>? = when (value) {
        null -> null
        is FieldValue.Text -> value.value.takeUnless { it.isBlank() }?.let(::browseTextKey)
        is FieldValue.Numbers -> select(value.values, options?.entry ?: EntryOrder.FIRST)
        is FieldValue.Year -> value.value
        is FieldValue.MonthYear -> value.year * 12 + value.month
        is FieldValue.Years -> value.values.minOrNull()
        is FieldValue.Date -> dateKey(listOf(value.value), options, now)
        is FieldValue.Dates -> dateKey(value.values, options, now)
        is FieldValue.YearPeriod -> value.first
        is FieldValue.Period -> periodKey(listOf(value.value), options ?: SortOptions.initial(FieldType.PERIOD), now)
        is FieldValue.Periods -> periodKey(value.values, options ?: SortOptions.initial(FieldType.PERIOD), now)
        is FieldValue.Durations -> select(value.values.map { it.comparisonSeconds }, options?.entry ?: EntryOrder.FIRST)
        is FieldValue.Choice -> choicePositions[value.optionId]
        is FieldValue.Tags -> select(value.values.map(::browseTextKey), options?.entry ?: EntryOrder.ALPHABETICAL)
        is FieldValue.Images -> 0.takeIf { value.hashes.isNotEmpty() }
    }

    // All non-null keys in a collection come from a single validated field type.
    @Suppress("UNCHECKED_CAST")
    private fun compare(a: Comparable<*>, b: Comparable<*>): Int = (a as Comparable<Any>).compareTo(b)

    private fun compareDirected(a: Comparable<*>, b: Comparable<*>, descending: Boolean): Int =
        if (a is PartialDate && b is PartialDate) a.compareForSort(b, descending)
        else if (descending) compare(b, a) else compare(a, b)

    private fun compareNullable(a: Comparable<*>?, b: Comparable<*>?, descending: Boolean): Int = when {
        a == null && b == null -> 0
        a == null -> 1
        b == null -> -1
        else -> compareDirected(a, b, descending)
    }

    private fun naturalTie(a: Comparable<*>?, b: Comparable<*>?, left: FieldValue?, right: FieldValue?, type: FieldType, reverse: Boolean = false): Int {
        val result = compareNullable(a, b, type.sortDescendingForMode(reverse))
        if (result != 0) return result
        // Preserve the normalized original-text tie-break (including accents).
        return if (type == FieldType.TEXT || type == FieldType.LONG_TEXT)
            (primaryEqualityKey(left) as? String).orEmpty().compareTo((primaryEqualityKey(right) as? String).orEmpty()).let { if (reverse) -it else it } else 0
    }

    fun filledCount(cards: List<BrowsableCard>, choicePositions: Map<String, Int> = emptyMap()): Int =
        cards.count { key(it.value, choicePositions) != null }

    fun ordered(cards: List<BrowsableCard>, query: String, descending: Boolean,
        choicePositions: Map<String, Int> = emptyMap(), choiceFilter: String? = null,
        primaryType: FieldType = FieldType.TEXT, tagFilter: Set<String> = emptySet(),
        requireAllTags: Boolean = false, options: SortOptions? = null,
        now: LocalDateTime = LocalDateTime.now(), added: Boolean = false, secondaryType: FieldType? = null, imageSort: Boolean = false): List<BrowsableCard> {
        val needle = browseTextKey(query.trim())
        val rows = cards.mapNotNull { card ->
            val primaryKey = browseTextKey(card.primary)
            val sortKey = if (added) card.addedAt else key(card.value, choicePositions, options, now)
            if (needle !in primaryKey ||
                (choiceFilter != null && (card.value as? FieldValue.Choice)?.optionId != choiceFilter) ||
                !TagValues.matches((card.value as? FieldValue.Tags)?.values.orEmpty(), tagFilter, requireAllTags)) null
            else Row(card, key(card.primaryValue, choicePositions, now = now), sortKey,
                key(card.secondaryValue, choicePositions, now = now))
        }
        return rows.sortedWith { a, b ->
            val x = a.sortKey; val y = b.sortKey
            val main = when {
                x == null && y == null -> if (added || options?.relativeDate == true) 0 else (a.card.value == null).compareTo(b.card.value == null)
                x == null -> 1
                y == null -> -1
                else -> compareDirected(x, y, descending)
            }
            if (main != 0) main else {
                val primary = naturalTie(a.primaryKey, b.primaryKey, a.card.primaryValue, b.card.primaryValue, primaryType, reverse = imageSort && descending && primaryType != FieldType.IMAGES)
                if (primary != 0) primary else {
                    val secondary = secondaryType?.let {
                        naturalTie(a.secondaryKey, b.secondaryKey, a.card.secondaryValue, b.card.secondaryValue, it,
                            reverse = imageSort && descending && primaryType == FieldType.IMAGES && it != FieldType.IMAGES)
                    } ?: 0
                    if (secondary != 0) secondary else {
                        val addedTie = compareNullable(a.card.addedAt, b.card.addedAt, !(imageSort && descending && primaryType == FieldType.IMAGES &&
                            (secondaryType == null || secondaryType == FieldType.IMAGES)))
                        if (addedTie != 0) addedTie else a.card.id.compareTo(b.card.id)
                    }
                }
            }
        }.map { it.card }
    }
}
