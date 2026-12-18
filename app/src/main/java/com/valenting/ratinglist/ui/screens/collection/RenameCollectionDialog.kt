package com.valenting.ratinglist.ui.screens.collection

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
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionSummary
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
    val duplicate = key != null && collections.any { it.id != id && it.nameKey == key }
    val missing = key == null && checked && !focused
    fun close() { if (!busy) { leaving = true; focus.clearFocus(); keyboard?.hide(); onClose() } }
    fun confirm() {
        if (busy || duplicate) return
        if (key == null) { checked = true; focus.clearFocus(); keyboard?.hide(); return }
        if (name == original) { close(); return }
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
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().focusRequester(requester)
                .onFocusChanged { state -> if (focused && !state.isFocused) checked = true; focused = state.isFocused }
                .textInputRegion(regions, "renameCollection"),
                enabled = !busy, singleLine = true, isError = !busy && !leaving && (duplicate || missing),
                placeholder = { Text(stringResource(R.string.collection_name)) })
            if (!busy && !leaving && duplicate) Text(stringResource(R.string.collection_name_duplicate), color = colors.duplicate)
            if (!busy && !leaving && missing) Text(stringResource(R.string.collection_name_required), color = colors.duplicate)
            if (failed) Text(stringResource(R.string.save_error_message), color = colors.duplicate)
            LaunchedEffect(Unit) { if (!requested) { withFrameNanos { }; requester.requestFocus(); requested = true } }
        } }, confirmButton = { RatingListDialogButton(enabled = !busy && !duplicate && !missing, onClick = ::confirm) {
            Text(stringResource(if (busy) R.string.saving else R.string.action_confirm))
        } }, dismissButton = { RatingListDialogButton(enabled = !busy, onClick = ::close) { Text(stringResource(R.string.action_cancel)) } })
}
