package com.valenting.ratinglist.domain

import java.math.BigInteger
import java.time.LocalDateTime
import java.time.Month
import java.util.Locale

enum class DateComponent(val range: IntRange?) {
    YEAR(null), MONTH(1..12), DAY(1..31), HOUR(0..23), MINUTE(0..59), SECOND(0..59)
}

/** Astronomical year numbering internally: 0 = 1 BC, -1 = 2 BC.
 * The user-facing magnitude is always positive, with an explicit era. */
object CalendarYear {
    // Same practical digit limit as exact Number(s), not a calendar-year bound.
    const val MAX_DIGITS = 100_000
    private val FOUR = BigInteger.valueOf(4)
    private val HUNDRED = BigInteger.valueOf(100)
    private val FOUR_HUNDRED = BigInteger.valueOf(400)
    fun magnitude(year: BigInteger): BigInteger = if (year.signum() <= 0) BigInteger.ONE - year else year
    fun fromMagnitude(magnitude: BigInteger, beforeChrist: Boolean): BigInteger {
        require(magnitude.signum() > 0 && magnitude.toString().length <= MAX_DIGITS) { "Invalid year magnitude" }
        return if (beforeChrist) BigInteger.ONE - magnitude else magnitude
    }
    fun parseMagnitude(raw: String, beforeChrist: Boolean): BigInteger? {
        if (raw.isEmpty() || raw.length > MAX_DIGITS || raw.any { it !in '0'..'9' }) return null
        val magnitude = raw.toBigIntegerOrNull()?.takeIf { it.signum() > 0 } ?: return null
        return fromMagnitude(magnitude, beforeChrist)
    }
    // Proleptic Gregorian rules, including year zero and arbitrarily large years.
    fun isLeap(year: BigInteger): Boolean = year.mod(FOUR) == BigInteger.ZERO &&
        (year.mod(HUNDRED) != BigInteger.ZERO || year.mod(FOUR_HUNDRED) == BigInteger.ZERO)
    fun daysInMonth(year: BigInteger?, month: Int): Int =
        if (month == 2 && year != null) { if (isLeap(year)) 29 else 28 } else Month.of(month).maxLength()
}

