package com.valenting.ratinglist.data.reminders

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.*
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

internal data class ReminderRow(val snapshot: CollectionSnapshot, val card: CardEntity, val field: FieldEntity,
    val date: PartialDate, val entry: DateEntryMetadata) {
    val config: DateReminder get() = requireNotNull(entry.reminder)
    val archived: Boolean get() = snapshot.collection.archived || this.field.archived
    fun activated(device: String) = entry.activation?.startsWith("$device/") == true
}

internal fun reminderRows(snapshots: List<CollectionSnapshot>): List<ReminderRow> = snapshots.flatMap { snapshot ->
    val cards = snapshot.cards.associateBy { it.id }
    val fields = snapshot.fields.associateBy { it.id }
    snapshot.values.flatMap values@{ value ->
        val raw = value.dateEntryMetadata ?: return@values emptyList()
        val dates = PartialDate.decodeList(requireNotNull(value.textValue))
        DateEntryMetadataCodec.forDates(dates, raw).zip(dates).mapNotNull { (entry, date) ->
            if (entry.reminder == null) null else ReminderRow(snapshot, cards.getValue(value.cardId), fields.getValue(value.fieldId), date, entry)
        }
    }
}

/** A civil occurrence key prevents repeats after clock or zone changes. */
internal data class ReminderOccurrence(val activation: String, val atMillis: Long, val event: LocalDateTime)

internal fun ReminderRow.nextOccurrence(device: String, after: Instant, zone: ZoneId,
    last: LocalDateTime?): ReminderOccurrence? {
    val r = config
    if (archived || !activated(device) || !r.enabled || !r.matchesDate(date) || (!r.repeat && last != null)) return null
    val threshold = if (last == null) after else maxOf(after, ReminderSchedule.trigger(last, r.offsetSeconds, zone) ?: after)
    val event = if (r.repeat) ReminderSchedule.nextEvent(r.pattern, r.offsetSeconds, threshold, zone) else r.onceAt
    if (event == null || (last != null && event <= last)) return null
    val trigger = ReminderSchedule.trigger(event, r.offsetSeconds, zone)?.takeIf { it.isAfter(threshold) } ?: return null
    return ReminderOccurrence(requireNotNull(entry.activation), trigger.toEpochMilli(), event)
}
