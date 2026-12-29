package com.valenting.ratinglist.ui.screens.collection

import com.valenting.ratinglist.ui.components.EndOnFocusOutlinedTextField
import com.valenting.ratinglist.ui.components.DuplicateCollectionNotice
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.local.matchingCollectionNames
import com.valenting.ratinglist.domain.nameKeyOrNull
import com.valenting.ratinglist.ui.components.ClearFocusOnKeyboardDismiss
import com.valenting.ratinglist.ui.components.TextInputRegions
import com.valenting.ratinglist.ui.components.clearTextFocusOnOutsideTap
import com.valenting.ratinglist.ui.components.textInputRegion
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RenameCollectionDialog(id: String, original: String, collections: List<CollectionSummary>,
    onClose: () -> Unit, onRename: suspend (String) -> Unit, onRenamed: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(original) }
    var focused by remember { mutableStateOf(false) }
    var checked by rememberSaveable { mutableStateOf(false) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var duplicateDialog by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val colors = RatingListTokens.colors
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    val regions = remember { TextInputRegions() }
    val scope = rememberCoroutineScope()
    val key = nameKeyOrNull(name)
    val matches = collections.matchingCollectionNames(name, id, original)
    val duplicate = matches.isNotEmpty()
    val missing = key == null && checked && !focused
    fun close() { if (!busy) { leaving = true; focus.clearFocus(); keyboard?.hide(); onClose() } }
    fun confirm(confirmed: Boolean = false) {
        if (busy) return
        if (key == null) { checked = true; focus.clearFocus(); keyboard?.hide(); return }
        if (name == original) { close(); return }
        if (!confirmed && duplicate) {
            duplicateDialog = true; focus.clearFocus(); keyboard?.hide(); return
        }
        busy = true
        focus.clearFocus(); keyboard?.hide()
        scope.launch {
            try { onRename(name); leaving = true; onRenamed() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = ::close, modifier = Modifier.clearTextFocusOnOutsideTap(regions, !busy && !leaving),
        title = { Text(stringResource(R.string.action_rename_collection)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ClearFocusOnKeyboardDismiss(enabled = !busy && !leaving, focusSessionKey = focused)
            EndOnFocusOutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().focusRequester(requester)
                .onFocusChanged { state -> if (focused && !state.isFocused) checked = true; focused = state.isFocused }
                .textInputRegion(regions, "renameCollection").testTag("renameCollectionName"),
                enabled = !busy, singleLine = true, isError = !busy && !leaving && missing,
                placeholder = { Text(stringResource(R.string.collection_name)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = if (duplicate) colors.duplicateWarning else colors.border,
                    unfocusedBorderColor = if (duplicate) colors.duplicateWarning else colors.border))
            if (!busy && !leaving && duplicate) Text(stringResource(R.string.collection_name_duplicate), color = colors.duplicateWarning)
            if (!busy && !leaving && matches.any { it.archived }) Text(stringResource(R.string.collection_name_archived_duplicate),
                color = colors.duplicateWarning, style = MaterialTheme.typography.bodySmall)
            if (!busy && !leaving && missing) Text(stringResource(R.string.collection_name_required), color = colors.duplicate)
            if (failed) Text(stringResource(R.string.save_error_message), color = colors.duplicate)
            LaunchedEffect(Unit) { if (!requested) { withFrameNanos { }; requester.requestFocus(); requested = true } }
        } }, confirmButton = { RatingListDialogButton(enabled = !busy && !missing, modifier = Modifier.testTag("confirmRename"), onClick = { confirm() }) {
            Text(stringResource(if (busy) R.string.saving else R.string.action_confirm))
        } }, dismissButton = { RatingListDialogButton(enabled = !busy, onClick = ::close) { Text(stringResource(R.string.action_cancel)) } })
    if (duplicateDialog) AlertDialog(onDismissRequest = { duplicateDialog = false },
        title = { Text(stringResource(R.string.duplicate_collection_title), color = colors.duplicateWarning) },
        text = { DuplicateCollectionNotice(matches) },
        confirmButton = { RatingListDialogButton(onClick = { duplicateDialog = false; confirm(confirmed = true) },
            modifier = Modifier.testTag("confirmDuplicateRename")) { Text(stringResource(R.string.action_confirm)) } },
        dismissButton = { RatingListDialogButton(onClick = { duplicateDialog = false }) { Text(stringResource(R.string.action_keep_editing)) } })
}
