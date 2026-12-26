package com.valenting.ratinglist.domain

import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

// Persist enum names, never ordinals. The current development schema is authoritative.
enum class FieldType {
    TEXT, LONG_TEXT, NUMBER, YEAR, MONTH_YEAR, YEARS, YEAR_PERIOD, CHOICE, DATE, DATES, PERIOD, PERIODS, TAGS;

    companion object {
        // Historical date helpers are not selectable or valid in current profiles.
        val selectable = listOf(TEXT, LONG_TEXT, NUMBER, DATE, PERIOD, CHOICE, TAGS)
    }
}

/** Endpoints retain their independent precision. An imprecise end includes its entire month/year. */
data class PartialPeriod(val first: PartialDate, val latest: PartialDate) : Comparable<PartialPeriod> {
    init {
        require(canEnd(first, latest)) { "Period ends before it starts" }
    }
    override fun compareTo(other: PartialPeriod): Int = compareValuesBy(this, other, { it.first }, { it.latest })
    fun encode(): String = "${first.encode()}:${latest.encode()}"
    companion object {
        fun canEnd(first: PartialDate, latest: PartialDate): Boolean {
            if (!first.isCalendarEndpoint || !latest.isCalendarEndpoint) return false
            val start = java.time.LocalDate.of(requireNotNull(first.year).toInt(), first.month ?: 1, first.day ?: 1)
            val endMonth = latest.month ?: 12
            val endYear = requireNotNull(latest.year).toInt()
            val end = java.time.LocalDate.of(endYear, endMonth,
                latest.day ?: java.time.YearMonth.of(endYear, endMonth).lengthOfMonth())
            return !end.isBefore(start)
        }
        fun decode(raw: String): PartialPeriod {
            val parts = raw.split(':')
            require(parts.size == 2) { "Expected two endpoints" }
            return PartialPeriod(PartialDate.decode(parts[0]), PartialDate.decode(parts[1]))
        }
        fun encodeList(values: List<PartialPeriod>): String = values.joinToString(",") { it.encode() }
        fun decodeList(raw: String): List<PartialPeriod> {
            if (raw.isEmpty()) return emptyList()
            val values = raw.split(',').map(::decode)
            require(encodeList(values) == raw) { "Invalid periods" }
            return values
        }
    }
}

object CollectionRules {
    val defaultRatings = listOf("S", "A+", "A", "A-", "B+", "B", "B-", "C+", "C", "C-", "D+", "D", "D-", "E+", "E", "E-")

    fun newId(): String = UUID.randomUUID().toString()
    fun name(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFC).also {
        require(it.isNotBlank() && '\n' !in it && '\r' !in it) { "Invalid name" }
    }
    fun nameKey(value: String): String = Normalizer.normalize(name(value).lowercase(Locale.ROOT), Normalizer.Form.NFC)
    fun number(value: BigDecimal): String = value.stripTrailingZeros().toString()
    fun year(value: Int): Int = value.also { require(it in 1..9999) { "Invalid year" } }

    /** Canonical ISO year-month; no day or time zone is implied. */
    fun encodeMonthYear(year: Int, month: Int): String {
        require(month in 1..12) { "Invalid month" }
        return String.format(Locale.ROOT, "%04d-%02d", this.year(year), month)
    }

    /** Independent release years, not the endpoints of a period. */
    fun years(values: List<Int>): List<Int> = values.map(::year).distinct().sorted()
    fun encodeYears(values: List<Int>): String = years(values).joinToString(",")
    fun decodeYears(stored: String): List<Int> {
        if (stored.isEmpty()) return emptyList()
        val values = stored.split(',').map(String::toInt)
        require(encodeYears(values) == stored) { "Invalid stored years" }
        return values
    }
}

data class FieldDraft(
    val name: String,
    val type: FieldType,
    val sortable: Boolean = true,
    val isPrimary: Boolean = false,
    val choiceLabels: List<String> = if (type == FieldType.CHOICE) CollectionRules.defaultRatings else emptyList(),
)

sealed interface FieldValue {
    data class Text(val value: String) : FieldValue
    data class Numbers(val values: List<ExactNumber>) : FieldValue {
        constructor(value: BigDecimal) : this(listOf(ExactNumber.decimal(value)))
    }
    data class Year(val value: Int) : FieldValue
    data class MonthYear(val year: Int, val month: Int) : FieldValue
    data class Years(val values: List<Int>) : FieldValue
    data class Date(val value: PartialDate) : FieldValue
    data class Dates(val values: List<PartialDate>) : FieldValue
    data class YearPeriod(val first: Int, val latest: Int) : FieldValue
    data class Period(val value: PartialPeriod) : FieldValue
    data class Periods(val values: List<PartialPeriod>) : FieldValue
    data class Choice(val optionId: String) : FieldValue
    data class Tags(val values: List<String>) : FieldValue
}
