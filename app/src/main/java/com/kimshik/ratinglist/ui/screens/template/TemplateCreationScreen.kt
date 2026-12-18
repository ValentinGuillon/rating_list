package com.kimshik.ratinglist.ui.screens.template

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontStyle
import com.kimshik.ratinglist.R
import com.kimshik.ratinglist.data.local.CollectionSummary
import com.kimshik.ratinglist.domain.*
import com.kimshik.ratinglist.ui.components.ClearFocusOnKeyboardDismiss
import com.kimshik.ratinglist.ui.components.RatingListButton
import com.kimshik.ratinglist.ui.components.ScreenBottomBar
import com.kimshik.ratinglist.ui.components.ScreenTopBar
import com.kimshik.ratinglist.ui.components.TextInputRegions
import com.kimshik.ratinglist.ui.components.clearTextFocusOnOutsideTap
import com.kimshik.ratinglist.ui.components.focusPreservingRegion
import com.kimshik.ratinglist.ui.components.textInputRegion
import com.kimshik.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest

private val DraftSaver = listSaver<TemplateCreationDraft, String>(
    save = { it.encode() }, restore = { decodeCreationDraft(it) },
)

private const val COLLECTION_NAME_ID = "collection-name"
private const val ADD_FIELD_FOCUS_REGION = "add-field-control"
private val FeedbackSaver = listSaver<TemplateNameFeedback, String>(
    save = { it.checkedIds.toList() }, restore = { TemplateNameFeedback(it.toSet()) },
)

