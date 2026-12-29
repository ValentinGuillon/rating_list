package com.valenting.ratinglist.domain

import java.math.BigInteger
import java.time.LocalDateTime
import java.util.Base64

/** Added is a reserved sort target, never a template field ID. */
const val ADDED_SORT = "@added"

enum class EntryOrder { FIRST, LAST, MINIMUM, MAXIMUM, ALPHABETICAL, FUTURE, PAST }
enum class PeriodAxis { START, END, DURATION }

data class SortOptions(val entry: EntryOrder, val axis: PeriodAxis = PeriodAxis.START) {
    val relativeDate: Boolean get() = entry == EntryOrder.FUTURE || entry == EntryOrder.PAST
    fun encode(): String = "${axis.name}:${entry.name}"
    companion object {
        fun initial(type: FieldType) = SortOptions(when (type) {
            FieldType.DATE, FieldType.PERIOD, FieldType.DATES, FieldType.PERIODS -> EntryOrder.MINIMUM
            FieldType.TAGS -> EntryOrder.ALPHABETICAL
            else -> EntryOrder.FIRST
        })
        fun entries(type: FieldType): List<EntryOrder> = when (type) {
            FieldType.DATE -> listOf(EntryOrder.FIRST, EntryOrder.LAST, EntryOrder.MINIMUM, EntryOrder.MAXIMUM, EntryOrder.FUTURE, EntryOrder.PAST)
            FieldType.NUMBER, FieldType.PERIOD, FieldType.DURATION -> listOf(EntryOrder.FIRST, EntryOrder.LAST, EntryOrder.MINIMUM, EntryOrder.MAXIMUM)
            FieldType.TAGS -> listOf(EntryOrder.ALPHABETICAL, EntryOrder.FIRST)
            else -> emptyList()
        }
        fun decode(type: FieldType, token: String): SortOptions {
            if (token == "DEFAULT") return initial(type)
            val parts = token.split(':')
            require(parts.size == 2)
            val value = SortOptions(EntryOrder.valueOf(parts[1]), PeriodAxis.valueOf(parts[0]))
            require(value.entry in entries(type) && (type == FieldType.PERIOD || value.axis == PeriodAxis.START))
            return value
        }
        fun token(type: FieldType, options: SortOptions): String = if (options == initial(type)) "DEFAULT" else options.encode()
    }
}

enum class PeriodRelation { INSIDE, CONTAINS, OVERLAPS, STARTS_WITHIN, ENDS_WITHIN }

/** A prefix comparison never invents missing components of the candidate. A bound
 * containing only a year includes that entire explicitly supplied year. */
private fun dateBoundCompare(date: PartialDate, bound: PartialDate): Int? {
    if (date.firstComponent != bound.firstComponent || date.lastComponent.ordinal < bound.lastComponent.ordinal) return null
    for (part in DateComponent.entries.slice(bound.firstComponent.ordinal..bound.lastComponent.ordinal)) {
        val cmp = requireNotNull(date[part]).compareTo(requireNotNull(bound[part]))
        if (cmp != 0) return cmp
    }
    return 0
}

data class DateSearch(val components: List<BigInteger?> = List(6) { null },
    val lower: PartialDate? = null, val upper: PartialDate? = null) {
    init {
        require(components.size == 6)
        components.forEachIndexed { index, value ->
            if (value != null) PartialDate.startingAt(DateComponent.entries[index], value)
        }
        val month = components[1]?.toInt(); val day = components[2]?.toInt()
        require(month == null || day == null || day <= CalendarYear.daysInMonth(components[0], month))
        if (lower != null && upper != null) {
            require(lower.firstComponent == upper.firstComponent)
            if (lower.year != null) require(lower.compareForSort(upper, false) <= 0 || dateBoundCompare(lower, upper) == 0)
        }
    }
    val active: Boolean get() = components.any { it != null } || lower != null || upper != null
    fun matches(date: PartialDate): Boolean {
        if (components.withIndex().any { (i, v) -> v != null && v != date.components[i] }) return false
        val low = lower?.let { dateBoundCompare(date, it) ?: return false }
        val high = upper?.let { dateBoundCompare(date, it) ?: return false }
        val wraps = lower != null && upper != null && lower.year == null && lower.compareForSort(upper, false) > 0 && dateBoundCompare(lower, upper) != 0
        return if (wraps) requireNotNull(low) >= 0 || requireNotNull(high) <= 0
        else (low == null || low >= 0) && (high == null || high <= 0)
    }
}

data class NumberSearch(val lower: ExactNumber? = null, val upper: ExactNumber? = null) {
    init { require(lower == null || upper == null || lower.compareMagnitude(upper) <= 0) }
    val active get() = lower != null || upper != null
    fun matches(value: ExactNumber) = (lower == null || value.compareMagnitude(lower) >= 0) && (upper == null || value.compareMagnitude(upper) <= 0)
}

