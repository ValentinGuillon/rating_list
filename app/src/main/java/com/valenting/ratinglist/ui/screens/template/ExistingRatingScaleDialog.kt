package com.valenting.ratinglist.ui.screens.template

import com.valenting.ratinglist.ui.components.EndOnFocusOutlinedTextField
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.ClearFocusOnKeyboardDismiss
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.TextInputRegions
import com.valenting.ratinglist.ui.components.clearTextFocusOnOutsideTap
import com.valenting.ratinglist.ui.components.textInputRegion
import com.valenting.ratinglist.ui.components.focusPreservingRegion
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.flow.first

private val ChoiceEditSaver = listSaver<ChoiceScaleEdit, String>(
    save = { edit -> buildList {
        add(edit.options.size.toString()); edit.options.forEach { add(it.id); add(it.label) }
        add(edit.replacements.size.toString()); edit.replacements.forEach { (id, target) -> add(id); add(target.orEmpty()) }
    } },
    restore = { data ->
        val tokens = data.iterator()
        val options = List(tokens.next().toInt()) { ChoiceOption(tokens.next(), tokens.next()) }
        val replacements = buildMap { repeat(tokens.next().toInt()) { put(tokens.next(), tokens.next().ifEmpty { null }) } }
        ChoiceScaleEdit(options, replacements)
    },
)

/** Edit a scale by stable row identity. New scales use temporary IDs only; the
 * caller persists their ordered labels rather than these temporary identities. */
