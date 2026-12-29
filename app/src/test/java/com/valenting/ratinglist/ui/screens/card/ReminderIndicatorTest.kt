package com.valenting.ratinglist.ui.screens.card

import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import org.junit.Assert.*
import org.junit.Test

class ReminderIndicatorTest {
    private val date = PartialDate.decode("@3/9/0")
    private val config = DateReminder(PartialDate.decode("@3/9/0/0"), true, 0, true, null)
    private val token = "00000000-0000-0000-0000-000000000001/00000000-0000-0000-0000-000000000002"

    @Test fun onlyMatchingScheduledActivationUsesFilledBell() {
        val active = DateEntryMetadata(reminder = config, activation = token)
        assertTrue(active.isActiveReminder(date, setOf(token)))
        assertFalse(active.isActiveReminder(date, emptySet()))
        assertFalse(active.isActiveReminder(PartialDate.decode("@3/10/0"), setOf(token)))
        assertFalse(active.copy(activation = null).isActiveReminder(date, setOf(token)))
        assertFalse(DateEntryMetadata(reminder = config.copy(enabled = false)).isActiveReminder(date, setOf(token)))
        assertFalse(DateEntryMetadata().isActiveReminder(date, setOf(token)))
        assertEquals(ReminderIndicator.ACTIVE, active.reminderIndicator(date, setOf(token)))
        assertEquals(ReminderIndicator.INACTIVE, active.reminderIndicator(date, emptySet()))
        assertEquals(ReminderIndicator.INACTIVE, active.copy(activation = null).reminderIndicator(date, setOf(token)))
        assertEquals(ReminderIndicator.INACTIVE, active.reminderIndicator(PartialDate.decode("@3/10/0"), setOf(token)))
        assertEquals(ReminderIndicator.INACTIVE, DateEntryMetadata(reminder = config.copy(enabled = false)).reminderIndicator(date, setOf(token)))
        assertEquals(ReminderIndicator.UNSET, DateEntryMetadata().reminderIndicator(date, setOf(token)))
        assertEquals(ReminderIndicator.UNSET, (null as DateEntryMetadata?).reminderIndicator(date, setOf(token)))
        assertEquals(R.drawable.ic_reminder_filled, ReminderIndicator.ACTIVE.icon)
        assertEquals(R.drawable.ic_reminder, ReminderIndicator.INACTIVE.icon)
        assertEquals(R.drawable.ic_reminder_inactive, ReminderIndicator.UNSET.icon)
        assertEquals(R.string.reminder_active_status, ReminderIndicator.ACTIVE.label)
        assertEquals(R.string.reminder_inactive_status, ReminderIndicator.INACTIVE.label)
        assertEquals(R.string.reminder_unset_status, ReminderIndicator.UNSET.label)
    }
}