data class DurationSearch(val lower: StandaloneDuration? = null, val upper: StandaloneDuration? = null,
    val exact: Boolean = false) {
    init {
        require(!exact || (lower != null && upper == null))
        require(lower == null || upper == null || lower.comparisonSeconds <= upper.comparisonSeconds)
    }
    val active get() = lower != null || upper != null
    fun matches(seconds: BigInteger) = if (exact) seconds == lower?.comparisonSeconds
        else (lower == null || seconds >= lower.comparisonSeconds) && (upper == null || seconds <= upper.comparisonSeconds)
    fun matches(period: PartialPeriod, now: LocalDateTime): Boolean {
        if (!active) return true
        if (exact) {
            val wanted = requireNotNull(lower).quantities.map { it ?: BigInteger.ZERO }
            return period.possibleDurationParts(now).any { it.quantities == wanted }
        }
        return period.possibleElapsedSeconds(now).any(::matches)
    }
}

data class PeriodSearch(val query: PartialPeriod? = null, val relation: PeriodRelation = PeriodRelation.OVERLAPS,
    val start: DateSearch = DateSearch(), val end: DateSearch = DateSearch(), val presentOnly: Boolean = false,
    val duration: DurationSearch = DurationSearch()) {
    val active get() = query != null || start.active || end.active || presentOnly || duration.active
    fun matches(period: PartialPeriod, now: LocalDateTime): Boolean {
        if (query != null && !periodMatchesRelationship(period, query, relation, now)) return false
        if (!start.matches(period.first) || (presentOnly && period.end != PeriodEnd.Present)) return false
        if (end.active && !end.matches(period.resolvedEnd(now))) return false
        return duration.matches(period, now)
    }
}

fun PartialPeriod.resolvedEnd(now: LocalDateTime): PartialDate = when (val e = end) {
    is PeriodEnd.Fixed -> e.date
    PeriodEnd.Present -> PartialDate.now(now)
}

/** Every criterion is tied to one field ID; all criteria for a period/date are
 * satisfied by the same entry. Empty criteria never become active filters. */
sealed interface SearchCriterion {
    val active: Boolean
    data class Text(val text: String) : SearchCriterion { override val active get() = text.isNotBlank() }
    data class Number(val range: NumberSearch) : SearchCriterion { override val active get() = range.active }
    data class Date(val search: DateSearch) : SearchCriterion { override val active get() = search.active }
    data class Period(val search: PeriodSearch) : SearchCriterion { override val active get() = search.active }
    data class Duration(val search: DurationSearch) : SearchCriterion { override val active get() = search.active }
    data class Choices(val ids: Set<String>) : SearchCriterion { override val active get() = ids.isNotEmpty() }
    data class Tags(val keys: Set<String>, val all: Boolean = false) : SearchCriterion { override val active get() = keys.isNotEmpty() }
    data class Images(val populated: Boolean) : SearchCriterion { override val active get() = true }
}

fun SearchCriterion.accepts(type: FieldType): Boolean = when (this) {
    is SearchCriterion.Text -> type == FieldType.TEXT || type == FieldType.LONG_TEXT
    is SearchCriterion.Number -> type == FieldType.NUMBER
    is SearchCriterion.Date -> type == FieldType.DATE
    is SearchCriterion.Period -> type == FieldType.PERIOD
    is SearchCriterion.Duration -> type == FieldType.DURATION
    is SearchCriterion.Choices -> type == FieldType.CHOICE
    is SearchCriterion.Tags -> type == FieldType.TAGS
    is SearchCriterion.Images -> type == FieldType.IMAGES
}

fun SearchCriterion.matches(value: FieldValue?, now: LocalDateTime): Boolean = !active || when (this) {
    is SearchCriterion.Text -> (value as? FieldValue.Text)?.let { browseTextKey(text.trim()) in browseTextKey(it.value) } == true
    is SearchCriterion.Number -> (value as? FieldValue.Numbers)?.values?.any(range::matches) == true
    is SearchCriterion.Date -> (value as? FieldValue.Dates)?.values?.any(search::matches) == true
    is SearchCriterion.Period -> (value as? FieldValue.Periods)?.values?.any { search.matches(it, now) } == true
    is SearchCriterion.Duration -> (value as? FieldValue.Durations)?.values?.any { search.matches(it.comparisonSeconds) } == true
    is SearchCriterion.Choices -> (value as? FieldValue.Choice)?.optionId in ids
    is SearchCriterion.Tags -> TagValues.matches((value as? FieldValue.Tags)?.values.orEmpty(), keys, all)
    is SearchCriterion.Images -> ((value as? FieldValue.Images)?.hashes?.isNotEmpty() == true) == populated
}

