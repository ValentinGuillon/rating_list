package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.RatingListSquareButton
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.theme.RatingListTokens
import java.time.LocalDateTime

/** A single staged period editor: Start/End switch the shared component rows.
 * Invalid cross-endpoint combinations stay visible until explicitly repaired. */
@Composable
internal fun PeriodEntryDialog(title: String, period: PartialPeriod?, fieldId: String, index: Int,
    clock: () -> LocalDateTime = { LocalDateTime.now() },
    autoAdvance: Boolean = true, onClose: () -> Unit,
    onConfirm: (PartialPeriod?) -> Unit) {
    var startToken by rememberSaveable(fieldId, index, period?.encode()) { mutableStateOf(period?.first?.encode().orEmpty()) }
    var endToken by rememberSaveable(fieldId, index, period?.encode()) { mutableStateOf(period?.end?.encode().orEmpty()) }
    var editingEnd by rememberSaveable(fieldId, index) { mutableStateOf(false) }
    var choosing by rememberSaveable(fieldId, index) { mutableStateOf<String?>(null) }
    val start = startToken.takeIf { it.isNotEmpty() }?.let(PartialDate::decode)
    val end = endToken.takeIf { it.isNotEmpty() }?.let(PeriodEnd::decode)
    val draft = PeriodEntryDraft(start, end)
    val current = if (editingEnd) draft.fixedEnd else start
    val component = choosing?.let(DateComponent::valueOf)
    val startScroll = rememberScrollState()
    val endScroll = rememberScrollState()
    val scroll = if (editingEnd) endScroll else startScroll
    val tagKey = "$fieldId-$index-${if (editingEnd) "end" else "start"}"
    val locale = LocalResources.current.configuration.locales[0]
    val use24HourClock = LocalUse24HourClock.current
    val dayLabel = stringResource(R.string.date_component_day)
    val presentLabel = stringResource(R.string.period_present)
    val colors = RatingListTokens.colors
    fun dateLabel(date: PartialDate?) = date?.let {
        // Bound only the compact tab summary; the shared component rows retain the full value.
        DateDisplay.format(it, locale, use24HourClock, dayLabel).let { label ->
            if (label.length > 72) label.take(69) + "…" else label
        }
    } ?: "-"
    fun applyDate(date: PartialDate?) {
        if (editingEnd) endToken = date?.encode().orEmpty() else startToken = date?.encode().orEmpty()
    }
    fun selectable(part: DateComponent) = if (editingEnd) draft.canSelectEnd(part) else current == null || current.canSelect(part)

    if (component != null) {
        key(editingEnd, component) {
            DateComponentDialog(current, component, clock, onClose = { choosing = null }, onSelect = { value ->
                val next = if (current == null) PartialDate.startingAt(component, value) else current.withComponent(component, value)
                applyDate(next)
                choosing = if (autoAdvance) {
                    val updated = if (editingEnd) draft.copy(end = next?.let { PeriodEnd.Fixed(it) }) else draft.copy(start = next)
                    nextEmptyDateComponent(next, component) {
                        if (editingEnd) updated.canSelectEnd(it) else next?.canSelect(it) == true
                    }?.name
                } else null
            })
        }
    } else {
        // One clock snapshot per overview. Confirm rechecks a dynamic endpoint at the actual tap.
        val now = clock()
        val canConfirm = draft.canConfirm(now, period)
        AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RatingListButton("${stringResource(R.string.period_start)}\n${dateLabel(start)}", { editingEnd = false },
                        Modifier.weight(1f).testTag("periodStart-$fieldId-$index"), primary = !editingEnd,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp))
                    RatingListButton("${stringResource(R.string.period_end)}\n${if (end == PeriodEnd.Present) presentLabel else dateLabel(draft.fixedEnd)}",
                        { editingEnd = true }, Modifier.weight(1f).testTag("periodEnd-$fieldId-$index"),
                        primary = editingEnd, enabled = start != null || end != null,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp))
                }
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("periodComponents-$tagKey")
                    .scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (editingEnd && end == PeriodEnd.Present) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(presentLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            val description = stringResource(R.string.action_clear_value)
                            RatingListSquareButton(onClick = { endToken = "" },
                                modifier = Modifier.testTag("periodClearPresent-$fieldId-$index")
                                    .semantics { contentDescription = description }) {
                                Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(24.dp))
                            }
                        }
                    } else {
                        DateComponentRows(current, "period", tagKey, selectable = ::selectable,
                            onChoose = { choosing = it.name }, onClear = { applyDate(current?.withComponent(it, null)) })
                    }
                }
                if (!draft.empty) {
                    val message = when {
                        start == null || end == null -> R.string.period_missing_endpoint
                        end == PeriodEnd.Present && start.year == null -> R.string.period_present_requires_year
                        end == PeriodEnd.Present && !draft.canUsePresent(now) -> R.string.period_present_future
                        draft.fixedEnd?.firstComponent != null && draft.fixedEnd?.firstComponent != start.firstComponent -> R.string.period_precision_mismatch
                        !draft.valid -> R.string.period_invalid
                        else -> null
                    }
                    if (message != null) Text(stringResource(message), color = colors.duplicate,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("periodFeedback-$fieldId-$index"))
                }
                // These actions are fixed below the component viewport and validation feedback.
                if (editingEnd) RatingListButton(presentLabel, { endToken = PeriodEnd.Present.encode() },
                    Modifier.fillMaxWidth().testTag("periodPresent-$fieldId-$index"),
                    enabled = end != PeriodEnd.Present && draft.canUsePresent(now))
                RatingListButton(stringResource(R.string.date_now), {
                    applyDate(if (editingEnd) draft.capturedEnd(clock()) else PartialDate.now(clock()))
                }, Modifier.fillMaxWidth().testTag("periodNow-$tagKey"), enabled = !editingEnd || start != null)
            }
        }, confirmButton = {
            RatingListDialogButton(onClick = { if (draft.canConfirm(clock(), period)) onConfirm(draft.toPeriod()) },
                enabled = canConfirm, modifier = Modifier.testTag("confirmPeriodEntry")) {
                Text(stringResource(R.string.action_confirm))
            }
        }, dismissButton = {
            RatingListDialogButton(onClick = onClose, modifier = Modifier.testTag("cancelPeriodEntry")) {
                Text(stringResource(R.string.action_cancel))
            }
        })
    }
}
