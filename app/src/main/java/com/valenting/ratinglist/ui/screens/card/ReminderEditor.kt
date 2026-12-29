package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.theme.RatingListTokens
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@Composable
internal fun reminderTimeLabel(instant: Instant): String = DateDisplay.format(
    PartialDate.now(LocalDateTime.ofInstant(instant, ZoneId.systemDefault())),
    LocalResources.current.configuration.locales[0], LocalUse24HourClock.current, stringResource(R.string.date_component_day))

/** Configure one saved Date(s) occurrence from Card View. Cancel changes nothing;
 * Confirm or Remove commits through the caller's targeted repository operation. */
@Composable
internal fun ReminderEditor(date: PartialDate, existing: DateReminder?, onClose: () -> Unit,
    onConfirm: (DateReminder?) -> Unit) {
    val colors = RatingListTokens.colors
    var patternRaw by rememberSaveable(date.encode()) { mutableStateOf(ReminderSchedule.complete(date, existing?.pattern).encode()) }
    val pattern = PartialDate.decode(patternRaw)
    val repeatAllowed = date.firstComponent in DateComponent.MONTH..DateComponent.MINUTE
    var repeat by rememberSaveable { mutableStateOf(existing?.repeat == true && repeatAllowed) }
    var enabled by rememberSaveable { mutableStateOf(existing?.enabled ?: true) }
    var rearm by rememberSaveable { mutableStateOf(false) }
    val presets = listOf(0L, 3600L, 86400L, 604800L)
    var selected by rememberSaveable { mutableIntStateOf(presets.indexOf(existing?.offsetSeconds ?: 0L).let { if (it < 0) 4 else it }) }
    val units = listOf(1L, 60L, 3600L, 86400L, 604800L)
    var unit by rememberSaveable { mutableIntStateOf(0) }
    var amount by rememberSaveable { mutableStateOf((existing?.offsetSeconds ?: 0L).toString()) }
    val offset = if (selected < 4) presets[selected] else amount.toLongOrNull()?.let { n ->
        n.takeIf { it >= 0 && it <= DateReminder.MAX_OFFSET_SECONDS / units[unit] }?.times(units[unit])
    }
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    val component = choosing?.let(DateComponent::valueOf)
    val now = remember { Instant.now() }
    val zone = ZoneId.systemDefault()
    // Preserve a previously chosen one-shot target when changing only its enabled state.
    fun candidate(at: Instant): DateReminder? = offset?.let { delay ->
        if (!rearm && existing != null && pattern == existing.pattern && repeat == existing.repeat && delay == existing.offsetSeconds)
            existing.copy(enabled = enabled)
        else ReminderSchedule.configure(pattern, repeat, delay, enabled, at, zone)
    }
    val proposed = candidate(now)
    val next = proposed?.copy(enabled = true)?.let { ReminderSchedule.next(date, it, now, zone) }
    if (component != null) {
        DateComponentDialog(pattern, component, { LocalDateTime.now() }, onClose = { choosing = null }, onSelect = { value ->
            patternRaw = requireNotNull(pattern.withComponent(component, value)).encode()
            choosing = null
        })
        return
    }
    val locale = LocalResources.current.configuration.locales[0]
    val clock = LocalUse24HourClock.current
    val scroll = rememberScrollState()
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.reminder_configure)) }, text = {
        Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).scrollDirectionHints(scroll).verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(DateDisplay.format(date, locale, clock, stringResource(R.string.date_component_day)))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(enabled, { enabled = it })
                Text(stringResource(R.string.reminder_enabled))
            }
            if (repeatAllowed) SegmentedControl(stringResource(R.string.reminder_once), stringResource(R.string.reminder_repeat), repeat, { repeat = it })
            if (date.lastComponent != DateComponent.SECOND) {
                Text(stringResource(R.string.reminder_scheduling_components))
                DateComponent.entries.drop(date.lastComponent.ordinal + 1).forEach { part ->
                    RatingListButton("${stringResource(part.labelResource())}: ${part.valueLabel(requireNotNull(pattern[part]), locale, clock)}",
                        { choosing = part.name }, Modifier.fillMaxWidth().testTag("reminderComponent-${part.name}"))
                }
            }
            Text(stringResource(R.string.reminder_offset))
            val labels = listOf(R.string.reminder_at_time, R.string.reminder_hour_before, R.string.reminder_day_before,
                R.string.reminder_week_before, R.string.reminder_custom)
            labels.forEachIndexed { index, label ->
                RatingListButton(stringResource(label), { selected = index }, Modifier.fillMaxWidth().testTag("reminderOffset-$index"), primary = selected == index)
            }
            if (selected == 4) {
                CompactTextInput(amount, { amount = it }, Modifier.fillMaxWidth().testTag("reminderOffsetAmount"),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), hint = stringResource(R.string.reminder_offset_amount))
                val names = listOf(R.string.reminder_seconds, R.string.reminder_minutes, R.string.reminder_hours,
                    R.string.reminder_days, R.string.reminder_weeks)
                names.forEachIndexed { index, label ->
                    RatingListButton(stringResource(label), { unit = index }, Modifier.fillMaxWidth(), primary = unit == index)
                }
                if (offset == null) Text(stringResource(R.string.reminder_offset_invalid), color = colors.duplicate)
            }
            if (existing != null && date.year == null && !repeat && !rearm)
                RatingListButton(stringResource(R.string.reminder_rearm), { rearm = true }, Modifier.fillMaxWidth())
            Text(if (next == null) stringResource(R.string.reminder_no_future) else stringResource(R.string.reminder_next, reminderTimeLabel(next)),
                color = if (next == null) colors.duplicate else colors.text)
            if (existing != null) RatingListButton(stringResource(R.string.reminder_remove), { onConfirm(null) }, Modifier.fillMaxWidth().testTag("removeReminder"), destructive = true)
        }
    }, confirmButton = {
        RatingListDialogButton(onClick = { candidate(Instant.now())?.let(onConfirm) }, enabled = proposed != null,
            modifier = Modifier.testTag("confirmReminder")) { Text(stringResource(R.string.action_confirm)) }
    }, dismissButton = {
        RatingListDialogButton(onClose, modifier = Modifier.testTag("cancelReminder")) { Text(stringResource(R.string.action_cancel)) }
    })
}