/** A nonempty contiguous span, with no inferred components or timezone. */
data class PartialDate(val year: BigInteger? = null, val month: Int? = null, val day: Int? = null,
    val hour: Int? = null, val minute: Int? = null, val second: Int? = null) : Comparable<PartialDate> {
    // Convenient construction for device dates and other calendar dates.
    constructor(year: Int?, month: Int? = null, day: Int? = null, hour: Int? = null,
        minute: Int? = null, second: Int? = null) : this(year?.toBigInteger(), month, day, hour, minute, second)

    val components: List<BigInteger?> get() = listOf(year, month?.toBigInteger(), day?.toBigInteger(),
        hour?.toBigInteger(), minute?.toBigInteger(), second?.toBigInteger())
    val firstComponent: DateComponent get() = DateComponent.entries[components.indexOfFirst { it != null }]
    val lastComponent: DateComponent get() = DateComponent.entries[components.indexOfLast { it != null }]
    // Keep the canonical compact encoding of positive 1..9999 calendar-only dates.
    private val usesCompactEncoding: Boolean get() = year != null && year >= BigInteger.ONE &&
        year <= 9999.toBigInteger() && hour == null
    init {
        require(year == null || CalendarYear.magnitude(year).toString().length <= CalendarYear.MAX_DIGITS) { "Year is too long" }
        val values = components
        val first = values.indexOfFirst { it != null }
        val last = values.indexOfLast { it != null }
        require(first >= 0 && (first..last).all { values[it] != null }) { "Date components must be contiguous" }
        DateComponent.entries.forEach { c ->
            val value = values[c.ordinal]
            val range = c.range
            require(value == null || range == null || value >= range.first.toBigInteger() &&
                value <= range.last.toBigInteger()) { "Invalid date component: $c" }
        }
        if (day != null && month != null) {
            require(day <= CalendarYear.daysInMonth(year, month)) { "Invalid day" }
        }
    }

    operator fun get(component: DateComponent): BigInteger? = components[component.ordinal]
    fun canSelect(component: DateComponent): Boolean = component.ordinal in
        (firstComponent.ordinal - 1)..(lastComponent.ordinal + 1)
    fun canClear(component: DateComponent): Boolean = component == firstComponent || component == lastComponent
    fun withComponent(component: DateComponent, value: BigInteger?): PartialDate? {
        require(if (value == null) canClear(component) else canSelect(component)) { "Would leave a gap" }
        val next = components.toMutableList().apply { set(component.ordinal, value) }
        return if (next.all { it == null }) null else fromComponents(next)
    }
    fun withComponent(component: DateComponent, value: Int): PartialDate? = withComponent(component, value.toBigInteger())
    fun allows(component: DateComponent, value: BigInteger): Boolean = runCatching { withComponent(component, value) }.isSuccess
    fun allows(component: DateComponent, value: Int): Boolean = allows(component, value.toBigInteger())

    /** Group order never reverses; only chronology within a group does. */
    fun compareForSort(other: PartialDate, descending: Boolean): Int {
        val group = firstComponent.ordinal.compareTo(other.firstComponent.ordinal)
        if (group != 0) return group
        val a = components; val b = other.components
        for (c in DateComponent.entries.drop(firstComponent.ordinal)) {
            // YEAR is never missing in its own group. All other components have finite minima.
            val x = a[c.ordinal] ?: requireNotNull(c.range).first.toBigInteger()
            val y = b[c.ordinal] ?: requireNotNull(c.range).first.toBigInteger()
            val order = x.compareTo(y)
            if (order != 0) return if (descending) -order else order
        }
        return 0
    }
    override fun compareTo(other: PartialDate): Int = compareForSort(other, false).takeIf { it != 0 }
        ?: lastComponent.ordinal.compareTo(other.lastComponent.ordinal)

    /** Existing 1..9999 calendar-only date tokens stay valid. Other spans use
     * @start/value/...; only a year may be signed. Neither comma nor colon is a token character. */
    fun encode(): String {
        if (usesCompactEncoding) {
            val y = requireNotNull(year).toInt()
            return if (month == null) y.toString() else CollectionRules.encodeMonthYear(y, month) +
                if (day == null) "" else String.format(Locale.ROOT, "-%02d", day)
        }
        return "@${firstComponent.ordinal}/" + components.filterNotNull().joinToString("/")
    }

    companion object {
        private fun fromComponents(values: List<BigInteger?>): PartialDate {
            require(values.size == DateComponent.entries.size)
            // Reject out-of-range values before narrowing to Int, including overflow/wraparound.
            fun bounded(index: Int): Int? = values[index]?.let {
                val range = requireNotNull(DateComponent.entries[index].range)
                require(it >= range.first.toBigInteger() && it <= range.last.toBigInteger()) { "Invalid date component" }
                it.toInt()
            }
            return PartialDate(values[0], bounded(1), bounded(2), bounded(3), bounded(4), bounded(5))
        }
        fun startingAt(component: DateComponent, value: BigInteger): PartialDate =
            fromComponents(List(DateComponent.entries.size) { if (it == component.ordinal) value else null })
        fun now(time: LocalDateTime = LocalDateTime.now()): PartialDate =
            PartialDate(time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute, time.second)
        fun decode(raw: String): PartialDate {
            val date = if (raw.startsWith('@')) {
                val parts = raw.drop(1).split('/')
                require(parts.size in 2..7 && parts[0].matches(Regex("[0-5]"))) { "Invalid date" }
                val start = parts[0].toInt()
                require(start + parts.size - 1 <= 6) { "Invalid precision" }
                val values = List<BigInteger?>(6) { i ->
                    parts.getOrNull(i - start + 1)?.takeIf { i >= start }?.let { token ->
                        require(if (i == 0) {
                            val digits = token.removePrefix("-")
                            digits.isNotEmpty() && digits.length <= CalendarYear.MAX_DIGITS && digits.all { it in '0'..'9' }
                        } else token.matches(Regex("[0-9]{1,2}"))) { "Invalid date component" }
                        token.toBigInteger()
                    }
                }
                fromComponents(values)
            } else {
                require(raw.matches(Regex("[0-9]{1,4}(?:-[0-9]{2}(?:-[0-9]{2})?)?"))) { "Invalid date" }
                val parts = raw.split('-').map(String::toInt)
                PartialDate(parts[0], parts.getOrNull(1), parts.getOrNull(2))
            }
            require(date.encode() == raw) { "Noncanonical date" }
            return date
        }
        fun encodeList(values: List<PartialDate>): String = values.joinToString(",") { it.encode() }
        fun decodeList(raw: String): List<PartialDate> {
            if (raw.isEmpty()) return emptyList()
            return raw.split(',').map(::decode).also { require(encodeList(it) == raw) }
        }
    }
}

/** Saved values remain selected. Only an empty Year gets a default (the
 * current or nearest legal year). All other empty pickers start unselected
 * at the top; these defaults never change the staged date by themselves.
 */
internal fun datePickerStartValue(date: PartialDate?, component: DateComponent,
    now: LocalDateTime = LocalDateTime.now()): BigInteger? {
    date?.get(component)?.let { return it }
    require(date == null || date.canSelect(component)) { "Would leave a gap" }
    if (component != DateComponent.YEAR) return null
    val today = now.year.toBigInteger()
    if (date == null || date.allows(component, today)) return today
    // The only calendar restriction on an adjacent year is February 29.
    // Eight years suffice even across a non-leap Gregorian century.
    return (1..8).asSequence().flatMap { offset ->
        val step = offset.toBigInteger()
        sequenceOf(today - step, today + step)
    }.first { date.allows(component, it) }
}

/** Advance only into an empty adjacent finer component, never an existing value. */
internal fun nextEmptyDateComponent(date: PartialDate?, selected: DateComponent,
    selectable: (DateComponent) -> Boolean = { date?.canSelect(it) == true }): DateComponent? =
    DateComponent.entries.getOrNull(selected.ordinal + 1)?.takeIf { date?.get(it) == null && selectable(it) }