@Composable
fun TemplateCreationScreen(
    collections: List<CollectionSummary>,
    onBack: () -> Unit,
    onCreate: suspend (TemplateCreationDraft) -> String,
    onRestore: suspend (String) -> Unit,
    onSaved: (String) -> Unit,
) {
    val defaultName = stringResource(R.string.field_default_name)
    // Save the original name too: a configuration/language change must not make a draft dirty.
    val initialName = rememberSaveable { defaultName }
    val initial = remember(initialName) { TemplateCreationDraft.initial(initialName) }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(initial) }
    var discardDialog by rememberSaveable { mutableStateOf(false) }
    var restoreDialog by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // Remain in the departing state through the outgoing navigation animation.
    var leaving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val regions = remember { TextInputRegions() }
    val collectionNameFocus = remember { FocusRequester() }
    var initialFocusRequested by rememberSaveable { mutableStateOf(false) }
    var feedback by rememberSaveable(stateSaver = FeedbackSaver) { mutableStateOf(TemplateNameFeedback()) }
    val listState = rememberLazyListState()
    var pendingFocusId by remember { mutableStateOf<String?>(null) }
    var focusReadyId by remember { mutableStateOf<String?>(null) }
    val colors = RatingListTokens.colors
    val collectionKey = nameKeyOrNull(draft.name)
    val existing = collections.firstOrNull { it.nameKey == collectionKey }
    val activeDuplicate = existing != null && !existing.archived
    val archivedDuplicate = existing?.takeIf { it.archived }
    val duplicateFields = draft.duplicateFieldIds()
    val missingFields = draft.fields.filter { nameKeyOrNull(it.name) == null }
    val collectionMissing = collectionKey == null
    val controlsEnabled = !busy && !leaving
    // A just-saved collection may appear in Room's live list before this editor
    // exits. Likewise, clearing focus during Cancel must not flash a new error.
    val revealFeedback = controlsEnabled && !discardDialog
    val showCollectionMissing = collectionMissing && feedback.showsRequiredError(COLLECTION_NAME_ID)
    val checkedMissing = missingFields.filter { feedback.showsRequiredError(it.id) }
    val allNameIds = listOf(COLLECTION_NAME_ID) + draft.fields.map { it.id }
    val hasDuplicate = activeDuplicate || (archivedDuplicate == null && duplicateFields.isNotEmpty())
    val canConfirm = controlsEnabled && !activeDuplicate && (archivedDuplicate != null || draft.isValid())
    val hiddenMissing = (collectionMissing && !showCollectionMissing) ||
        (archivedDuplicate == null && missingFields.any { !feedback.showsRequiredError(it.id) })
    val validation = if (!revealFeedback) null else when {
        activeDuplicate -> R.string.collection_name_duplicate
        archivedDuplicate != null -> null
        duplicateFields.isNotEmpty() -> R.string.field_names_duplicate
        checkedMissing.any { it.primary } -> R.string.primary_name_required
        showCollectionMissing -> R.string.collection_name_required
        checkedMissing.isNotEmpty() -> R.string.field_name_required
        !draft.isValid() && !hiddenMissing -> R.string.template_invalid
        else -> null
    }
    // Only unchecked required-name errors allow an attempted confirmation. Live
    // duplicate conflicts always block it; archived-name recovery is separate.
    val canAttemptConfirm = controlsEnabled && !hasDuplicate && (canConfirm || hiddenMissing)
    ClearFocusOnKeyboardDismiss(enabled = controlsEnabled && !discardDialog && !restoreDialog &&
        pendingFocusId == null && focusReadyId == null, focusSessionKey = feedback.focusedId)

    fun clearTextFocus() {
        focus.clearFocus()
        keyboard?.hide()
    }
    fun nameFocusChanged(id: String, focused: Boolean) {
        feedback = feedback.focusChanged(id, focused)
    }

    // Lazy rows may not exist yet. Wait for the new list layout, scroll to the field,
    // then request focus from its own attached text input.
    LaunchedEffect(pendingFocusId, draft.fields.size, archivedDuplicate?.id) {
        val id = pendingFocusId ?: return@LaunchedEffect
        val index = draft.fields.indexOfFirst { it.id == id }
        if (index < 0 || archivedDuplicate != null) {
            pendingFocusId = null
            focusReadyId = null
            return@LaunchedEffect
        }
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it == draft.fields.size + 2 }
        listState.scrollToItem(index + 1)
        focusReadyId = id
        pendingFocusId = null
    }

    fun moveField(id: String, delta: Int) {
        val next = draft.move(id, delta)
        if (next == draft) return
        // Capture the moved row's offset, not the first visible item's offset.
        // Request the new index in the same remeasure as the draft reorder so
        // the arrow remains under the user's finger whenever scrolling permits.
        val offset = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset
        val newIndex = next.fields.indexOfFirst { it.id == id }
        clearTextFocus()
        draft = next
        if (offset != null && newIndex >= 1) {
            // Lazy item zero is the collection name, hence the extra +1.
            // A positive scroll offset moves the item upwards.
            listState.requestScrollToItem(newIndex + 1, -offset)
        }
    }

    fun leaveEditor() {
        leaving = true
        clearTextFocus()
        onBack()
    }
    fun requestBack() {
        if (busy || leaving) return
        if (draft != initial) {
            // Suppress validation before blurring; keep it suppressed while the
            // discard question is open. Keep editing restores normal feedback.
            discardDialog = true
            clearTextFocus()
        } else leaveEditor()
    }
    fun save(restoreId: String? = null) {
        if (busy || leaving || !canConfirm) return
        busy = true
        failed = false
        clearTextFocus()
        val staged = draft
        scope.launch {
            try {
                val id = if (restoreId != null) { onRestore(restoreId); restoreId } else onCreate(staged)
                // Do not re-enable feedback when the coroutine finishes; the
                // outgoing composable is retained during its transition.
                leaving = true
                onSaved(id)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { leaving = false; failed = true }
            finally { busy = false }
        }
    }
    fun confirm() {
        if (busy || leaving) return
        feedback = feedback.checkAll(allNameIds)
        if (!canConfirm) { clearTextFocus(); return }
        if (archivedDuplicate != null) {
            restoreDialog = true
            clearTextFocus()
        } else save()
    }
    BackHandler(enabled = !discardDialog && !restoreDialog) {
        // Usually the IME consumes the first Back itself. Guard the case where
        // the screen receives Back while the keyboard is still visible.
        if (ime.getBottom(density) > 0) clearTextFocus() else requestBack()
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()
        .clearTextFocusOnOutsideTap(regions, enabled = controlsEnabled && !discardDialog && !restoreDialog)) {
        ScreenTopBar(onBack = ::requestBack, backEnabled = controlsEnabled)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("templateFields"), state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "collection-name") {
                LaunchedEffect(Unit) {
                    if (!initialFocusRequested && controlsEnabled) {
                        withFrameNanos { }
                        collectionNameFocus.requestFocus()
                        keyboard?.show()
                        initialFocusRequested = true
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DraftTextField(draft.name, { draft = draft.copy(name = it) },
                        stringResource(R.string.collection_name), enabled = controlsEnabled,
                        duplicate = revealFeedback && activeDuplicate, archived = revealFeedback && archivedDuplicate != null,
                        requiredMissing = revealFeedback && showCollectionMissing,
                        modifier = Modifier.testTag("collectionName").focusRequester(collectionNameFocus)
                            .onFocusChanged { nameFocusChanged(COLLECTION_NAME_ID, it.isFocused) }
                            .textInputRegion(regions, COLLECTION_NAME_ID))
                    if (revealFeedback && activeDuplicate) Text(stringResource(R.string.duplicate_name), color = colors.duplicate)
                    if (revealFeedback && showCollectionMissing) Text(stringResource(R.string.collection_name_required), color = colors.duplicate,
                        style = MaterialTheme.typography.bodySmall)
                    if (revealFeedback && archivedDuplicate != null) Text(stringResource(R.string.archived_collection_match), color = colors.archive)
                }
            }
            if (archivedDuplicate == null) {
                itemsIndexed(draft.fields, key = { _, field -> field.id }) { index, field ->
                    CreationFieldRow(field, index, draft.fields.size, revealFeedback && field.id in duplicateFields, controlsEnabled,
                        showMissing = revealFeedback && checkedMissing.any { it.id == field.id },
                        listState = listState, regions = regions, onNameFocusChanged = { nameFocusChanged(field.id, it) },
                        requestNameFocus = focusReadyId == field.id,
                        onNameFocusHandled = { if (focusReadyId == field.id) focusReadyId = null },
                        onChange = { draft = draft.replace(it) },
                        onMove = { delta -> moveField(field.id, delta) },
                        onRemove = { clearTextFocus(); feedback = feedback.forget(field.id); draft = draft.remove(field.id) })
                }
                item(key = "secondary") {
                    val available = draft.fields.filterNot { it.primary }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.preview_secondary_field), style = MaterialTheme.typography.titleSmall)
                        DraftSelector(
                            label = available.firstOrNull { it.id == draft.secondaryId }?.name?.takeIf { it.isNotBlank() }
                                ?: stringResource(R.string.no_secondary_field),
                            choices = listOf(null to stringResource(R.string.no_secondary_field)) + available.mapIndexed { i, f ->
                                f.id to f.name.ifBlank { stringResource(R.string.unnamed_field, i + 1) }
                            }, enabled = controlsEnabled,
                            onSelect = { draft = draft.copy(secondaryId = it) }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (archivedDuplicate == null) {
            Surface(color = colors.bar, contentColor = colors.text) {
                RatingListButton(stringResource(R.string.action_add_field), enabled = controlsEnabled,
                    onClick = {
                        // This is a focus transfer, not a dismissal. Keep the existing
                        // input session until the new lazy row can receive focus; the
                        // old name is checked naturally when focus moves away.
                        val next = draft.add()
                        pendingFocusId = next.fields.last().id
                        focusReadyId = null
                        draft = next
                    }, modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp)
                        .testTag("addField").focusPreservingRegion(regions, ADD_FIELD_FOCUS_REGION))
            }
        }
        if (validation != null) {
            Surface(color = colors.bar, contentColor = colors.text) {
                Text(
                    stringResource(validation),
                    modifier = Modifier.fillMaxWidth().testTag("templateValidation").padding(horizontal = 22.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.duplicate,
                )
            }
        }
        ScreenBottomBar {
            RatingListButton(stringResource(R.string.action_cancel), ::requestBack, Modifier.weight(1f), enabled = controlsEnabled)
            RatingListButton(stringResource(if (busy) R.string.saving else R.string.action_confirm),
                ::confirm, Modifier.weight(1f), primary = true, enabled = canAttemptConfirm)
        }
    }
    if (discardDialog) AlertDialog(onDismissRequest = { discardDialog = false },
        title = { Text(stringResource(R.string.discard_title)) }, text = { Text(stringResource(R.string.discard_message)) },
        confirmButton = { TextButton(onClick = { leaving = true; discardDialog = false; leaveEditor() }) { Text(stringResource(R.string.action_discard)) } },
        dismissButton = { TextButton(onClick = { discardDialog = false }) { Text(stringResource(R.string.action_keep_editing)) } })
    if (restoreDialog && archivedDuplicate != null) AlertDialog(onDismissRequest = { restoreDialog = false },
        title = { Text(stringResource(R.string.restore_collection_title)) },
        text = { Text(stringResource(R.string.restore_collection_message, archivedDuplicate.name)) },
        confirmButton = { TextButton(onClick = { restoreDialog = false; save(archivedDuplicate.id) }) { Text(stringResource(R.string.action_restore)) } },
        dismissButton = { TextButton(onClick = { restoreDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (failed) AlertDialog(onDismissRequest = { failed = false }, title = { Text(stringResource(R.string.save_error_title)) },
        text = { Text(stringResource(R.string.save_error_message)) },
        confirmButton = { TextButton(onClick = { failed = false }) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun DraftTextField(value: String, onChange: (String) -> Unit, label: String,
    enabled: Boolean, duplicate: Boolean = false, archived: Boolean = false,
    requiredMissing: Boolean = false, modifier: Modifier = Modifier) {
    val colors = RatingListTokens.colors
    val invalid = duplicate || requiredMissing
    val border = when { invalid -> colors.duplicate; archived -> colors.archive; else -> colors.border }
    OutlinedTextField(value, onChange, modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
        placeholder = { Text(label, color = colors.muted, fontStyle = FontStyle.Italic) },
        singleLine = true, enabled = enabled, isError = invalid, shape = MaterialTheme.shapes.medium,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = colors.input, unfocusedContainerColor = colors.input,
            disabledContainerColor = colors.input, errorContainerColor = colors.input,
            focusedBorderColor = border, unfocusedBorderColor = border,
            focusedTextColor = colors.text, unfocusedTextColor = colors.text, errorTextColor = colors.text,
            focusedPlaceholderColor = colors.muted, unfocusedPlaceholderColor = colors.muted,
            errorPlaceholderColor = colors.muted, errorBorderColor = colors.duplicate,
        ))
}

@Composable
private fun CreationFieldRow(field: CreationField, index: Int, count: Int, duplicate: Boolean,
    enabled: Boolean, showMissing: Boolean, listState: LazyListState,
    regions: TextInputRegions, onNameFocusChanged: (Boolean) -> Unit,
    requestNameFocus: Boolean, onNameFocusHandled: () -> Unit,
    onChange: (CreationField) -> Unit, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    val colors = RatingListTokens.colors
    var ratingDialog by rememberSaveable { mutableStateOf(false) }
    val nameFocus = remember(field.id) { FocusRequester() }
    val controlsRequester = remember(field.id) { BringIntoViewRequester() }
    var nameFocused by remember(field.id) { mutableStateOf(false) }
    var controlsHeight by remember(field.id) { mutableIntStateOf(0) }
    // React to the actual scroll viewport, including IME animation and validation bars.
    // Do not observe scroll offsets: the user remains free to scroll while editing.
    LaunchedEffect(nameFocused, listState, controlsRequester) {
        if (nameFocused) {
            snapshotFlow { listState.layoutInfo.viewportSize.height to controlsHeight }
                .collectLatest { (viewportHeight, groupHeight) ->
                    // On very small screens, leave the native text-input relocation in charge.
                    if (groupHeight > 0 && groupHeight <= viewportHeight) {
                        withFrameNanos { }
                        controlsRequester.bringIntoView()
                    }
                }
        }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(requestNameFocus) {
        if (requestNameFocus && enabled) {
            withFrameNanos { }
            // The focused OutlinedTextField starts its own IME session. Do not
            // issue a second show request or hide the previous session explicitly.
            nameFocus.requestFocus()
            onNameFocusHandled()
        }
    }
    Surface(color = colors.input, shape = MaterialTheme.shapes.large, contentColor = colors.text) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (field.primary) R.string.primary_field else R.string.template_field),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (!field.primary) {
                    SmallAction("↑", stringResource(R.string.action_move_up), enabled && index > 1,
                        "fieldMoveUp-${field.id}") { onMove(-1) }
                    SmallAction("↓", stringResource(R.string.action_move_down), enabled && index < count - 1,
                        "fieldMoveDown-${field.id}") { onMove(1) }
                    SmallAction("×", stringResource(R.string.action_remove_field), enabled,
                        "fieldRemove-${field.id}", onRemove)
                }
            }
            // The relocation target excludes the header and optional rating-scale button,
            // so the required name and the two selectors fit even above a tall keyboard.
            Column(
                Modifier.fillMaxWidth().bringIntoViewRequester(controlsRequester)
                    .onSizeChanged { controlsHeight = it.height }
                    .testTag("fieldControls-${field.id}"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DraftTextField(field.name, { onChange(field.copy(name = it)) }, stringResource(R.string.field_name),
                    enabled, duplicate = duplicate, requiredMissing = showMissing,
                    modifier = Modifier.testTag("fieldName-${field.id}").focusRequester(nameFocus)
                        .onFocusChanged {
                            nameFocused = it.isFocused
                            onNameFocusChanged(it.isFocused)
                        }.textInputRegion(regions, field.id))
                if (duplicate) Text(stringResource(R.string.duplicate_name), color = colors.duplicate)
                if (showMissing) Text(stringResource(if (field.primary) R.string.primary_name_required else R.string.field_name_required),
                    color = colors.duplicate, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.field_type), style = MaterialTheme.typography.labelMedium)
                        DraftSelector(stringResource(field.type.labelResource()), FieldType.entries.map { it to stringResource(it.labelResource()) },
                            enabled && !field.primary, { onChange(field.copy(type = it)) }, Modifier.fillMaxWidth())
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.field_sortable), style = MaterialTheme.typography.labelMedium)
                        val yes = stringResource(R.string.choice_yes); val no = stringResource(R.string.choice_no)
                        DraftSelector(if (field.sortable) yes else no, listOf(true to yes, false to no),
                            enabled && !field.primary, { onChange(field.copy(sortable = it)) }, Modifier.fillMaxWidth())
                    }
                }
            }
            if (field.type == FieldType.RATING) {
                RatingListButton(stringResource(R.string.rating_scale_count, field.ratingLabels.size),
                    { focus.clearFocus(); keyboard?.hide(); ratingDialog = true }, Modifier.fillMaxWidth(), enabled = enabled)
            }
        }
    }
    if (ratingDialog) RatingScaleDialog(field.ratingLabels, onClose = { ratingDialog = false }, onConfirm = {
        onChange(field.copy(ratingLabels = it)); ratingDialog = false
    })
}

