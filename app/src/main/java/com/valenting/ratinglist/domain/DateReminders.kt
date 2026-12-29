package com.valenting.ratinglist.domain

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** Only scheduling data; the saved date remains an ordinary PartialDate. A completed
 * pattern supplies finer components, never changing the underlying field value. */
data class DateReminder(val pattern: PartialDate, val repeat: Boolean, val offsetSeconds: Long,
    val enabled: Boolean, val onceAt: LocalDateTime?) {
    init {
        require(pattern.lastComponent == DateComponent.SECOND)
        require(offsetSeconds in 0..MAX_OFFSET_SECONDS)
        require(!repeat || pattern.firstComponent in DateComponent.MONTH..DateComponent.MINUTE)
        require(if (repeat) onceAt == null else onceAt != null)
        require(onceAt == null || (onceAt.nano == 0 && matches(pattern, PartialDate.now(onceAt))))
    }
    fun matchesDate(date: PartialDate): Boolean = pattern.firstComponent == date.firstComponent && matches(date, pattern)
    companion object {
        const val MAX_OFFSET_SECONDS = 316224000L // 3660 elapsed days; explicit resource/scheduling bound.
        fun matches(partial: PartialDate, other: PartialDate) = DateComponent.entries.all {
            partial[it] == null || partial[it] == other[it]
        }
    }
}

/** A stable occurrence ID, including unreminded and identical dates. Activation is
 * local only: installation UUID / fresh activation UUID. Never exported. */
data class DateEntryMetadata(val id: String = UUID.randomUUID().toString(),
    val reminder: DateReminder? = null, val activation: String? = null) {
    init {
        require(UUID.fromString(id).toString() == id)
        require(activation == null || (reminder?.enabled == true && activation.split('/').let { parts ->
            parts.size == 2 && parts.all { UUID.fromString(it).toString() == it }
        }))
    }
}

/** Canonical aligned sidecar, stored atomically with the date list. No date values
 * are encoded here except the reminder's completed scheduling pattern/one-shot target. */
object DateEntryMetadataCodec {
    fun encode(entries: List<DateEntryMetadata>): String = entries.joinToString(";") { entry ->
        val r = entry.reminder
        if (r == null) entry.id else listOf(entry.id, r.pattern.encode(), if (r.repeat) "1" else "0",
            r.offsetSeconds.toString(), if (r.enabled) "1" else "0", r.onceAt?.toString().orEmpty(), entry.activation.orEmpty()).joinToString("|")
    }
    fun decode(raw: String): List<DateEntryMetadata> {
        if (raw.isEmpty()) return emptyList()
        val entries = raw.split(';').map { token ->
            val p = token.split('|')
            when (p.size) {
                1 -> DateEntryMetadata(p[0])
                7 -> {
                    require(p[2] in listOf("0", "1") && p[4] in listOf("0", "1"))
                    DateEntryMetadata(p[0], DateReminder(PartialDate.decode(p[1]), p[2] == "1", p[3].toLong(),
                        p[4] == "1", p[5].takeIf(String::isNotEmpty)?.let(LocalDateTime::parse)), p[6].takeIf(String::isNotEmpty))
                }
                else -> error("Invalid date entry metadata")
            }
        }
        require(entries.map { it.id }.distinct().size == entries.size && encode(entries) == raw)
        return entries
    }
    fun forDates(dates: List<PartialDate>, raw: String?): List<DateEntryMetadata> =
        decode(requireNotNull(raw)).also { require(it.size == dates.size) { "Misaligned date entries" } }
    fun portable(raw: String?): String? = raw?.let { encode(decode(it).map { e -> e.copy(activation = null) }) }
}

object ReminderSchedule {
    /** Fill only missing finer components. Missing coarser components define recurrence. */
    fun complete(date: PartialDate, previous: PartialDate? = null): PartialDate {
        var result = date
        for (c in DateComponent.entries.drop(date.lastComponent.ordinal + 1)) {
            val candidate = previous?.get(c)?.takeIf { result.allows(c, it) }
                ?: requireNotNull(c.range).first.toBigInteger()
            result = requireNotNull(result.withComponent(c, candidate))
        }
        return result
    }

