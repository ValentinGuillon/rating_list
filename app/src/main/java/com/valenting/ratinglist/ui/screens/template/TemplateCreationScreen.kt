package com.valenting.ratinglist.ui.screens.template

import com.valenting.ratinglist.ui.components.EndOnFocusOutlinedTextField
import com.valenting.ratinglist.ui.components.DuplicateCollectionNotice
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontStyle
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.sync.SyncDraftChanged
import com.valenting.ratinglist.data.local.BrowseActionChanged
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.matchingCollectionNames
import com.valenting.ratinglist.data.local.templateEditRules
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.ClearFocusOnKeyboardDismiss
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.ScreenBottomBar
import com.valenting.ratinglist.ui.components.ScreenTopBar
import com.valenting.ratinglist.ui.components.SavedEditorNavigation
import com.valenting.ratinglist.ui.components.EDITOR_LOG_TAG
import com.valenting.ratinglist.ui.components.TextInputRegions
import com.valenting.ratinglist.ui.components.clearTextFocusOnOutsideTap
import com.valenting.ratinglist.ui.components.focusPreservingRegion
import com.valenting.ratinglist.ui.components.textInputRegion
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest

private val TemplateStringListSaver = listSaver<List<String>, String>(save = { it }, restore = { it.toList() })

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
    editing: CollectionSnapshot? = null,
) {
    val defaultName = stringResource(R.string.field_default_name)
    val defaultRating = stringResource(R.string.field_default_rating)
    // Freeze both initial labels so a configuration/language change cannot make a draft dirty.
    val initialName = rememberSaveable { defaultName }
    val initialRating = rememberSaveable { defaultRating }
    val editRules = remember(editing) { editing?.templateEditRules() }
    val initial = remember(initialName, initialRating, editing) {
        if (editing == null) TemplateCreationDraft.initial(initialName, initialRating)
        else requireNotNull(editRules).initial(editing.collection.name, editing.collection.secondaryFieldId)
    }
    var draft by rememberSaveable(stateSaver = DraftSaver) { mutableStateOf(initial) }
    var moveTrace by rememberSaveable(stateSaver = TemplateStringListSaver) { mutableStateOf<List<String>>(emptyList()) }
    fun stageDraft(next: TemplateCreationDraft, movedId: String? = null) {
        if (editRules != null) {
            val trace = recordFieldMove(moveTrace, draft.fields.map { it.id }, next.fields.map { it.id }, movedId)
            if (trace != moveTrace) moveTrace = trace.toList()
        }
        draft = next
    }
    var discardDialog by rememberSaveable { mutableStateOf(false) }
    var archivePromptId by rememberSaveable { mutableStateOf<String?>(null) }
    var ignoredArchives by rememberSaveable(stateSaver = TemplateStringListSaver) { mutableStateOf<List<String>>(emptyList()) }
    var duplicateDialog by rememberSaveable { mutableStateOf(false) }
    var duplicateCollectionDialog by rememberSaveable { mutableStateOf(false) }
    val restoreDialog = archivePromptId != null
    var saveChangesDialog by rememberSaveable { mutableStateOf(false) }
    var archivesOpen by rememberSaveable { mutableStateOf(false) }
    var removalId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteFieldId by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Persist the committed identity separately from a manual departure. If
    // navigation fails or the Activity recreates, never write this draft twice.
    var committedId by rememberSaveable { mutableStateOf<String?>(null) }
    var leavingManually by remember { mutableStateOf(false) }
    fun isLeaving() = leavingManually || committedId != null
    val leaving = isLeaving()
    var failed by remember { mutableStateOf(false) }
    var staleDraft by remember { mutableStateOf(false) }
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
    val matchingCollections = collections.matchingCollectionNames(draft.name, editing?.collection?.id,
        initial.name.takeIf { editing != null })
    fun archiveKey(id: String): String? {
        val name = if (id == COLLECTION_NAME_ID) draft.name else draft.fields.firstOrNull { it.id == id }?.name ?: return null
        return nameKeyOrNull(name)?.let { "$id\u0000$it" }
    }
    fun ignored(id: String) = archiveKey(id)?.let { it in ignoredArchives } == true
    val duplicateCollections = matchingCollections.filter { !it.archived || editing != null || ignored(COLLECTION_NAME_ID) }
    val hasCollectionDuplicate = duplicateCollections.isNotEmpty()
    val hasArchivedNameDuplicate = duplicateCollections.any { it.archived }
    val collectionArchives = matchingCollections.filter { it.archived && editing == null && !ignored(COLLECTION_NAME_ID) }
    val archivedDuplicate = collectionArchives.isNotEmpty()
    val resolvedFields = editRules?.resolve(draft).orEmpty().associateBy { it.draftId }
    val availableArchives = editRules?.archiveCandidates(draft).orEmpty()
    val fieldArchives = draft.fields.associate { f -> f.id to
        if (ignored(f.id)) emptyList() else editRules?.matchingArchives(draft, f.id).orEmpty() }
    fun hasArchiveMatch(id: String): Boolean {
        if (ignored(id)) return false
        return if (id == COLLECTION_NAME_ID) collectionArchives.isNotEmpty()
        else editRules?.matchingArchives(draft, id).orEmpty().isNotEmpty()
    }
    val duplicateGroups = draft.newDuplicateGroups(initial.takeIf { editing != null })
    val draftValid = editRules?.isValid(draft) ?: draft.isValid()
    val changes = remember(editRules, initial, draft, draftValid, moveTrace) {
        if (editRules != null && draftValid) editRules.changes(initial, draft, moveTrace) else emptyList()
    }
    val hasChanges = if (editRules != null && draftValid) changes.isNotEmpty() else draft != initial
    val fieldDialogOpen = archivesOpen || removalId != null || deleteFieldId != null || saveChangesDialog || duplicateDialog || duplicateCollectionDialog
    val missingFields = draft.fields.filter { nameKeyOrNull(it.name) == null }
    val collectionMissing = collectionKey == null
    val controlsEnabled = !busy && !leaving
    val revealFeedback = controlsEnabled && !discardDialog && !saveChangesDialog && !duplicateCollectionDialog
    val showCollectionMissing = collectionMissing && feedback.showsRequiredError(COLLECTION_NAME_ID)
    val checkedMissing = missingFields.filter { feedback.showsRequiredError(it.id) }
    val allNameIds = listOf(COLLECTION_NAME_ID) + draft.fields.map { it.id }
    val canConfirm = controlsEnabled && draftValid
    val hiddenMissing = (collectionMissing && !showCollectionMissing) ||
        missingFields.any { !feedback.showsRequiredError(it.id) }
    val validation = if (!revealFeedback) null else when {
        checkedMissing.any { it.primary } -> R.string.primary_name_required
        showCollectionMissing -> R.string.collection_name_required
        checkedMissing.isNotEmpty() -> R.string.field_name_required
        !draftValid && !hiddenMissing -> R.string.template_invalid
        else -> null
    }
    val canAttemptConfirm = if (editing == null) controlsEnabled && (draftValid || archivedDuplicate)
        else controlsEnabled && (canConfirm || hiddenMissing || archivedDuplicate || fieldArchives.values.any { it.isNotEmpty() })
    // Ignore applies to the current normalized name only. Editing it resets the decision.
    fun resetIgnoreOnChange(id: String, previous: String, next: String) {
        if (nameKeyOrNull(previous) != nameKeyOrNull(next)) {
            ignoredArchives = ignoredArchives.filterNot { it.startsWith("$id\u0000") }
        }
    }
    ClearFocusOnKeyboardDismiss(enabled = controlsEnabled && !discardDialog && !restoreDialog && !fieldDialogOpen &&
        pendingFocusId == null && focusReadyId == null, focusSessionKey = feedback.focusedId)

    fun clearTextFocus() {
        pendingFocusId = null
        focusReadyId = null
        focus.clearFocus()
        keyboard?.hide()
    }
    fun nameFocusChanged(id: String, focused: Boolean) {
        val previous = feedback.focusedId
        feedback = feedback.focusChanged(id, focused)
        val blurred = previous?.takeIf { it != feedback.focusedId }
        if (blurred != null && !busy && !leaving && !discardDialog && !archivesOpen && removalId == null &&
            deleteFieldId == null && !saveChangesDialog && !duplicateDialog && !duplicateCollectionDialog && archivePromptId == null && hasArchiveMatch(blurred)) {
            archivePromptId = blurred
            pendingFocusId = null
            focusReadyId = null
            keyboard?.hide()
        }
    }

    // The Add action schedules the scroll with the draft insertion. Wait for the
    // actual keyed row to be laid out, not merely for the item count to change.
    // Avoid a suspending scrollToItem here: competing IME relocation can cancel
    // that scroll and leave the focus handoff unfinished.
    LaunchedEffect(pendingFocusId, draft.fields.size) {
        val id = pendingFocusId ?: return@LaunchedEffect
        val index = draft.fields.indexOfFirst { it.id == id }
        if (index < 0) {
            pendingFocusId = null
            focusReadyId = null
            return@LaunchedEffect
        }
        val visible = withTimeoutOrNull(2.seconds) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == id } }.first { it }
        } == true
        if (pendingFocusId == id) {
            focusReadyId = if (visible) id else null
            pendingFocusId = null
        }
    }

    // If the target row is recycled before its own effect can complete, the
    // handoff must still expire rather than disabling keyboard dismissal forever.
    LaunchedEffect(focusReadyId) {
        val id = focusReadyId ?: return@LaunchedEffect
        delay(2.seconds)
        if (focusReadyId == id) focusReadyId = null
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
        stageDraft(next, id)
        if (offset != null && newIndex >= 1) {
            // The collection name and both field selectors occupy the first three items.
            // A positive scroll offset moves the item upwards.
            listState.requestScrollToItem(newIndex + 3, -offset)
        }
    }

    fun leaveEditor() {
        leavingManually = true
        clearTextFocus()
        onBack()
    }
    fun requestBack() {
        if (busy || isLeaving()) return
        if (hasChanges) {
            // Suppress validation before blurring; keep it suppressed while the
            // discard question is open. Keep editing restores normal feedback.
            discardDialog = true
            clearTextFocus()
        } else leaveEditor()
    }
    fun save(restoreId: String? = null) {
        if (busy || isLeaving() || (restoreId == null && !canConfirm)) return
        busy = true
        failed = false
        clearTextFocus()
        val staged = draft
        scope.launch(Dispatchers.Main.immediate) {
            try {
                committedId = if (restoreId != null) { onRestore(restoreId); restoreId } else onCreate(staged)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e(EDITOR_LOG_TAG, "Template database save failed", e)
                staleDraft = e is SyncDraftChanged || e is BrowseActionChanged
                failed = true
            } finally { busy = false }
        }
    }
    fun finishConfirmation() {
        if (editing != null) {
            if (!hasChanges) leaveEditor()
            else { saveChangesDialog = true; clearTextFocus() }
        } else if (hasCollectionDuplicate) { duplicateCollectionDialog = true; clearTextFocus() }
        else save()
    }
    fun confirm() {
        if (busy || isLeaving() || archivePromptId != null) return
        // The confirmation path must also resolve pending matches even if the IME has not blurred.
        val pending = allNameIds.firstOrNull(::hasArchiveMatch)
        if (pending != null) { archivePromptId = pending; clearTextFocus(); return }
        feedback = feedback.checkAll(allNameIds)
        if (!canConfirm) { clearTextFocus(); return }
        if (duplicateGroups.isNotEmpty()) { duplicateDialog = true; clearTextFocus() }
        else finishConfirmation()
    }
    fun removeField(id: String, action: FieldRemoval) {
        val rules = editRules ?: return
        stageDraft(if (draft.fields.any { it.id == id }) rules.remove(draft, id, action)
            else if (action == FieldRemoval.DELETE) rules.deleteArchived(draft, id) else draft)
        feedback = feedback.forget(id)
    }
    BackHandler(enabled = !discardDialog && !restoreDialog && !fieldDialogOpen) {
        // Usually the IME consumes the first Back itself. Guard the case where
        // the screen receives Back while the keyboard is still visible.
        if (ime.getBottom(density) > 0) clearTextFocus() else requestBack()
    }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding()
        .clearTextFocusOnOutsideTap(regions, enabled = controlsEnabled && !discardDialog && !restoreDialog && !fieldDialogOpen,
            onDismiss = ::clearTextFocus)) {
        ScreenTopBar(onBack = ::requestBack, backEnabled = controlsEnabled)
        RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("templateFields"), state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "collection-name") {
                LaunchedEffect(Unit) {
                    if (editing == null && !initialFocusRequested && controlsEnabled) {
                        withFrameNanos { }
                        collectionNameFocus.requestFocus()
                        keyboard?.show()
                        initialFocusRequested = true
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DraftTextField(draft.name, { resetIgnoreOnChange(COLLECTION_NAME_ID, draft.name, it); draft = draft.copy(name = it) },
                        stringResource(R.string.collection_name), enabled = controlsEnabled,
                        archived = revealFeedback && archivedDuplicate,
                        duplicate = revealFeedback && hasCollectionDuplicate,
                        requiredMissing = revealFeedback && showCollectionMissing,
                        modifier = Modifier.testTag("collectionName").focusRequester(collectionNameFocus)
                            .onFocusChanged { nameFocusChanged(COLLECTION_NAME_ID, it.isFocused) }
                            .textInputRegion(regions, COLLECTION_NAME_ID))
                    if (revealFeedback && hasCollectionDuplicate) Text(stringResource(R.string.collection_name_duplicate), color = colors.duplicateWarning)
                    if (revealFeedback && hasArchivedNameDuplicate) Text(stringResource(R.string.collection_name_archived_duplicate),
                        color = colors.duplicateWarning, style = MaterialTheme.typography.bodySmall)
                    if (revealFeedback && showCollectionMissing) Text(stringResource(R.string.collection_name_required), color = colors.duplicate,
                        style = MaterialTheme.typography.bodySmall)
                    if (revealFeedback && archivedDuplicate) Text(stringResource(R.string.archived_collection_match), color = colors.archive)
                }
            }
            run {
                item(key = "primary-selector") {
                    val available = draft.fields.filter { it.type in FieldType.selectable }
                    val labels = available.map { f ->
                        val position = draft.fields.indexOfFirst { it.id == f.id } + 1
                        val name = f.name.ifBlank { stringResource(R.string.unnamed_field, position) }
                        f.id to if (draft.fields.count { nameKeyOrNull(it.name) == nameKeyOrNull(f.name) } > 1 && f.name.isNotBlank())
                            stringResource(R.string.duplicate_field_item, position, name, stringResource(f.type.labelResource())) else name
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.primary_field), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).testTag("primarySelectorLabel"))
                        DraftSelector(label = labels.first { it.first == draft.fields.single { f -> f.primary }.id }.second,
                            choices = labels, enabled = controlsEnabled,
                            onSelect = { stageDraft(draft.selectPrimary(it), it) }, modifier = Modifier.weight(1f).testTag("primarySelection"),
                            optionTagPrefix = "primaryOption")
                    }
                }
                item(key = "secondary") {
                    val available = draft.fields.filterNot { it.primary }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.preview_secondary_field), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        val labels = available.mapIndexed { i, f ->
                            val name = f.name.ifBlank { stringResource(R.string.unnamed_field, i + 2) }
                            f.id to if (draft.fields.count { nameKeyOrNull(it.name) == nameKeyOrNull(f.name) } > 1 && f.name.isNotBlank())
                                stringResource(R.string.duplicate_field_item, i + 2, name, stringResource(f.type.labelResource())) else name
                        }
                        DraftSelector(
                            label = labels.firstOrNull { it.first == draft.secondaryId }?.second ?: stringResource(R.string.no_secondary_field),
                            choices = listOf(null to stringResource(R.string.no_secondary_field)) + labels, enabled = controlsEnabled,
                            onSelect = { draft = draft.copy(secondaryId = it) }, modifier = Modifier.weight(1f).testTag("secondaryPreview"))
                    }
                }
                itemsIndexed(draft.fields, key = { _, field -> field.id }) { index, field ->
                    val resolved = resolvedFields[field.id]
                    val stored = resolved?.stored
                    val display = resolved?.field ?: field
                    CreationFieldRow(display, index, draft.fields.size, controlsEnabled,
                        stored = stored, recovering = resolved?.recovering == true, typeLocked = stored != null,
                        showRecovery = revealFeedback && (resolved?.recovering == true || fieldArchives[field.id].orEmpty().isNotEmpty()),
                        showMissing = revealFeedback && checkedMissing.any { it.id == field.id },
                        listState = listState, regions = regions, onNameFocusChanged = { nameFocusChanged(field.id, it) },
                        requestNameFocus = focusReadyId == field.id,
                        relocateFocusedControls = pendingFocusId == null && (focusReadyId == null || focusReadyId == field.id),
                        onNameFocusHandled = { if (focusReadyId == field.id) focusReadyId = null },
                        onChange = { changed ->
                            resetIgnoreOnChange(field.id, field.name, changed.name)
                            draft = draft.replace(changed)
                        },
                        onMove = { delta -> moveField(field.id, delta) },
                        onRemove = {
                            if (editRules != null && editRules.stored(field.id) != null) removalId = field.id
                            else { feedback = feedback.forget(field.id); stageDraft(draft.remove(field.id)) }
                            clearTextFocus()
                        })
                }

            }
        }
        run {
            Surface(color = colors.bar, contentColor = colors.text) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (availableArchives.isNotEmpty()) RatingListButton(stringResource(R.string.action_archives),
                    { archivesOpen = true; clearTextFocus() }, Modifier.weight(1f).testTag("fieldArchives"), enabled = controlsEnabled)
                RatingListButton(stringResource(R.string.action_add_field), enabled = controlsEnabled,
                    onClick = {
                        // This is a focus transfer, not a dismissal. Keep the existing
                        // input session until the new lazy row can receive focus; the
                        // old name is checked naturally when focus moves away.
                        val next = draft.add()
                        pendingFocusId = next.fields.last().id
                        focusReadyId = null
                        stageDraft(next)
                        // Apply the target index in the same remeasure as the new row.
                        // The collection name and both field selectors occupy three items.
                        listState.requestScrollToItem(next.fields.lastIndex + 3)
                    }, modifier = Modifier.weight(1f)
                        .testTag("addField").focusPreservingRegion(regions, ADD_FIELD_FOCUS_REGION))
                }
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
                ::confirm, Modifier.weight(1f).testTag("templateConfirm"), primary = true, enabled = canAttemptConfirm)
        }
    }
    if (discardDialog) AlertDialog(onDismissRequest = { discardDialog = false },
        title = { Text(stringResource(R.string.discard_title)) }, text = { Text(stringResource(R.string.discard_message)) },
        confirmButton = { RatingListDialogButton(onClick = { leavingManually = true; discardDialog = false; leaveEditor() }) { Text(stringResource(R.string.action_discard)) } },
        dismissButton = { RatingListDialogButton(onClick = { discardDialog = false }) { Text(stringResource(R.string.action_keep_editing)) } })
    // A name match only offers a choice; restoration always uses an explicit stored ID.
    val prompt = archivePromptId
    if (prompt != null) {
        val collectionPrompt = prompt == COLLECTION_NAME_ID
        val candidates = if (collectionPrompt) collectionArchives else emptyList()
        val archivedFields = if (collectionPrompt) emptyList() else fieldArchives[prompt].orEmpty()
        if (candidates.isEmpty() && archivedFields.isEmpty()) LaunchedEffect(prompt) { archivePromptId = null }
        else AlertDialog(onDismissRequest = { archivePromptId = null },
            title = { Text(stringResource(if (collectionPrompt) R.string.restore_collection_title else R.string.restore_field_title)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (collectionPrompt) R.string.restore_collection_choice else R.string.restore_field_choice))
                RatingListLazyColumn(Modifier.heightIn(max = 280.dp).testTag("archiveMatchList"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(candidates, key = { _, item -> item.id }) { index, item ->
                        Text("${index + 1}. ${item.name}", style = MaterialTheme.typography.titleSmall)
                        Text(pluralStringResource(R.plurals.card_count, item.cardCount, item.cardCount))
                        RatingListButton(stringResource(R.string.action_restore), onClick = {
                            archivePromptId = null; save(item.id)
                        }, modifier = Modifier.fillMaxWidth().testTag("restoreCollection-${item.id}"))
                    }
                    itemsIndexed(archivedFields, key = { _, item -> item.field.id }) { index, item ->
                        Text(stringResource(R.string.duplicate_field_item, index + 1, item.field.name,
                            stringResource(item.field.type.labelResource())), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.field_value_count, item.valueCount))
                        RatingListButton(stringResource(R.string.action_restore), onClick = {
                            stageDraft(requireNotNull(editRules).restoreInto(draft, prompt, item.field.id))
                            feedback = feedback.forget(prompt)
                            archivePromptId = null
                        }, modifier = Modifier.fillMaxWidth().testTag("restoreMatchedField-${item.field.id}"))
                    }
                }
            } },
            confirmButton = { RatingListDialogButton(onClick = {
                archiveKey(prompt)?.let { ignoredArchives = ignoredArchives + it }
                archivePromptId = null
            }, modifier = Modifier.testTag("ignoreArchiveMatch")) { Text(stringResource(R.string.action_ignore)) } },
            dismissButton = { RatingListDialogButton(onClick = { archivePromptId = null }) { Text(stringResource(R.string.action_cancel)) } })
    }
    if (duplicateDialog) AlertDialog(onDismissRequest = { duplicateDialog = false },
        title = { Text(stringResource(R.string.duplicate_fields_title)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.duplicate_fields_message))
            RatingListLazyColumn(Modifier.heightIn(max = 300.dp).testTag("duplicateFieldList"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(duplicateGroups.flatten(), key = { _, f -> f.id }) { _, f ->
                    Text(stringResource(R.string.duplicate_field_item, draft.fields.indexOfFirst { it.id == f.id } + 1,
                        f.name.trim(), stringResource(f.type.labelResource())))
                    if (!f.primary) RatingListButton(stringResource(R.string.action_remove_field), onClick = {
                        duplicateDialog = false
                        if (editRules?.stored(f.id) != null) removalId = f.id
                        else { stageDraft(draft.remove(f.id)); feedback = feedback.forget(f.id) }
                    }, modifier = Modifier.fillMaxWidth().testTag("removeDuplicate-${f.id}"))
                }
            }
        } }, confirmButton = { RatingListDialogButton(onClick = {
            duplicateDialog = false; finishConfirmation()
        }, modifier = Modifier.testTag("keepDuplicateFields")) { Text(stringResource(R.string.action_keep_fields)) } },
        dismissButton = { RatingListDialogButton(onClick = { duplicateDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (duplicateCollectionDialog) AlertDialog(onDismissRequest = { duplicateCollectionDialog = false },
        title = { Text(stringResource(R.string.duplicate_collection_title), color = colors.duplicateWarning) },
        text = { DuplicateCollectionNotice(duplicateCollections) },
        confirmButton = { RatingListDialogButton(onClick = { duplicateCollectionDialog = false; save() },
            modifier = Modifier.testTag("confirmDuplicateCollection")) { Text(stringResource(R.string.action_create_anyway)) } },
        dismissButton = { RatingListDialogButton(onClick = { duplicateCollectionDialog = false }) { Text(stringResource(R.string.action_keep_editing)) } })
    if (saveChangesDialog) AlertDialog(onDismissRequest = { saveChangesDialog = false },
        title = { Text(stringResource(R.string.confirm_template_changes_title)) },
        text = {
            val comparison = remember(editRules, initial, draft, changes) {
                requireNotNull(editRules).comparison(initial, draft, changes)
            }
            TemplateChangeSummary(comparison, duplicateCollections)
        }, confirmButton = {
            RatingListDialogButton(onClick = { saveChangesDialog = false; save() }, modifier = Modifier.testTag("confirmTemplateChanges")) {
                Text(stringResource(R.string.action_confirm))
            }
        }, dismissButton = {
            RatingListDialogButton(onClick = { saveChangesDialog = false }, modifier = Modifier.testTag("cancelTemplateChanges")) {
                Text(stringResource(R.string.action_cancel))
            }
        })
    val removal = removalId?.let { editRules?.stored(it) }
    if (removal != null) AlertDialog(onDismissRequest = { removalId = null },
        title = { Text(stringResource(R.string.action_remove_field)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.field_identity, draft.fields.firstOrNull { it.id == removal.field.id }?.name ?: removal.field.name),
                style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.field_value_count, removal.valueCount),
                style = MaterialTheme.typography.titleMedium, color = if (removal.valueCount > 0) colors.duplicate else colors.text)
            if (removal.valueCount > 0) Text(stringResource(R.string.archive_preserve_values), style = MaterialTheme.typography.bodyMedium)
            RatingListButton(stringResource(R.string.action_archive), {
                removalId = null; removeField(removal.field.id, FieldRemoval.ARCHIVE)
            }, Modifier.fillMaxWidth())
            RatingListButton(stringResource(R.string.action_delete_permanently), {
                removalId = null; deleteFieldId = removal.field.id
            }, Modifier.fillMaxWidth(), destructive = true)
        } }, confirmButton = { RatingListDialogButton(onClick = { removalId = null }) { Text(stringResource(R.string.action_cancel)) } })
    if (archivesOpen && deleteFieldId == null) AlertDialog(onDismissRequest = { archivesOpen = false },
        title = { Text(stringResource(R.string.archived_fields)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (availableArchives.isEmpty()) Text(stringResource(R.string.field_archives_empty))
            else RatingListLazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(availableArchives, key = { _, f -> f.field.id }) { _, archived ->
                    Surface(color = colors.input, shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(archived.field.name, style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(archived.field.type.labelResource()), style = MaterialTheme.typography.bodySmall)
                            Text(stringResource(R.string.field_value_count, archived.valueCount))
                            RatingListButton(stringResource(R.string.action_restore), {
                                stageDraft(requireNotNull(editRules).restore(draft, archived.field.id))
                            }, Modifier.fillMaxWidth())
                            RatingListButton(stringResource(R.string.action_delete_permanently), {
                                deleteFieldId = archived.field.id
                            }, Modifier.fillMaxWidth(), destructive = true)
                        }
                    }
                }
            }
        } }, confirmButton = { RatingListDialogButton(onClick = { archivesOpen = false }) { Text(stringResource(R.string.action_close)) } })
    val deleting = deleteFieldId?.let { editRules?.stored(it) }
    if (deleting != null) AlertDialog(onDismissRequest = { deleteFieldId = null },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = { Text(stringResource(R.string.delete_field_message, deleting.field.name, deleting.valueCount)) },
        confirmButton = { RatingListDialogButton(onClick = { deleteFieldId = null; removeField(deleting.field.id, FieldRemoval.DELETE) }) {
            Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate)
        } }, dismissButton = { RatingListDialogButton(onClick = { deleteFieldId = null }) { Text(stringResource(R.string.action_cancel)) } })
    SavedEditorNavigation(committedId != null, committedId, { onSaved(requireNotNull(it)) }, onBack)
    if (failed) AlertDialog(onDismissRequest = { failed = false },
        title = { Text(stringResource(if (staleDraft) R.string.sync_stale_draft_title else R.string.save_error_title)) },
        text = { Text(stringResource(if (staleDraft) R.string.sync_stale_draft_message else R.string.save_error_message)) },
        confirmButton = { RatingListDialogButton(onClick = { failed = false }) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun DraftTextField(value: String, onChange: (String) -> Unit, label: String,
    enabled: Boolean, modifier: Modifier = Modifier, archived: Boolean = false, duplicate: Boolean = false,
    requiredMissing: Boolean = false) {
    val colors = RatingListTokens.colors
    val invalid = requiredMissing
    val border = when { invalid -> colors.duplicate; archived -> colors.archive; duplicate -> colors.duplicateWarning; else -> colors.border }
    EndOnFocusOutlinedTextField(value, onChange, modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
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
private fun CreationFieldRow(field: CreationField, index: Int, count: Int,
    enabled: Boolean, showMissing: Boolean, listState: LazyListState,
    stored: StoredTemplateField? = null, recovering: Boolean = false, typeLocked: Boolean = false, showRecovery: Boolean = false,
    regions: TextInputRegions, onNameFocusChanged: (Boolean) -> Unit,
    requestNameFocus: Boolean, relocateFocusedControls: Boolean, onNameFocusHandled: () -> Unit,
    onChange: (CreationField) -> Unit, onMove: (Int) -> Unit, onRemove: () -> Unit) {
    val colors = RatingListTokens.colors
    var choiceDialog by rememberSaveable { mutableStateOf(false) }
    val nameFocus = remember(field.id) { FocusRequester() }
    val controlsRequester = remember(field.id) { BringIntoViewRequester() }
    var nameFocused by remember(field.id) { mutableStateOf(false) }
    var controlsHeight by remember(field.id) { mutableIntStateOf(0) }
    // React to the actual scroll viewport, including IME animation and validation bars.
    // Do not observe scroll offsets: the user remains free to scroll while editing.
    LaunchedEffect(nameFocused, relocateFocusedControls, listState, controlsRequester) {
        if (nameFocused && relocateFocusedControls) {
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
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(requestNameFocus, enabled) {
        if (!requestNameFocus || !enabled) return@LaunchedEffect
        // The lazy row may have just been attached while the previous input's
        // relocation or focus exit is still being processed. Verify the actual
        // focus callback, retrying on a bounded number of frames if necessary.
        repeat(8) {
            withFrameNanos { }
            if (!nameFocused) nameFocus.requestFocus()
            if (nameFocused) {
                // Normally the existing keyboard remains open. If the lazy-list
                // handoff did close it, request it once for the new focused input.
                if (ime.getBottom(density) == 0) keyboard?.show()
                onNameFocusHandled()
                return@LaunchedEffect
            }
        }
        // Do not leave keyboard-dismiss observation disabled indefinitely if
        // the platform declines focus (for example during a window transition).
        onNameFocusHandled()
    }
    Surface(color = colors.input, shape = MaterialTheme.shapes.large, contentColor = colors.text) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (field.primary) Text(stringResource(R.string.primary_field),
                    style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                else Spacer(Modifier.weight(1f))
                if (!field.primary) {
                    SmallAction(R.drawable.ic_sort_up, stringResource(R.string.action_move_up), enabled && index > 1,
                        "fieldMoveUp-${field.id}") { onMove(-1) }
                    SmallAction(R.drawable.ic_sort_down, stringResource(R.string.action_move_down), enabled && index < count - 1,
                        "fieldMoveDown-${field.id}") { onMove(1) }
                    SmallAction(R.drawable.ic_close, stringResource(R.string.action_remove_field), enabled,
                        "fieldRemove-${field.id}", onRemove)
                }
            }
            // The relocation target excludes the header and optional choices button,
            // so the required name and the two selectors fit even above a tall keyboard.
            Column(
                Modifier.fillMaxWidth().bringIntoViewRequester(controlsRequester)
                    .onSizeChanged { controlsHeight = it.height }
                    .testTag("fieldControls-${field.id}"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DraftTextField(field.name, { onChange(field.copy(name = it)) }, stringResource(R.string.field_name),
                    enabled, archived = showRecovery, requiredMissing = showMissing,
                    modifier = Modifier.testTag("fieldName-${field.id}").focusRequester(nameFocus)
                        .onFocusChanged {
                            nameFocused = it.isFocused
                            onNameFocusChanged(it.isFocused)
                        }.textInputRegion(regions, field.id))
                if (showRecovery) Text(stringResource(if (recovering) R.string.restored_field_pending else R.string.archived_field_match), color = colors.archive, style = MaterialTheme.typography.bodySmall)
                if (showMissing) Text(stringResource(if (field.primary) R.string.primary_name_required else R.string.field_name_required),
                    color = colors.duplicate, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.field_type), style = MaterialTheme.typography.labelMedium)
                        DraftSelector(stringResource(field.type.labelResource()), FieldType.selectable.map { it to stringResource(it.labelResource()) },
                            enabled && !typeLocked, { onChange(field.copy(type = it)) }, Modifier.fillMaxWidth().testTag("fieldType-${field.id}"))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.field_sortable), style = MaterialTheme.typography.labelMedium)
                        val yes = stringResource(R.string.choice_yes); val no = stringResource(R.string.choice_no)
                        RatingListButton(if (field.sortable) yes else no,
                            onClick = { focus.clearFocus(); keyboard?.hide(); onChange(field.copy(sortable = !field.sortable)) },
                            modifier = Modifier.fillMaxWidth().testTag("fieldSortable-${field.id}"),
                            enabled = enabled && !field.primary)
                    }
                }
            }
            if (field.type == FieldType.CHOICE) {
                val count = field.choiceEdit?.options?.size ?: field.choiceLabels.count { nameKeyOrNull(it) != null }
                RatingListButton(stringResource(R.string.choice_scale_count, count),
                    { focus.clearFocus(); keyboard?.hide(); choiceDialog = true }, Modifier.fillMaxWidth(), enabled = enabled)
            }
        }
    }
    if (choiceDialog) {
        val edit = field.choiceEdit
        if (stored != null && edit != null) ExistingChoiceScaleDialog(edit, requireNotNull(stored.field.choiceEdit), stored.optionUsage,
            onClose = { choiceDialog = false }, onConfirm = { onChange(field.copy(choiceEdit = it)); choiceDialog = false })
        else {
            // Temporary identities are local to the unsaved scale. Only the ordered
            // labels are returned, so the creation path never stores choiceEdit IDs.
            val initialScale = remember(field.id, field.choiceLabels) {
                ChoiceScaleEdit(field.choiceLabels.map { ChoiceOption(CollectionRules.newId(), it) })
            }
            ExistingChoiceScaleDialog(initialScale, ChoiceScaleEdit(emptyList()), emptyMap(),
                newScale = true, onClose = { choiceDialog = false }, onConfirm = {
                    onChange(field.copy(choiceLabels = it.options.map { option -> option.label.trim() })); choiceDialog = false
                })
        }
    }
}

