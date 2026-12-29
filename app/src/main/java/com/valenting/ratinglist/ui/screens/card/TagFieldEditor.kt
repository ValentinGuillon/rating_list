package com.valenting.ratinglist.ui.screens.card

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.TagValues
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Tags are card drafts, not independently saved vocabulary entries. */
@Composable
internal fun TagFieldEditor(fieldId: String, labels: List<String>, enabled: Boolean,
    onSelect: (String) -> Unit, onChange: (List<String>) -> Unit, onReorderScroll: (Int) -> Unit = {}) {
    val measurements = remember(fieldId) { EntryRowMeasurements<String>() }
    val spacingPx = with(LocalDensity.current) { 6.dp.roundToPx() }
    fun move(index: Int, delta: Int) {
        val next = labels.toMutableList()
        val target = index + delta
        if (target !in labels.indices) return
        val movement = measurements.movementAcross(TagValues.key(labels[target]), delta, spacingPx)
        val label = next.removeAt(index)
        next.add(target, label)
        onChange(next)
        movement?.let(onReorderScroll)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { index, label ->
            key(TagValues.key(label)) {
                Row(Modifier.fillMaxWidth().then(measurements.modifier(TagValues.key(label))).testTag("tagEntry-$fieldId-$index"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RatingListButton(label, { onSelect("tagEdit:$index") },
                        Modifier.weight(1f).testTag("tagEdit-$fieldId-$index"), enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
                    TagAction(R.drawable.ic_sort_up, stringResource(R.string.tag_move_up), "tagUp-$fieldId-$index", enabled && index > 0) { move(index, -1) }
                    TagAction(R.drawable.ic_sort_down, stringResource(R.string.tag_move_down), "tagDown-$fieldId-$index", enabled && index < labels.lastIndex) { move(index, 1) }
                    TagAction(R.drawable.ic_close, stringResource(R.string.tag_remove), "tagRemove-$fieldId-$index", enabled) { onSelect("tagRemove:$index") }
                }
            }
        }
        RatingListButton(stringResource(R.string.action_add_tag), { onSelect("tagAdd") },
            Modifier.fillMaxWidth().testTag("addTag-$fieldId"), enabled = enabled)
    }
}

@Composable
private fun TagAction(@DrawableRes icon: Int, description: String, tag: String, enabled: Boolean, action: () -> Unit) {
    RatingListSquareButton(action, Modifier.testTag(tag).semantics { contentDescription = description }, enabled) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

/** A suggestion commits only to the current editor draft. Entering a new label and
 * choosing Add/Done does the same, with no second create-tag confirmation. */
@Composable
internal fun TagEntryDialog(fieldName: String, initial: String, vocabulary: List<String>, excluded: Set<String>,
    editing: Boolean, onClose: () -> Unit, onSelect: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf(initial) }
    val colors = RatingListTokens.colors
    val requester = remember { FocusRequester() }
    val key = runCatching { TagValues.key(query) }.getOrNull()
    val duplicate = key != null && key in excluded
    val valid = key != null && !duplicate
    val suggestions = remember(query, vocabulary, excluded) { TagValues.suggestions(query, vocabulary, excluded) }
    fun accept(label: String) {
        val normalized = runCatching { TagValues.key(label) }.getOrNull() ?: return
        if (normalized !in excluded) onSelect(normalized)
    }
    AlertDialog(onDismissRequest = onClose,
        title = { Text(fieldName) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EndOnFocusOutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(requester).testTag("tagInput"),
                    singleLine = true, isError = duplicate, label = { Text(stringResource(R.string.tag_label)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (valid) accept(query) }))
                LaunchedEffect(Unit) { withFrameNanos { }; requester.requestFocus() }
                if (duplicate) Text(stringResource(R.string.tag_duplicate), color = colors.duplicate,
                    style = MaterialTheme.typography.bodySmall)
                if (suggestions.isNotEmpty()) {
                    Text(stringResource(R.string.tag_suggestions), style = MaterialTheme.typography.bodySmall)
                    RatingListLazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 220.dp).testTag("tagSuggestions"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(suggestions, key = TagValues::key) { label ->
                            RatingListButton(label, { accept(label) }, Modifier.fillMaxWidth().testTag("tagSuggestion-${TagValues.key(label)}"))
                        }
                    }
                }
            }
        },
        confirmButton = { RatingListDialogButton(onClick = { accept(query) }, enabled = valid,
            modifier = Modifier.testTag("confirmTag")) { Text(stringResource(if (editing) R.string.action_confirm else R.string.tag_add)) } },
        dismissButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
}