    /** Choose the next *notification* rather than the next event whose offset is already past.
     * Local time follows the device zone; java.time shifts gaps forward and chooses the earlier overlap. */
    fun nextEvent(pattern: PartialDate, offsetSeconds: Long, after: Instant, zone: ZoneId): LocalDateTime? = runCatching {
        require(pattern.lastComponent == DateComponent.SECOND && offsetSeconds in 0..DateReminder.MAX_OFFSET_SECONDS)
        val local = LocalDateTime.ofInstant(after.plusSeconds(offsetSeconds), zone)
        val first = pattern.firstComponent
        val candidates = when (first) {
            DateComponent.YEAR -> sequenceOf(runCatching {
                LocalDateTime.of(requireNotNull(pattern.year).intValueExact(), requireNotNull(pattern.month),
                    requireNotNull(pattern.day), requireNotNull(pattern.hour), requireNotNull(pattern.minute), requireNotNull(pattern.second))
            }.getOrNull())
            else -> {
                // At most eight years between leap days, two months between valid 31sts.
                // One previous cycle covers overlaps/gaps near the civil-time threshold.
                val limit = when (first) { DateComponent.MONTH -> 9; DateComponent.DAY -> 3; else -> 2 }
                (-1..limit).asSequence().mapNotNull { step -> runCatching {
                    val base = when (first) {
                        DateComponent.MONTH -> local.withDayOfYear(1).plusYears(step.toLong())
                        DateComponent.DAY -> local.withDayOfMonth(1).plusMonths(step.toLong())
                        DateComponent.HOUR -> local.plusDays(step.toLong())
                        DateComponent.MINUTE -> local.plusHours(step.toLong())
                        DateComponent.SECOND -> local.plusMinutes(step.toLong())
                        else -> error("Fixed year")
                    }
                    LocalDateTime.of(base.year, pattern.month ?: base.monthValue, pattern.day ?: base.dayOfMonth,
                        pattern.hour ?: base.hour, pattern.minute ?: base.minute, requireNotNull(pattern.second))
                }.getOrNull() }
            }
        }
        candidates.filterNotNull().mapNotNull { event -> trigger(event, offsetSeconds, zone)?.let { event to it } }
            .filter { it.second.isAfter(after) }.minByOrNull { it.second }?.first
    }.getOrNull()

    fun trigger(event: LocalDateTime, offsetSeconds: Long, zone: ZoneId): Instant? = runCatching {
        event.atZone(zone).toInstant().minusSeconds(offsetSeconds).also { it.toEpochMilli() }
    }.getOrNull()

    fun next(date: PartialDate, reminder: DateReminder, after: Instant, zone: ZoneId): Instant? {
        if (!reminder.enabled || !reminder.matchesDate(date)) return null
        val event = if (reminder.repeat) nextEvent(reminder.pattern, reminder.offsetSeconds, after, zone) else reminder.onceAt
        return event?.let { trigger(it, reminder.offsetSeconds, zone) }?.takeIf { it.isAfter(after) }
    }

    fun configure(pattern: PartialDate, repeat: Boolean, offset: Long, enabled: Boolean,
        now: Instant, zone: ZoneId): DateReminder? = runCatching {
        val once = if (repeat) null else nextEvent(pattern, offset, now, zone) ?: return null
        DateReminder(pattern, repeat, offset, enabled, once).takeIf {
            !repeat || nextEvent(pattern, offset, now, zone) != null
        }
    }.getOrNull()

    /** Date edits keep configuration if possible. If impossible or in the past,
     * retain the old config visibly inactive, rather than silently deleting it. */
    fun afterDateEdit(date: PartialDate, old: DateReminder, now: Instant, zone: ZoneId): DateReminder {
        if (old.matchesDate(date)) return old
        val pattern = complete(date, old.pattern)
        return configure(pattern, old.repeat && date.year == null && date.firstComponent != DateComponent.SECOND,
            old.offsetSeconds, old.enabled, now, zone) ?: old
    }
}
