package com.valenting.ratinglist.domain

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Portable timestamps use ISO 8601 instants; storage uses exact epoch milliseconds. */
object AddedTimestamp {
    fun encode(millis: Long): String = Instant.ofEpochMilli(millis).toString()

    fun decode(raw: String): Long {
        val instant = Instant.parse(raw)
        require(instant.nano % 1_000_000 == 0) { "Timestamp precision exceeds milliseconds" }
        val millis = instant.toEpochMilli()
        require(Instant.ofEpochMilli(millis) == instant)
        return millis
    }

    fun display(millis: Long, locale: Locale, use24HourClock: Boolean, dayLabel: String,
        zone: ZoneId = ZoneId.systemDefault()): String {
        val local = Instant.ofEpochMilli(millis).atZone(zone)
        return DateDisplay.format(PartialDate(local.year, local.monthValue, local.dayOfMonth,
            local.hour, local.minute, local.second), locale, use24HourClock, dayLabel)
    }
}
