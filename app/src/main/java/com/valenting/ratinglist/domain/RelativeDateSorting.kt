package com.valenting.ratinglist.domain

import java.math.BigInteger
import java.time.LocalDateTime

/** Relative sorting uses local civil seconds, just like the saved partial dates.
 * Missing finer components describe an entire interval, not a stored inferred date.
 * Missing coarser components describe recurring occurrences in valid Gregorian contexts.
 */
internal object RelativeDateSorting {
    private val daySeconds = 86400.toBigInteger()
    private val twelve = 12.toBigInteger()
    private val one = BigInteger.ONE

    private data class Interval(val start: BigInteger, val last: BigInteger) {
        fun distance(now: BigInteger, future: Boolean): BigInteger? = when {
            now in start..last -> BigInteger.ZERO
            future && now < start -> start - now
            !future && now > last -> now - last
            else -> null
        }
    }

    private fun startOfDay(year: BigInteger, month: Int, day: Int): BigInteger =
        gregorianDayIndex(year, month, day) * daySeconds

    private fun splitMonth(index: BigInteger): Pair<BigInteger, Int> {
        val remainder = index.mod(twelve)
        return (index - remainder) / twelve to (remainder.toInt() + 1)
    }

    private fun width(precision: DateComponent): BigInteger = when (precision) {
        DateComponent.DAY -> daySeconds
        DateComponent.HOUR -> 3600.toBigInteger()
        DateComponent.MINUTE -> 60.toBigInteger()
        DateComponent.SECOND -> one
        else -> error("Calendar-dependent interval width")
    }

    private fun offset(date: PartialDate): BigInteger =
        ((date.hour ?: 0) * 3600 + (date.minute ?: 0) * 60 + (date.second ?: 0)).toBigInteger()

    private fun calendarInterval(date: PartialDate, year: BigInteger, month: Int): Interval? {
        val day = date.day ?: 1
        if (day > CalendarYear.daysInMonth(year, month)) return null
        val start = startOfDay(year, month, day) + offset(date)
        val end = when (date.lastComponent) {
            DateComponent.YEAR -> startOfDay(year + one, 1, 1)
            DateComponent.MONTH -> {
                val (nextYear, nextMonth) = splitMonth(year * twelve + month.toBigInteger())
                startOfDay(nextYear, nextMonth, 1)
            }
            else -> start + width(date.lastComponent)
        }
        return Interval(start, end - one)
    }

    /** Closest qualifying occurrence, measured in whole civil seconds. An ongoing
     * interval is zero in both directions. Fixed dates outside the chosen side
     * return null. Recurrences skip invalid dates rather than clamp them.
     */
    fun distance(date: PartialDate, now: LocalDateTime, future: Boolean): BigInteger? {
        val year = now.year.toBigInteger()
        val current = startOfDay(year, now.monthValue, now.dayOfMonth) + now.toLocalTime().toSecondOfDay().toBigInteger()
        val step = if (future) one else -one
        return when (date.firstComponent) {
            DateComponent.YEAR -> calendarInterval(date, requireNotNull(date.year), date.month ?: 1)
                ?.distance(current, future)
            DateComponent.MONTH -> {
                // The longest gap between Gregorian leap years is eight years.
                (0..8).firstNotNullOfOrNull { shift ->
                    calendarInterval(date, year + step * shift.toBigInteger(), requireNotNull(date.month))
                        ?.distance(current, future)
                }
            }
            DateComponent.DAY -> {
                // A day 29..31 may be absent from an adjacent month, but not two in a row.
                val monthIndex = year * twelve + (now.monthValue - 1).toBigInteger()
                (0..2).firstNotNullOfOrNull { shift ->
                    val (y, m) = splitMonth(monthIndex + step * shift.toBigInteger())
                    calendarInterval(date, y, m)?.distance(current, future)
                }
            }
            DateComponent.HOUR, DateComponent.MINUTE, DateComponent.SECOND -> {
                val cycle = when (date.firstComponent) {
                    DateComponent.HOUR -> daySeconds
                    DateComponent.MINUTE -> 3600.toBigInteger()
                    else -> 60.toBigInteger()
                }
                val cycleStart = current - current.mod(cycle)
                val first = cycleStart + offset(date)
                val lastOffset = width(date.lastComponent) - one
                Interval(first, first + lastOffset).distance(current, future)
                    ?: Interval(first + step * cycle, first + step * cycle + lastOffset).distance(current, future)
            }
        }
    }

    /** Keep the closest entry even in Reverse mode. Only card ordering reverses. */
    fun closest(values: List<PartialDate>, now: LocalDateTime, future: Boolean): BigInteger? =
        values.mapNotNull { distance(it, now, future) }.minOrNull()
}
