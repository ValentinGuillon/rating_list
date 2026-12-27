package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.StandaloneDuration
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.RatingListSquareButton
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import com.valenting.ratinglist.ui.theme.RatingListTokens

private val componentLabels = listOf(R.string.duration_component_years, R.string.duration_component_months,
    R.string.duration_component_days, R.string.duration_component_hours, R.string.duration_component_minutes,
    R.string.duration_component_seconds)

/** Only Confirm changes the selected card draft row. Normalize is an explicit draft operation. */
@Composable
internal fun DurationEntryDialog(title: String, duration: StandaloneDuration?, fieldId: String, index: Int,
    onClose: () -> Unit, onConfirm: (StandaloneDuration?) -> Unit) {
    // ArrayList<String> is Bundle-saveable; replace the list instead of mutating in place.
    var inputs by rememberSaveable(fieldId, index, duration?.encode()) {
        mutableStateOf(ArrayList(duration?.quantities?.map { it?.toString().orEmpty() } ?: List(6) { "" }))
    }
    val valid = inputs.all(StandaloneDuration::validInput)
    val candidate = remember(inputs) { if (valid) StandaloneDuration.fromDraft(inputs) else null }
    val normalized = remember(candidate) { candidate?.normalizedOrNull() }
    val requesters = remember { List(6) { FocusRequester() } }
    val scroll = rememberScrollState()
    val colors = RatingListTokens.colors
    fun update(component: Int, value: String) { inputs = ArrayList(inputs).apply { set(component, value) } }
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        fun dismissInput() { focus.clearFocus(); keyboard?.hide() }
        Column(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).testTag("durationComponents-$fieldId-$index")
                .scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                componentLabels.forEachIndexed { component, label ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(inputs[component], { update(component, it) },
                            Modifier.weight(1f).focusRequester(requesters[component]).testTag("durationInput-$component"), singleLine = true,
                            label = { Text(stringResource(label)) }, isError = !StandaloneDuration.validInput(inputs[component]),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number,
                                imeAction = if (component == componentLabels.lastIndex) ImeAction.Done else ImeAction.Next),
                            keyboardActions = KeyboardActions(onNext = { requesters.getOrNull(component + 1)?.requestFocus() }, onDone = { dismissInput() }))
                        val clear = stringResource(R.string.action_clear_value)
                        RatingListSquareButton(onClick = { update(component, "") },
                            modifier = Modifier.testTag("durationClear-$component").semantics { contentDescription = clear },
                            enabled = inputs[component].isNotEmpty()) {
                            Icon(painterResource(R.drawable.ic_close), contentDescription = null, modifier = Modifier.size(24.dp))
                        }
                    }
                }
                if (!valid) Text(stringResource(R.string.duration_invalid), color = colors.duplicate)
                if (candidate != null && normalized == null) Text(stringResource(R.string.duration_normalize_limit), color = colors.duplicate)
            }
            // Normalize stays available while the numerical rows scroll, including with the IME open.
            RatingListButton(stringResource(R.string.duration_normalize), {
                dismissInput()
                if (normalized != null) inputs = ArrayList(normalized.quantities.map { it?.toString().orEmpty() })
            }, Modifier.fillMaxWidth().testTag("normalizeDuration"), enabled = normalized != null && normalized != candidate)
        }
    }, confirmButton = {
        val keyboard = LocalSoftwareKeyboardController.current
        RatingListDialogButton(onClick = { if (valid) { keyboard?.hide(); onConfirm(candidate) } },
            enabled = valid, modifier = Modifier.testTag("confirmDurationEntry")) { Text(stringResource(R.string.action_confirm)) }
    }, dismissButton = {
        val keyboard = LocalSoftwareKeyboardController.current
        RatingListDialogButton(onClick = { keyboard?.hide(); onClose() }, modifier = Modifier.testTag("cancelDurationEntry")) { Text(stringResource(R.string.action_cancel)) }
    })
}
