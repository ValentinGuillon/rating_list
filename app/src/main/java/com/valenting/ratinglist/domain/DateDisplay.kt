package com.valenting.ratinglist.domain

import java.text.DateFormatSymbols
import java.text.DecimalFormatSymbols
import java.math.BigInteger
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** Formats only supplied components; midnight/noon are derived from the stored 0–23 hour. */
object DateDisplay {
    fun month(month: Int, locale: Locale): String =
        Month.of(month).getDisplayName(TextStyle.FULL, locale).replaceFirstChar { it.titlecase(locale) }

    fun year(year: BigInteger, locale: Locale): String {
        val magnitude = CalendarYear.magnitude(year)
        val digits = magnitude.toString()
        val label = if (digits.length <= 4) digits else digits.reversed().chunked(3)
            .joinToString(DecimalFormatSymbols.getInstance(locale).groupingSeparator.toString()).reversed()
        return if (year.signum() > 0) label else "$label ${if (locale.language == "fr") "av. J.-C." else "BC"}"
    }

    private fun two(value: Int): String = value.toString().padStart(2, '0')
    private fun meridiem(hour: Int, locale: Locale): String = DateFormatSymbols.getInstance(locale).amPmStrings[hour / 12]
    fun hour(hour: Int, locale: Locale, use24HourClock: Boolean): String = if (use24HourClock) two(hour)
        else "${(hour % 12).let { if (it == 0) 12 else it }} ${meridiem(hour, locale)}"

    fun format(date: PartialDate, locale: Locale, use24HourClock: Boolean, dayLabel: String): String {
        val month = date.month?.let { month(it, locale) }
        val yearLabel = date.year?.let { year(it, locale) }
        val calendar = when {
            month == null -> yearLabel ?: date.day?.let { "$dayLabel $it" }.orEmpty()
            date.day == null -> listOfNotNull(month, yearLabel).joinToString(" ")
            locale.language == "fr" -> listOfNotNull(date.day.toString(), month, yearLabel).joinToString(" ")
            else -> "$month ${date.day}" + (yearLabel?.let { ", $it" } ?: "")
        }
        val hour = date.hour
        val time = if (hour != null) {
            if (date.minute == null) {
                if (use24HourClock) "${two(hour)} h" else DateDisplay.hour(hour, locale, false)
            } else {
                val h = if (use24HourClock) two(hour) else (hour % 12).let { if (it == 0) 12 else it }.toString()
                "$h:${two(date.minute)}" + (date.second?.let { ":${two(it)}" } ?: "") +
                    if (use24HourClock) "" else " ${meridiem(hour, locale)}"
            }
        } else listOfNotNull(date.minute?.let { "$it min" }, date.second?.let { "$it s" }).joinToString(" ")
        return listOf(calendar, time).filter { it.isNotBlank() }.joinToString(" — ")
    }
}
