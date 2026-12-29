package com.valenting.ratinglist.ui.screens.card

import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.PartialDate

/** Enabled intention is not sufficient: the current device must actually have
 * a valid upcoming schedule. Drafts never become active before saving. */
internal fun DateEntryMetadata.isActiveReminder(date: PartialDate, activeActivations: Set<String>): Boolean =
    reminder?.let { it.enabled && it.matchesDate(date) } == true && activation?.let(activeActivations::contains) == true

internal enum class ReminderIndicator { ACTIVE, INACTIVE, UNSET;
    val icon: Int get() = when (this) {
        ACTIVE -> R.drawable.ic_reminder_filled
        INACTIVE -> R.drawable.ic_reminder
        // The crossed vector retains its historical resource name from R19.
        UNSET -> R.drawable.ic_reminder_inactive
    }
    val label: Int get() = when (this) {
        ACTIVE -> R.string.reminder_active_status
        INACTIVE -> R.string.reminder_inactive_status
        UNSET -> R.string.reminder_unset_status
    }
}

internal fun DateEntryMetadata?.reminderIndicator(date: PartialDate, activeActivations: Set<String>): ReminderIndicator = when {
    this?.reminder == null -> ReminderIndicator.UNSET
    isActiveReminder(date, activeActivations) -> ReminderIndicator.ACTIVE
    else -> ReminderIndicator.INACTIVE
}