@Composable
private fun SmallAction(@DrawableRes icon: Int, description: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.size(48.dp).testTag(tag).semantics { contentDescription = description }) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun <T> DraftSelector(label: String, choices: List<Pair<T, String>>, enabled: Boolean,
    onSelect: (T) -> Unit, modifier: Modifier = Modifier, optionTagPrefix: String? = null) {
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Box(modifier) {
        RatingListButton(label, { focus.clearFocus(); keyboard?.hide(); expanded = true }, Modifier.fillMaxWidth(), enabled = enabled)
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            choices.forEach { (value, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { expanded = false; onSelect(value) },
                modifier = if (optionTagPrefix != null) Modifier.testTag("$optionTagPrefix-$value") else Modifier) }
        }
    }
}

fun FieldType.labelResource(): Int = when (this) {
    FieldType.TEXT -> R.string.type_text
    FieldType.LONG_TEXT -> R.string.type_long_text
    FieldType.NUMBER -> R.string.type_number
    FieldType.YEAR -> R.string.type_year
    FieldType.MONTH_YEAR -> R.string.type_month_year
    FieldType.YEARS -> R.string.type_years
    FieldType.DATE -> R.string.type_date
    FieldType.DATES -> R.string.type_dates
    FieldType.YEAR_PERIOD -> R.string.type_year_period
    FieldType.PERIOD -> R.string.type_period
    FieldType.PERIODS -> R.string.type_periods
    FieldType.DURATION -> R.string.type_duration
    FieldType.CHOICE -> R.string.type_choice
    FieldType.TAGS -> R.string.type_tags
    FieldType.IMAGES -> R.string.type_images
}
