package com.valenting.ratinglist.domain

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DateRemindersTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-28T12:00:00Z")
    private fun date(raw: String) = PartialDate.decode(raw)
    private fun config(raw: String, repeat: Boolean = true, offset: Long = 0,
        at: Instant = now, zone: ZoneId = utc) = requireNotNull(ReminderSchedule.configure(date(raw), repeat, offset, true, at, zone))

    @Test fun incompleteDateIsNotModifiedBySchedulingComponents() {
        val stored = date("2030-02")
        val completed = ReminderSchedule.complete(stored)
        assertEquals("2030-02", stored.encode())
        assertEquals("@0/2030/2/1/0/0/0", completed.encode())
        assertTrue(config(completed.encode(), repeat = false).matchesDate(stored))
        assertEquals("@1/2/29/0/0/0", ReminderSchedule.complete(date("@1/2/29")).encode())
    }

    @Test fun leapDayAndDay31SkipInvalidCalendarOccurrences() {
        val leap = config("@1/2/29/9/0/0")
        assertEquals(Instant.parse("2028-02-29T09:00:00Z"), ReminderSchedule.next(date("@1/2/29"), leap, now, utc))
        val day31 = config("@2/31/9/0/0", at = Instant.parse("2027-04-01T00:00:00Z"))
        assertEquals(Instant.parse("2027-05-31T09:00:00Z"), ReminderSchedule.next(date("@2/31"), day31, Instant.parse("2027-04-01T00:00:00Z"), utc))
        val century = Instant.parse("2096-03-01T00:00:00Z")
        assertEquals(LocalDateTime.parse("2104-02-29T09:00"), ReminderSchedule.nextEvent(leap.pattern, 0, century, utc))
    }

    @Test fun offsetSkipsOccurrencesWhoseNotificationIsAlreadyPast() {
        val after = Instant.parse("2026-12-24T10:00:00Z")
        val r = config("@1/12/25/9/0/0", offset = 86400, at = after)
        assertEquals(Instant.parse("2027-12-24T09:00:00Z"), ReminderSchedule.next(date("@1/12/25"), r, after, utc))
        val once = config("@3/9/0/0", false, 3600, at = now)
        assertEquals(LocalDateTime.parse("2026-12-29T09:00"), once.onceAt)
        assertEquals(Instant.parse("2026-12-29T08:00:00Z"), ReminderSchedule.next(date("@3/9/0"), once, now, utc))
    }

    @Test fun yearlessOnceHasFixedTargetAndNeverReplaysPast() {
        val r = config("@3/13/0/0", false)
        assertEquals(LocalDateTime.parse("2026-12-28T13:00"), r.onceAt)
        assertNull(ReminderSchedule.next(date("@3/13"), r, Instant.parse("2026-12-29T00:00:00Z"), utc))
        assertNull(ReminderSchedule.next(date("@3/13"), r.copy(enabled = false), now, utc))
        assertNull(ReminderSchedule.configure(date("@0/2020/1/1/0/0/0"), false, 0, true, now, utc))
    }

    @Test fun daylightSavingGapMovesForwardAndOverlapUsesEarlierInstantOnly() {
        val paris = ZoneId.of("Europe/Paris")
        val beforeGap = Instant.parse("2027-03-27T23:00:00Z")
        val gap = config("@3/2/30/0", at = beforeGap, zone = paris)
        assertEquals(Instant.parse("2027-03-28T01:30:00Z"), ReminderSchedule.next(date("@3/2/30"), gap, beforeGap, paris))
        val beforeOverlap = Instant.parse("2027-10-30T23:00:00Z")
        val overlap = config("@3/2/30/0", at = beforeOverlap, zone = paris)
        assertEquals(Instant.parse("2027-10-31T00:30:00Z"), ReminderSchedule.next(date("@3/2/30"), overlap, beforeOverlap, paris))
        assertEquals(Instant.parse("2027-11-01T01:30:00Z"), ReminderSchedule.next(date("@3/2/30"), overlap, Instant.parse("2027-10-31T00:30:00Z"), paris))
    }

    @Test fun zoneChangesFollowCivilTimeWithoutChangingStoredDate() {
        val r = config("@0/2030/1/1/9/0/0", false)
        val d = date("2030-01-01")
        assertEquals(Instant.parse("2030-01-01T09:00:00Z"), ReminderSchedule.next(d, r, now, utc))
        assertEquals(Instant.parse("2030-01-01T08:00:00Z"), ReminderSchedule.next(d, r, now, ZoneId.of("Europe/Paris")))
        assertEquals("2030-01-01", d.encode())
    }

    @Test fun unsupportedYearsAndEveryMinuteRecurrenceDoNotDamageDates() {
        val huge = date("@0/1000000000000000000000000000000")
        assertNull(ReminderSchedule.configure(ReminderSchedule.complete(huge), false, 0, true, now, utc))
        assertEquals("@0/1000000000000000000000000000000", huge.encode())
        assertNull(ReminderSchedule.configure(date("@5/10"), true, 0, true, now, utc))
        assertNotNull(ReminderSchedule.configure(date("@5/10"), false, 0, true, now, utc))
        assertNull(ReminderSchedule.configure(date("@3/9/0/0"), true, Long.MAX_VALUE, true, now, utc))
    }

    @Test fun duplicateDateOccurrencesHaveIndependentPortableIdentities() {
        val dates = listOf(date("@3/9/0"), date("@3/9/0"))
        val a = DateEntryMetadata(reminder = config("@3/9/0/0"), activation = "${CollectionRules.newId()}/${CollectionRules.newId()}")
        val b = DateEntryMetadata(reminder = config("@3/9/0/0", offset = 3600))
        val swapped = listOf(b, a)
        val stored = DateEntryMetadataCodec.encode(swapped)
        assertEquals(swapped, DateEntryMetadataCodec.forDates(dates, stored))
        val portable = DateEntryMetadataCodec.decode(requireNotNull(DateEntryMetadataCodec.portable(stored)))
        assertEquals(listOf(b, a.copy(activation = null)), portable)
        assertEquals(primaryEqualityKey(FieldValue.Dates(dates)), primaryEqualityKey(FieldValue.Dates(dates, swapped)))
        assertTrue(runCatching { DateEntryMetadataCodec.forDates(dates, DateEntryMetadataCodec.encode(listOf(a))) }.isFailure)
        assertTrue(runCatching { DateEntryMetadataCodec.decode(DateEntryMetadataCodec.encode(listOf(a, a))) }.isFailure)
    }

    @Test fun editingDatePreservesReminderOrMarksInvalidInsteadOfDiscarding() {
        val old = config("@0/2030/3/1/9/0/0", false)
        val moved = date("2031-04-02")
        val changed = ReminderSchedule.afterDateEdit(moved, old, now, utc)
        assertTrue(changed.matchesDate(moved))
        assertEquals(LocalDateTime.parse("2031-04-02T09:00"), changed.onceAt)
        val past = date("2020-01-01")
        assertEquals(old, ReminderSchedule.afterDateEdit(past, old, now, utc))
        assertNull(ReminderSchedule.next(past, old, now, utc))
    }
}