@Composable
private fun SmallAction(symbol: String, description: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.size(48.dp).testTag(tag).semantics { contentDescription = description }) {
        Text(symbol, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun <T> DraftSelector(label: String, choices: List<Pair<T, String>>, enabled: Boolean,
    onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Box(modifier) {
        RatingListButton(label, { focus.clearFocus(); keyboard?.hide(); expanded = true }, Modifier.fillMaxWidth(), enabled = enabled)
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            choices.forEach { (value, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { expanded = false; onSelect(value) }) }
        }
    }
}

@Composable
private fun RatingScaleDialog(original: List<String>, onClose: () -> Unit, onConfirm: (List<String>) -> Unit) {
    var text by rememberSaveable { mutableStateOf(original.joinToString("\n")) }
    val labels = text.lines().map(String::trim).filter(String::isNotEmpty)
    val valid = validRatingLabels(labels)
    val regions = remember { TextInputRegions() }
    AlertDialog(onDismissRequest = onClose, modifier = Modifier.clearTextFocusOnOutsideTap(regions), title = { Text(stringResource(R.string.rating_scale)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ClearFocusOnKeyboardDismiss()
            Text(stringResource(R.string.rating_scale_instructions))
            OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth().testTag("ratingLabels").textInputRegion(regions, "ratingLabels"),
                minLines = 4, maxLines = 8, isError = !valid)
            if (!valid) Text(stringResource(R.string.rating_scale_invalid), color = RatingListTokens.colors.duplicate)
            TextButton(onClick = { text = CollectionRules.defaultRatings.joinToString("\n") }) { Text(stringResource(R.string.rating_scale_default)) }
        } },
        confirmButton = { TextButton(enabled = valid, onClick = { onConfirm(labels) }) { Text(stringResource(R.string.action_confirm)) } },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
}

fun FieldType.labelResource(): Int = when (this) {
    FieldType.TEXT -> R.string.type_text
    FieldType.LONG_TEXT -> R.string.type_long_text
    FieldType.NUMBER -> R.string.type_number
    FieldType.YEAR -> R.string.type_year
    FieldType.YEAR_PERIOD -> R.string.type_year_period
    FieldType.RATING -> R.string.type_rating
    FieldType.STATUS -> R.string.type_status
}