@Composable
fun ExistingChoiceScaleDialog(initial: ChoiceScaleEdit, original: ChoiceScaleEdit, originalUsage: Map<String, Int>,
    onClose: () -> Unit, onConfirm: (ChoiceScaleEdit) -> Unit, newScale: Boolean = false) {
    var edit by rememberSaveable(stateSaver = ChoiceEditSaver) { mutableStateOf(initial) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val colors = RatingListTokens.colors
    val regions = remember { TextInputRegions() }
    val listState = rememberLazyListState()
    var pendingFocusId by remember { mutableStateOf<String?>(null) }
    var focusReadyId by remember { mutableStateOf<String?>(null) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    val originalIds = original.options.map { it.id }.toSet()
    val valid = edit.isValid(original.options, originalUsage)
    AlertDialog(onDismissRequest = onClose,
        modifier = Modifier.clearTextFocusOnOutsideTap(regions),
        title = { Text(stringResource(R.string.choice_scale)) },
        text = {
            // Dialogs have their own focus owner. Resolve it inside the dialog content.
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            fun dismissInput() {
                pendingFocusId = null
                focusReadyId = null
                focus.clearFocus()
                keyboard?.hide()
            }
            fun move(id: String, delta: Int) {
                val next = edit.move(id, delta)
                if (next == edit) return
                val offset = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset
                val newIndex = next.options.indexOfFirst { it.id == id }
                dismissInput()
                edit = next
                // Same anchor rule as the template fields. At list boundaries,
                // normal LazyColumn clamping takes precedence.
                if (offset != null && newIndex >= 0) listState.requestScrollToItem(newIndex, -offset)
            }
            ClearFocusOnKeyboardDismiss(enabled = pendingFocusId == null && focusReadyId == null,
                focusSessionKey = focusedId)
            LaunchedEffect(pendingFocusId, edit.options.size) {
                val id = pendingFocusId ?: return@LaunchedEffect
                val index = edit.options.indexOfFirst { it.id == id }
                if (index < 0) { pendingFocusId = null; focusReadyId = null; return@LaunchedEffect }
                snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it == edit.options.size }
                listState.scrollToItem(index)
                focusReadyId = id
                pendingFocusId = null
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (newScale) R.string.choice_scale_instructions else R.string.edit_choice_instructions),
                    style = MaterialTheme.typography.bodySmall)
                RatingListLazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp).testTag("choiceOptions"),
                    state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(edit.options, key = { _, option -> option.id }) { index, option ->
                        val key = nameKeyOrNull(option.label)
                        val invalid = key == null || key == "-" || edit.options.count { nameKeyOrNull(it.label) == key } > 1
                        val requester = remember(option.id) { FocusRequester() }
                        LaunchedEffect(focusReadyId == option.id) {
                            if (focusReadyId == option.id) {
                                withFrameNanos { }
                                // Let the new input start its own IME session, rather
                                // than hiding and explicitly reopening the keyboard.
                                requester.requestFocus()
                                if (focusReadyId == option.id) focusReadyId = null
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            EndOnFocusOutlinedTextField(option.label, { label -> edit = edit.copy(options = edit.options.map {
                                if (it.id == option.id) it.copy(label = label) else it
                            }) }, modifier = Modifier.weight(1f).testTag("choiceLabel-${option.id}")
                                .focusRequester(requester).onFocusChanged { state ->
                                    if (state.isFocused) focusedId = option.id
                                    else if (focusedId == option.id) focusedId = null
                                }.textInputRegion(regions, option.id),
                                singleLine = true, isError = invalid,
                                placeholder = { Text(stringResource(R.string.choice_label), color = colors.muted, fontStyle = FontStyle.Italic) })
                            ChoiceOptionAction(R.drawable.ic_sort_up, stringResource(R.string.action_move_up), "choiceMoveUp-${option.id}", index > 0) {
                                move(option.id, -1)
                            }
                            ChoiceOptionAction(R.drawable.ic_sort_down, stringResource(R.string.action_move_down), "choiceMoveDown-${option.id}", index < edit.options.lastIndex) {
                                move(option.id, 1)
                            }
                            val used = edit.usage(option.id, originalUsage)
                            ChoiceOptionAction(R.drawable.ic_close,
                                stringResource(R.string.remove_choice_title),
                                "choiceRemove-${option.id}", edit.canRemove(option.id, originalUsage)) {
                                dismissInput()
                                if (edit.canRemove(option.id, originalUsage)) {
                                    if (used > 0) removeId = option.id
                                    else edit = edit.remove(option.id, null, originalIds)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RatingListButton(stringResource(R.string.action_add_choice), {
                        // Exclude Add from generic outside-tap handling. Transfer focus
                        // directly from the previous input to the newly composed row.
                        val choice = ChoiceOption(CollectionRules.newId(), "")
                        pendingFocusId = choice.id
                        focusReadyId = null
                        edit = edit.copy(options = edit.options + choice)
                    }, Modifier.weight(1f).testTag("addRating").focusPreservingRegion(regions, "add-rating-control"))
                    if (newScale) RatingListDialogButton(onClick = {
                        dismissInput()
                        edit = ChoiceScaleEdit(CollectionRules.defaultRatings.map { ChoiceOption(CollectionRules.newId(), it) })
                        listState.requestScrollToItem(0)
                    }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.choice_scale_default)) }
                }
                if (!valid) Text(stringResource(R.string.choice_scale_invalid), color = colors.duplicate)
            }
        },
        confirmButton = {
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            RatingListDialogButton(enabled = valid, onClick = { focus.clearFocus(); keyboard?.hide(); onConfirm(edit) },
                modifier = Modifier.testTag("confirmChoiceScale")) { Text(stringResource(R.string.action_confirm)) }
        },
        dismissButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
    val removing = edit.options.firstOrNull { it.id == removeId }
    if (removing != null) AlertDialog(onDismissRequest = { removeId = null },
        title = { Text(stringResource(R.string.remove_choice_title)) },
        text = { Text(stringResource(R.string.remove_choice_message, removing.label, edit.usage(removing.id, originalUsage))) },
        confirmButton = { RatingListDialogButton(onClick = {
            edit = edit.remove(removing.id, null, originalIds)
            removeId = null
        }, modifier = Modifier.testTag("confirmRemoveChoice")) { Text(stringResource(R.string.clear_choice_values), color = colors.duplicate) } },
        dismissButton = { RatingListDialogButton(onClick = { removeId = null }, modifier = Modifier.testTag("cancelRemoveChoice")) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun ChoiceOptionAction(@DrawableRes icon: Int, description: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.size(36.dp).testTag(tag).semantics { contentDescription = description }) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}
