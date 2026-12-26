package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.CalendarYear
import com.valenting.ratinglist.domain.DateDisplay
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import kotlinx.coroutines.launch
import java.math.BigInteger

/** Direct magnitude and era selection live in the same dialog as the existing scrolling list.
 * The list is a convenient finite window, never a restriction on a manually entered year. */
@Composable
internal fun DateYearSelectorDialog(title: String, initialYear: BigInteger,
    allowed: (BigInteger) -> Boolean,
    onClose: () -> Unit, onSelect: (BigInteger) -> Unit) {
    val initial = remember(initialYear) { CalendarYear.magnitude(initialYear) }
    var input by rememberSaveable(initialYear.toString()) { mutableStateOf(initial.toString()) }
    var bc by rememberSaveable(initialYear.toString()) { mutableStateOf(initialYear.signum() <= 0) }
    val candidate = remember(input, bc) { CalendarYear.parseMagnitude(input, bc) }
    val valid = candidate != null && allowed(candidate)
    val keyboard = LocalSoftwareKeyboardController.current
    val locale = LocalResources.current.configuration.locales[0]
    fun choose(year: BigInteger) {
        if (allowed(year)) {
            keyboard?.hide()
            onSelect(year)
        }
    }
    val max = remember(initial) {
        if (initial <= 9999.toBigInteger()) 9999.toBigInteger()
        else if (initial.toString().length >= CalendarYear.MAX_DIGITS) initial
        else initial + 4999.toBigInteger()
    }
    val count = 9999
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (max - initial).toInt())
    val scope = rememberCoroutineScope()
    val era = stringResource(if (bc) R.string.date_era_bc else R.string.date_era_ad)
    val eraDescription = stringResource(R.string.date_era_toggle, era)
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = input, onValueChange = { input = it },
                    modifier = Modifier.weight(1f).testTag("dateYearInput"),
                    singleLine = true, label = { Text(stringResource(R.string.type_year)) },
                    isError = input.isNotEmpty() && !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (valid) choose(requireNotNull(candidate)) }))
                // A single visible era toggle avoids a second picker and leaves space for long years.
                RatingListButton(era, { bc = !bc }, Modifier.testTag("dateYearEra").semantics {
                    contentDescription = eraDescription
                }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp))
            }
            if (input.isNotEmpty() && !valid) {
                Text(stringResource(if (candidate == null) R.string.date_year_invalid else R.string.date_year_calendar_invalid))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RatingListButton("+10", { scope.launch { list.scrollToItem((list.firstVisibleItemIndex - 10).coerceAtLeast(0)) } }, Modifier.weight(1f))
                RatingListButton("\u221210", { scope.launch { list.scrollToItem((list.firstVisibleItemIndex + 10).coerceAtMost(count - 1)) } }, Modifier.weight(1f))
            }
            RatingListLazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 260.dp), state = list) {
                items(count, key = { index -> index }) { index ->
                    val magnitude = max - index.toBigInteger()
                    val year = CalendarYear.fromMagnitude(magnitude, bc)
                    val enabled = allowed(year)
                    ChoiceRow(DateDisplay.year(year, locale), candidate == year && enabled, enabled,
                        Modifier.testTag("yearChoice-$year")) { choose(year) }
                }
            }
        }
    }, confirmButton = {
        RatingListDialogButton(onClick = { if (valid) choose(requireNotNull(candidate)) },
            enabled = valid, modifier = Modifier.testTag("confirmYearInput")) { Text(stringResource(R.string.action_confirm)) }
    }, dismissButton = {
        RatingListDialogButton(onClick = onClose, modifier = Modifier.testTag("cancelYearSelector")) { Text(stringResource(R.string.action_cancel)) }
    })
}
