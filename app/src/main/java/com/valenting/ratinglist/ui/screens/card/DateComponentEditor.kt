package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import com.valenting.ratinglist.domain.DateComponent
import com.valenting.ratinglist.domain.DateDisplay
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.datePickerStartValue
import com.valenting.ratinglist.domain.nextEmptyDateComponent
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.RatingListSquareButton
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import java.math.BigInteger
import java.time.LocalDateTime
import java.util.Locale

internal fun DateComponent.labelResource(): Int = when (this) {
    DateComponent.YEAR -> R.string.type_year
    DateComponent.MONTH -> R.string.date_component_month
    DateComponent.DAY -> R.string.date_component_day
    DateComponent.HOUR -> R.string.date_component_hour
    DateComponent.MINUTE -> R.string.date_component_minute
    DateComponent.SECOND -> R.string.date_component_second
}

internal fun DateComponent.valueLabel(value: BigInteger, locale: Locale, use24HourClock: Boolean): String = when (this) {
    DateComponent.YEAR -> DateDisplay.year(value, locale)
    DateComponent.MONTH -> DateDisplay.month(value.toInt(), locale)
    DateComponent.HOUR -> DateDisplay.hour(value.toInt(), locale, use24HourClock)
    DateComponent.MINUTE, DateComponent.SECOND -> value.toString().padStart(2, '0')
    else -> value.toString()
}

/** A compact card entry opens this staged editor. A component picker replaces
 * the overview temporarily, rather than stacking dialogs; Back/Cancel there
 * returns to the overview. Selecting a value advances to the next finer
 * empty component when available in card editing. Search bounds return directly
 * to the overview. Only the overview's Confirm updates the enclosing draft. */
@Composable
internal fun DateEntryDialog(title: String, date: PartialDate?, fieldId: String, index: Int,
    clock: () -> LocalDateTime = { LocalDateTime.now() },
    autoAdvance: Boolean = true, onClose: () -> Unit, onConfirm: (PartialDate?) -> Unit) {
    var pending by rememberSaveable(fieldId, index, date?.encode()) { mutableStateOf(date?.encode().orEmpty()) }
    var choosing by rememberSaveable(fieldId, index) { mutableStateOf<String?>(null) }
    val current = pending.takeIf { it.isNotBlank() }?.let(PartialDate::decode)
    val component = choosing?.let(DateComponent::valueOf)
    // Keep the overview's scroll position when returning from a value picker.
    val scroll = rememberScrollState()
    if (component != null) {
        // Each component has its own picker state, including its initial scroll position.
        key(component) {
            DateComponentDialog(current, component, clock, onClose = { choosing = null }, onSelect = { value ->
                val next = if (current == null) PartialDate.startingAt(component, value)
                    else current.withComponent(component, value)
                pending = next?.encode().orEmpty()
                choosing = if (autoAdvance) nextEmptyDateComponent(next, component)?.name else null
            })
        }
    } else {
        AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("dateComponents-$fieldId-$index")
                    .scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DateComponentRows(current, "date", "$fieldId-$index",
                        selectable = { current == null || current.canSelect(it) },
                        onChoose = { choosing = it.name }, onClear = { part ->
                            pending = current?.withComponent(part, null)?.encode().orEmpty()
                        })
                }
                // Keep the shortcut outside the scrolling component list.
                RatingListButton(stringResource(R.string.date_now), { pending = PartialDate.now(clock()).encode() },
                    Modifier.fillMaxWidth().testTag("dateNow-$fieldId-$index"))
            }
        }, confirmButton = {
            RatingListDialogButton(onClick = { onConfirm(current) }, modifier = Modifier.testTag("confirmDateEntry")) {
                Text(stringResource(R.string.action_confirm))
            }
        }, dismissButton = {
            RatingListDialogButton(onClick = onClose, modifier = Modifier.testTag("cancelDateEntry")) {
                Text(stringResource(R.string.action_cancel))
            }
        })
    }
}

/** One shared six-row layout for Date(s) and both Period(s) endpoints. */
@Composable
internal fun DateComponentRows(date: PartialDate?, tagPrefix: String, tagKey: String,
    selectable: (DateComponent) -> Boolean, onChoose: (DateComponent) -> Unit,
    onClear: (DateComponent) -> Unit) {
    val locale = LocalResources.current.configuration.locales[0]
    val use24HourClock = LocalUse24HourClock.current
    DateComponent.entries.forEach { part ->
        val label = stringResource(part.labelResource())
        val value = date?.get(part)?.let { part.valueLabel(it, locale, use24HourClock) } ?: "-"
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RatingListButton("$label\n$value", { onChoose(part) },
                Modifier.weight(1f).testTag("${tagPrefix}Component-$tagKey-${part.name}"),
                enabled = selectable(part), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
            val description = stringResource(R.string.action_clear_value)
            RatingListSquareButton(onClick = { onClear(part) },
                modifier = Modifier.testTag("${tagPrefix}Clear-$tagKey-${part.name}")
                    .semantics { contentDescription = description }, enabled = date?.canClear(part) == true) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(24.dp))
            }
        }
    }
}

@Composable
internal fun DateComponentDialog(date: PartialDate?, component: DateComponent, clock: () -> LocalDateTime,
    onClose: () -> Unit, onSelect: (BigInteger) -> Unit) {
    val locale = LocalResources.current.configuration.locales[0]
    val use24HourClock = LocalUse24HourClock.current
    val title = stringResource(component.labelResource())
    val initialValue = remember(date, component) { datePickerStartValue(date, component, clock()) }
    if (component == DateComponent.YEAR) {
        DateYearSelectorDialog(title, requireNotNull(initialValue), allowed = { date == null || date.allows(component, it) },
            onClose = onClose, onSelect = onSelect)
    } else {
        val range = requireNotNull(component.range)
        val disabled = remember(date, component) {
            if (date == null) emptySet() else range.filterNot { date.allows(component, it) }.toSet()
        }
        val choices = range.map { it.toString() to component.valueLabel(it.toBigInteger(), locale, use24HourClock) }
        ChoiceDialog(title, choices, initialValue?.toString(), onClose = onClose,
            onSelect = { onSelect(it.toBigInteger()) }, disabled = disabled.map(Int::toString).toSet(),
            initialVisibleKey = initialValue?.toString(), confirmSelected = true)
    }
}