/** Canonical delimiter-safe persisted search token. Nested values use URL-safe
 * base64, so punctuation, newlines and locale-specific labels cannot collide. */
object SearchCodec {
    private fun pack(parts: List<String>): String = parts.joinToString(".") { Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8)) }
    private fun unpack(token: String): List<String> = token.split('.').map { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }
    private fun dateToken(s: DateSearch) = pack(s.components.map { it?.toString().orEmpty() } + listOf(s.lower?.encode().orEmpty(), s.upper?.encode().orEmpty()))
    private fun date(raw: String): DateSearch {
        val p = unpack(raw); require(p.size == 8)
        return DateSearch(p.take(6).map { it.takeIf(String::isNotEmpty)?.also { n -> require(n.length <= CalendarYear.MAX_DIGITS + 1) }?.toBigInteger() },
            p[6].takeIf(String::isNotEmpty)?.let(PartialDate::decode), p[7].takeIf(String::isNotEmpty)?.let(PartialDate::decode))
    }
    private fun durationToken(s: DurationSearch) = pack(listOf(s.lower?.encode().orEmpty(), s.upper?.encode().orEmpty(), s.exact.toString()))
    private fun duration(raw: String): DurationSearch {
        val p = unpack(raw); require(p.size == 3)
        return DurationSearch(p[0].takeIf(String::isNotEmpty)?.let(StandaloneDuration::decode), p[1].takeIf(String::isNotEmpty)?.let(StandaloneDuration::decode), p[2].toBooleanStrict())
    }
    fun encodeCriterion(c: SearchCriterion): String = pack(when (c) {
        is SearchCriterion.Text -> listOf("TEXT", c.text)
        is SearchCriterion.Number -> listOf("NUMBER", c.range.lower?.encoded.orEmpty(), c.range.upper?.encoded.orEmpty())
        is SearchCriterion.Date -> listOf("DATE", dateToken(c.search))
        is SearchCriterion.Duration -> listOf("DURATION", durationToken(c.search))
        is SearchCriterion.Choices -> listOf("CHOICE") + c.ids.sorted()
        is SearchCriterion.Tags -> listOf("TAGS", c.all.toString()) + c.keys.sorted()
        is SearchCriterion.Images -> listOf("IMAGES", c.populated.toString())
        is SearchCriterion.Period -> with(c.search) { listOf("PERIOD", query?.encode().orEmpty(), relation.name, dateToken(start), dateToken(end), presentOnly.toString(), durationToken(duration)) }
    })
    fun decodeCriterion(token: String): SearchCriterion {
        val p = unpack(token)
        val result = when (p.first()) {
            "TEXT" -> SearchCriterion.Text(p[1])
            "NUMBER" -> SearchCriterion.Number(NumberSearch(p[1].takeIf(String::isNotEmpty)?.let { NumberValues.decode(it).single() }, p[2].takeIf(String::isNotEmpty)?.let { NumberValues.decode(it).single() }))
            "DATE" -> SearchCriterion.Date(date(p[1]))
            "DURATION" -> SearchCriterion.Duration(duration(p[1]))
            "CHOICE" -> SearchCriterion.Choices(p.drop(1).toSet())
            "TAGS" -> SearchCriterion.Tags(p.drop(2).toSet(), p[1].toBooleanStrict())
            "IMAGES" -> SearchCriterion.Images(p[1].toBooleanStrict())
            "PERIOD" -> SearchCriterion.Period(PeriodSearch(p[1].takeIf(String::isNotEmpty)?.let(PartialPeriod::decode), PeriodRelation.valueOf(p[2]), date(p[3]), date(p[4]), p[5].toBooleanStrict(), duration(p[6])))
            else -> error("Unknown search criterion")
        }
        require(encodeCriterion(result) == token) { "Noncanonical search criterion" }
        return result
    }
    fun encode(criteria: Map<String, SearchCriterion>): String = pack(criteria.filterValues { it.active }.toSortedMap().flatMap { (id, criterion) -> listOf(id, encodeCriterion(criterion)) })
    fun decode(token: String): Map<String, SearchCriterion> {
        if (token.isEmpty()) return emptyMap()
        val parts = unpack(token); require(parts.size % 2 == 0)
        val result = parts.chunked(2).associate { it[0] to decodeCriterion(it[1]) }
        require(encode(result) == token) { "Noncanonical search map" }
        return result
    }
}

fun searchAfterSortChange(criteria: Map<String, SearchCriterion>, primaryId: String, oldTarget: String, newTarget: String): Map<String, SearchCriterion> =
    if (oldTarget != newTarget && criteria.filterValues { it.active }.keys == setOf(primaryId)) emptyMap() else criteria
