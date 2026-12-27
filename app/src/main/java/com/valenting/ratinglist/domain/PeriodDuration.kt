package com.valenting.ratinglist.domain

import java.math.BigInteger

private val TWELVE = 12.toBigInteger()
private val FOUR_HUNDRED = 400.toBigInteger()
private val SECONDS_PER_DAY = 86400.toBigInteger()
private val SECONDS_PER_HOUR = 3600.toBigInteger()
private val SIXTY = 60.toBigInteger()

/** Calendar decomposition for anchored periods; elapsed-unit decomposition for yearless
 * periods with day/time precision. All large quantities stay exact. */
data class DurationParts(val years: BigInteger = BigInteger.ZERO, val months: Int = 0,
    val days: BigInteger = BigInteger.ZERO, val hours: Int = 0, val minutes: Int = 0, val seconds: Int = 0) {
    val quantities: List<BigInteger> get() = listOf(years, months.toBigInteger(), days,
        hours.toBigInteger(), minutes.toBigInteger(), seconds.toBigInteger())
}

data class PeriodDurationRange(val minimum: DurationParts, val maximum: DurationParts,
    val minimumSeconds: BigInteger, val maximumSeconds: BigInteger)

/** Floor-based 400-year cycles work across astronomical year zero and arbitrary years. */
internal fun gregorianDayIndex(year: BigInteger, month: Int, day: Int): BigInteger {
    val remainder = year.mod(FOUR_HUNDRED)
    val cycles = (year - remainder) / FOUR_HUNDRED
    val r = remainder.toInt()
    val beforeYear = 365 * r + (r + 3) / 4 - (r + 99) / 100 + (r + 399) / 400
    val beforeMonth = (1 until month).sumOf { CalendarYear.daysInMonth(year, it) }
    return cycles * 146097.toBigInteger() + (beforeYear + beforeMonth + day - 1).toBigInteger()
}

private data class CivilMoment(val year: BigInteger, val month: Int, val day: Int,
    val hour: Int, val minute: Int, val second: Int) {
    fun seconds(): BigInteger = gregorianDayIndex(year, month, day) * SECONDS_PER_DAY +
        (hour * 3600 + minute * 60 + second).toBigInteger()

    fun plusMonths(months: BigInteger): CivilMoment {
        val index = year * TWELVE + (month - 1).toBigInteger() + months
        val remainder = index.mod(TWELVE)
        val newYear = (index - remainder) / TWELVE
        val newMonth = remainder.toInt() + 1
        return copy(year = newYear, month = newMonth, day = minOf(day, CalendarYear.daysInMonth(newYear, newMonth)))
    }
}

/** The context is used only for arithmetic; none of these minima are written into a date. */
private fun PartialDate.civil(contextYear: BigInteger, contextMonth: Int = 1): CivilMoment? {
    val y = year ?: contextYear
    val m = month ?: contextMonth
    val d = day ?: 1
    if (d > CalendarYear.daysInMonth(y, m)) return null
    return CivilMoment(y, m, d, hour ?: 0, minute ?: 0, second ?: 0)
}

private fun elapsedParts(seconds: BigInteger, years: BigInteger = BigInteger.ZERO, months: Int = 0): DurationParts {
    require(seconds.signum() >= 0)
    val (days, dayRemainder) = seconds.divideAndRemainder(SECONDS_PER_DAY)
    val (hours, hourRemainder) = dayRemainder.divideAndRemainder(SECONDS_PER_HOUR)
    val (minutes, secs) = hourRemainder.divideAndRemainder(SIXTY)
    return DurationParts(years, months, days, hours.toInt(), minutes.toInt(), secs.toInt())
}

private fun anchoredDuration(first: PartialDate, latest: PartialDate): PeriodDurationRange {
    val a = requireNotNull(first.civil(requireNotNull(first.year)))
    val b = requireNotNull(latest.civil(requireNotNull(latest.year)))
    val endSeconds = b.seconds()
    val elapsed = endSeconds - a.seconds()
    var months = (b.year - a.year) * TWELVE + (b.month - a.month).toBigInteger()
    // Count complete calendar units using a single clamped month addition from Start.
    if (a.plusMonths(months).seconds() > endSeconds) months -= BigInteger.ONE
    val (years, remainderMonths) = months.divideAndRemainder(TWELVE)
    val parts = elapsedParts(endSeconds - a.plusMonths(months).seconds(), years, remainderMonths.toInt())
    return PeriodDurationRange(parts, parts, elapsed, elapsed)
}

/** Exhaustive calendar *shapes*, not an arbitrary inferred date: adjacent Gregorian
 * years can be leap/common, common/common, or common/leap, represented by 2000,
 * 2001 and 2003. There cannot be consecutive leap years. These three pairs and
 * all twelve months cover every month length and adjacent-month/year combination
 * in the full 400-year cycle. Invalid inferred endpoints are excluded. */
private val referenceYears = listOf(2000, 2001, 2003).map(Int::toBigInteger)

private fun yearlessElapsed(first: PartialDate, latest: PartialDate): Sequence<BigInteger> = sequence {
    val wrap = first.compareForSort(latest, false) > 0
    when (first.firstComponent) {
        DateComponent.MONTH -> for (year in referenceYears) {
            val a = first.civil(year) ?: continue
            val b = latest.civil(if (wrap) year + BigInteger.ONE else year) ?: continue
            yield(b.seconds() - a.seconds())
        }
        DateComponent.DAY -> for (year in referenceYears) for (month in 1..12) {
            val a = first.civil(year, month) ?: continue
            val nextYear = if (wrap && month == 12) year + BigInteger.ONE else year
            val nextMonth = if (wrap) month % 12 + 1 else month
            val b = latest.civil(nextYear, nextMonth) ?: continue
            yield(b.seconds() - a.seconds())
        }
        DateComponent.HOUR, DateComponent.MINUTE, DateComponent.SECOND -> {
            fun offset(date: PartialDate) = (date.hour ?: 0) * 3600 + (date.minute ?: 0) * 60 + (date.second ?: 0)
            val cycle = when (first.firstComponent) {
                DateComponent.HOUR -> 86400
                DateComponent.MINUTE -> 3600
                else -> 60
            }
            yield((offset(latest) - offset(first) + if (wrap) cycle else 0).toBigInteger())
        }
        DateComponent.YEAR -> error("Expected a yearless period")
    }
}

internal fun compatiblePeriod(first: PartialDate, latest: PartialDate): Boolean {
    if (first.firstComponent != latest.firstComponent) return false
    return if (first.year != null) first.compareForSort(latest, false) <= 0
    else yearlessElapsed(first, latest).any()
}

internal fun periodDuration(first: PartialDate, latest: PartialDate): PeriodDurationRange? {
    if (first.firstComponent != latest.firstComponent) return null
    if (first.year != null) return if (first.compareForSort(latest, false) <= 0) anchoredDuration(first, latest) else null
    val elapsed = yearlessElapsed(first, latest).toList()
    val minimum = elapsed.minOrNull() ?: return null
    val maximum = elapsed.maxOrNull() ?: return null
    if (first.lastComponent == DateComponent.MONTH && latest.lastComponent == DateComponent.MONTH) {
        // Month-only periods express months, even when the elapsed day count varies.
        val months = (requireNotNull(latest.month) - requireNotNull(first.month) + 12) % 12
        val parts = DurationParts(months = months)
        return PeriodDurationRange(parts, parts, minimum, maximum)
    }
    return PeriodDurationRange(elapsedParts(minimum), elapsedParts(maximum), minimum, maximum)
}
