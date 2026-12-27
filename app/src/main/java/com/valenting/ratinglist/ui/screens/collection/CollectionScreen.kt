package com.valenting.ratinglist.ui.screens.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyListState
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.local.activeFields
import com.valenting.ratinglist.data.local.browseCards
import com.valenting.ratinglist.data.local.sortValueCount
import com.valenting.ratinglist.data.local.sortField
import com.valenting.ratinglist.data.local.sortDescending
import com.valenting.ratinglist.data.local.sortFilterToken
import com.valenting.ratinglist.data.local.tagVocabulary
import com.valenting.ratinglist.data.local.rawValue
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.ChoiceOptionEntity
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.TagValues
import com.valenting.ratinglist.domain.isReverseSortMode
import com.valenting.ratinglist.domain.sortDescendingForMode
import com.valenting.ratinglist.domain.sortOrderIsDescending
import com.valenting.ratinglist.ui.screens.card.cardValueDisplay
import com.valenting.ratinglist.ui.screens.card.formatCardValue
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.template.labelResource
import com.valenting.ratinglist.ui.components.*
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Collection browser: a fixed control bar and a searchable, typed, sorted list. */
@Composable
fun CollectionScreen(snapshot: CollectionSnapshot, onBack: () -> Unit,
    onArchive: suspend () -> Unit, onDelete: suspend () -> Unit, onRemoved: () -> Unit,
    collections: List<CollectionSummary>, onEdit: () -> Unit,
    onRename: suspend (String) -> Unit, onRenamed: () -> Unit,
    onAddCard: () -> Unit = {}, onOpenCard: (String) -> Unit = {},
    query: String, onQueryChange: (String) -> Unit, listState: LazyListState,
    searchExpanded: Boolean, onSearchExpandedChange: (Boolean) -> Unit,
    onSort: suspend (String, Boolean, String?) -> Unit, onSorted: () -> Unit) {
    var menu by rememberSaveable { mutableStateOf(false) }
    var removeDialog by rememberSaveable { mutableStateOf(false) }
    var renameDialog by rememberSaveable { mutableStateOf(false) }
    var deleteDialog by rememberSaveable { mutableStateOf(false) }
    // A sort preference write must not switch the entire screen to disabled styling.
    // Keep destructive-operation busy state separate from the short sort write lock.
    var busy by remember { mutableStateOf(false) }
    var sortSaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val colors = RatingListTokens.colors
    val scope = rememberCoroutineScope()
    var sortDialog by rememberSaveable { mutableStateOf(false) }
    var pendingSort by remember { mutableStateOf<Triple<String, Boolean, String?>?>(null) }
    val fields = remember(snapshot) { snapshot.activeFields() }
    val storedSort = remember(snapshot) { snapshot.sortField() }
    val storedDescending = snapshot.sortDescending(storedSort)
    val storedFilter = snapshot.sortFilterToken(storedSort)
    val pending = pendingSort
    val sort = fields.firstOrNull { it.id == pending?.first && it.sortable } ?: storedSort
    val descending = pending?.second ?: storedDescending
    val sortType = FieldType.valueOf(sort.type)
    val reverseMode = sortType.isReverseSortMode(descending)
    val filter = if (pending != null) pending.third else storedFilter
    val choice = filter.takeIf { sortType == FieldType.CHOICE }
    val tags = if (sortType == FieldType.TAGS) TagValues.filterKeys(filter) else emptySet()
    val requireAllTags = sortType == FieldType.TAGS && TagValues.filterRequiresAll(filter)
    LaunchedEffect(storedSort.id, storedDescending, storedFilter, pendingSort) {
        if (pendingSort == Triple(storedSort.id, storedDescending, storedFilter)) pendingSort = null
    }
    val primary = fields.single { it.isPrimary }
    val resources = LocalResources.current
    val locale = resources.configuration.locales[0]
    val use24HourClock = LocalUse24HourClock.current
    val dayLabel = stringResource(R.string.date_component_day)
    val presentLabel = stringResource(R.string.period_present)
    val visibleCards = remember(snapshot, query, sort.id, descending, filter, resources, locale, use24HourClock, dayLabel, presentLabel) {
        snapshot.browseCards(query, sort, descending, choice, tags, requireAllTags) { raw ->
            formatCardValue(primary, raw, snapshot.choiceOptions, resources, locale, use24HourClock = use24HourClock, dayLabel = dayLabel, presentLabel = presentLabel)
        }
    }
    val filledCount = remember(snapshot, sort.id) { if (sort.isPrimary) null else snapshot.sortValueCount(sort) }
    val hasFilter = query.isNotBlank() || filter != null
    val resetAvailable = !sort.isPrimary || reverseMode || hasFilter
    val secondary = fields.firstOrNull { it.id == snapshot.collection.secondaryFieldId && !it.isPrimary }
    val sorting = sort.takeUnless { it.isPrimary || it.id == secondary?.id }
    val fullNoteSort = sortType == FieldType.LONG_TEXT
    val fullSecondaryNote = fullNoteSort && sort.id == secondary?.id
    val storedValues = remember(snapshot) { snapshot.values.associateBy { it.cardId to it.fieldId } }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val regions = remember { TextInputRegions() }
    val clearSearchDescription = stringResource(R.string.search_clear)
    val searchFocus = remember { FocusRequester() }
    var requestSearchFocus by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    // Focus only on explicit expansion, never when returning from Card View.
    LaunchedEffect(searchExpanded, requestSearchFocus) {
        if (searchExpanded && requestSearchFocus) {
            withFrameNanos { }
            searchFocus.requestFocus()
            requestSearchFocus = false
        }
    }
    // Do not collapse during initial focus acquisition. A nonblank query remains
    // visible after focus loss, including when returning from a card.
    LaunchedEffect(searchExpanded, requestSearchFocus, searchFocused, query) {
        if (searchExpanded && !requestSearchFocus && !searchFocused && query.isBlank()) {
            if (query.isNotEmpty()) onQueryChange("")
            onSearchExpandedChange(false)
        }
    }
    ClearFocusOnKeyboardDismiss(enabled = !requestSearchFocus, focusSessionKey = searchExpanded)
    fun dismissInput() { focus.clearFocus(); keyboard?.hide() }
    fun changeQuery(text: String) {
        if (text == query) return
        onQueryChange(text)
        listState.requestScrollToItem(0)
    }
    fun operationsLocked() = busy || sortSaving
    fun open(cardId: String) {
        if (operationsLocked()) return
        dismissInput()
        onOpenCard(cardId)
    }
    fun saveSort(id: String, reverse: Boolean, newFilter: String?, afterSave: () -> Unit = {}) {
        sortDialog = false
        if (operationsLocked()) return
        if (id == sort.id && reverse == descending && newFilter == filter) { afterSave(); return }
        sortSaving = true
        scope.launch {
            try {
                onSort(id, reverse, newFilter)
                pendingSort = Triple(id, reverse, newFilter)
                listState.requestScrollToItem(0)
                onSorted()
                afterSave()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { sortSaving = false }
        }
    }
    fun resetBrowsing() {
        if (operationsLocked()) return
        dismissInput()
        saveSort(primary.id, FieldType.valueOf(primary.type).sortDescendingForMode(false), null) {
            requestSearchFocus = false
            onQueryChange("")
            onSearchExpandedChange(false)
            listState.requestScrollToItem(0)
        }
    }
    fun remove(archive: Boolean) {
        if (operationsLocked()) return
        busy = true
        scope.launch {
            try {
                if (archive) onArchive() else onDelete()
                onRemoved()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    // Navigation and additional writes still wait for the in-flight preference save.
    // The enabled appearance of unrelated controls does not change during that write.
    BackHandler(enabled = busy || sortSaving) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .imePadding().clearTextFocusOnOutsideTap(regions)) {
        ScreenTopBar(title = snapshot.collection.name, onBack = {
            if (!operationsLocked()) { dismissInput(); onBack() }
        }, backEnabled = !busy) {
            Box {
                IconButton(onClick = {
                    if (!operationsLocked()) { dismissInput(); menu = true }
                }, enabled = !busy) {
                    Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.collection_menu))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_edit_template)) }, onClick = {
                        menu = false
                        if (!operationsLocked()) { onEdit() }
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_rename_collection)) }, onClick = {
                        menu = false
                        if (!operationsLocked()) { renameDialog = true }
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_remove_collection)) }, onClick = {
                        menu = false
                        if (!operationsLocked()) { removeDialog = true }
                    })
                }
            }
        }
        Surface(color = colors.bar, contentColor = colors.text) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        if (searchExpanded) {
                            dismissInput()
                            requestSearchFocus = false
                            changeQuery("")
                            onSearchExpandedChange(false)
                        } else {
                            requestSearchFocus = true
                            onSearchExpandedChange(true)
                        }
                    }, modifier = Modifier.testTag("toggleSearch").focusPreservingRegion(regions, "toggle-collection-search"),
                        enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_search),
                            stringResource(if (searchExpanded) R.string.search_close else R.string.search_hint))
                    }
                    val fieldName = if (fields.count { it.nameKey == sort.nameKey && it.sortable } > 1)
                        "${sort.position + 1}. ${sort.name}" else sort.name
                    val sortName = when {
                        tags.isNotEmpty() -> "$fieldName: ${pluralStringResource(R.plurals.tag_filter_count, tags.size, tags.size)} (${stringResource(if (requireAllTags) R.string.tag_filter_all_short else R.string.tag_filter_any_short)})"
                        choice != null -> "$fieldName: ${snapshot.choiceOptions.firstOrNull { it.id == choice && it.fieldId == sort.id }?.label.orEmpty()}"
                        else -> fieldName
                    }
                    RatingListButton(stringResource(R.string.sort_label, sortName),
                        { if (!operationsLocked()) { dismissInput(); sortDialog = true } },
                        Modifier.weight(1f).testTag("sortCards"), enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp))
                    val orderDescending = sortType.sortOrderIsDescending(descending)
                    val directionDescription = stringResource(if (orderDescending) R.string.sort_reverse else R.string.sort_forward)
                    val modeDescription = stringResource(if (reverseMode) R.string.sort_mode_reverse else R.string.sort_mode_default)
                    RatingListSquareButton(onClick = {
                        if (!operationsLocked()) { dismissInput(); saveSort(sort.id, !descending, filter) }
                    },
                        modifier = Modifier.testTag("sortDirection").semantics {
                            contentDescription = directionDescription
                            stateDescription = modeDescription
                        }, enabled = !busy) {
                        Icon(painterResource(if (orderDescending) R.drawable.ic_sort_up else R.drawable.ic_sort_down),
                            contentDescription = null,
                            modifier = Modifier.testTag(if (orderDescending) "sortArrowUp" else "sortArrowDown"))
                    }
                    RatingListSquareButton(onClick = {
                        visibleCards.randomOrNull()?.let { open(it.id) }
                    }, modifier = Modifier.testTag("randomCard"), enabled = !busy && visibleCards.isNotEmpty()) {
                        Icon(painterResource(R.drawable.ic_shuffle), stringResource(R.string.action_random))
                    }
                    RatingListSquareButton(onClick = ::resetBrowsing,
                        modifier = Modifier.testTag("resetBrowsing"), enabled = !busy && resetAvailable) {
                        Icon(painterResource(R.drawable.ic_reset), stringResource(R.string.action_reset_browsing))
                    }
                }
                if (searchExpanded) OutlinedTextField(query, ::changeQuery, Modifier.fillMaxWidth().testTag("searchCards")
                    .focusRequester(searchFocus).onFocusChanged { searchFocused = it.isFocused }
                    .textInputRegion(regions, "collection-search"), enabled = !busy, singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_hint), color = colors.muted, fontStyle = FontStyle.Italic) },
                    trailingIcon = if (query.isNotEmpty()) { {
                        IconButton(onClick = { changeQuery("") }, modifier = Modifier.testTag("clearSearch")
                            .focusPreservingRegion(regions, "clear-collection-search")) {
                            Text("×", style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.semantics { contentDescription = clearSearchDescription })
                        }
                    } } else null,
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = colors.input, unfocusedContainerColor = colors.input,
                        focusedBorderColor = colors.border, unfocusedBorderColor = colors.border, cursorColor = colors.text))
                if (filledCount != null) Text(stringResource(if (hasFilter) R.string.sort_value_count_labeled else R.string.search_result_count,
                    filledCount, snapshot.cards.size), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().testTag("sortValueCount"), textAlign = TextAlign.Center)
                if (hasFilter) Text(stringResource(if (filledCount != null) R.string.filter_result_count else R.string.search_result_count,
                    visibleCards.size, snapshot.cards.size), style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().testTag("searchCount"), textAlign = TextAlign.Center)
            }
        }
        if (visibleCards.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(if (snapshot.cards.isEmpty()) R.string.collection_empty else R.string.search_no_matches),
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            }
        } else {
            RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("collectionCards"), state = listState,
                contentPadding = PaddingValues(22.dp, 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visibleCards, key = { it.id }) { card ->
                    val primaryRaw = storedValues[card.id to primary.id]?.rawValue(FieldType.valueOf(primary.type)).orEmpty()
                    val primaryValue = cardValueDisplay(primary, primaryRaw, snapshot.choiceOptions).ifBlank { "-" }
                    val secondaryRaw = if (secondary != null) storedValues[card.id to secondary.id]?.rawValue(FieldType.valueOf(secondary.type)).orEmpty() else ""
                    val sortRaw = if (sorting != null) storedValues[card.id to sorting.id]?.rawValue(FieldType.valueOf(sorting.type)).orEmpty() else ""
                    val secondaryValue = if (secondary != null) cardValueDisplay(secondary, secondaryRaw, snapshot.choiceOptions) else ""
                    val sortValue = if (sorting != null) cardValueDisplay(sorting, sortRaw, snapshot.choiceOptions) else ""
                    RatingListCard(Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("preview-${card.id}"),
                        onClick = { open(card.id) }) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(Modifier.weight(1f)) {
                                    if (primary.type == FieldType.LONG_TEXT.name) FullNotepadPreview(primaryValue, Modifier.testTag("primaryPreview-${card.id}"), MaterialTheme.typography.titleMedium)
                                    else Text(primaryValue, modifier = Modifier.testTag("primaryPreview-${card.id}"),
                                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (sorting != null && sortValue.isNotBlank()) {
                                        val previewModifier = Modifier.testTag("sortPreview-${card.id}")
                                        if (fullNoteSort) FullNotepadPreview(sortValue, previewModifier)
                                        else Text(sortValue, modifier = previewModifier,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                if (secondaryValue.isNotBlank() && !fullSecondaryNote) {
                                    Surface(color = colors.primary, contentColor = colors.onPrimary, shape = MaterialTheme.shapes.small) {
                                        Text(secondaryValue, Modifier.widthIn(max = 110.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            // A Notepad used as both the secondary and sorting field must also
                            // show its complete value. Give it the full card width instead of a narrow badge.
                            if (fullSecondaryNote && secondaryValue.isNotBlank()) {
                                Surface(modifier = Modifier.fillMaxWidth(), color = colors.primary,
                                    contentColor = colors.onPrimary, shape = MaterialTheme.shapes.small) {
                                    FullNotepadPreview(secondaryValue, Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        .testTag("secondaryNotePreview-${card.id}"))
                                }
                            }
                        }
                    }
                }
            }
        }
        ScreenBottomBar {
            RatingListButton(stringResource(R.string.action_add_card), {
                if (!operationsLocked()) { dismissInput(); onAddCard() }
            }, Modifier.weight(1f), enabled = !busy)
        }
    }
    if (sortDialog) CollectionSortDialog(fields.filter { it.sortable }, snapshot.choiceOptions,
        fields.filter { it.type == FieldType.TAGS.name }.associate { it.id to snapshot.tagVocabulary(it.id) },
        sort.id, reverseMode, filter,
        onClose = { sortDialog = false }, onSelect = { id, reverse, filter -> saveSort(id, reverse, filter) })
    if (renameDialog) RenameCollectionDialog(snapshot.collection.id, snapshot.collection.name, collections,
        onClose = { renameDialog = false }, onRename = onRename, onRenamed = { renameDialog = false; onRenamed() })
    if (removeDialog) AlertDialog(onDismissRequest = { removeDialog = false },
        title = { Text(stringResource(R.string.action_remove_collection)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.remove_collection_message, snapshot.collection.name))
            RatingListButton(stringResource(R.string.action_archive), { removeDialog = false; remove(true) }, Modifier.fillMaxWidth())
            RatingListButton(stringResource(R.string.action_delete_permanently), { removeDialog = false; deleteDialog = true }, Modifier.fillMaxWidth(), destructive = true)
        } }, confirmButton = { RatingListDialogButton(onClick = { removeDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (deleteDialog) AlertDialog(onDismissRequest = { deleteDialog = false },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = { Text(stringResource(R.string.delete_collection_message, snapshot.collection.name, snapshot.cards.size)) },
        confirmButton = { RatingListDialogButton(onClick = { deleteDialog = false; remove(false) }) { Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate) } },
        dismissButton = { RatingListDialogButton(onClick = { deleteDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (error) SaveErrorDialog { error = false }
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})
}

/** Wrap the full note within its allocated column, without ellipsis or a height limit.
 * AnnotatedString also uses the multiline layout cache for text-layout semantics,
 * rather than reconstructing a plain String paragraph when inspected by tests.
 */
@Composable
private fun FullNotepadPreview(value: String, modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall) {
    Text(AnnotatedString(value), modifier = Modifier.fillMaxWidth().then(modifier),
        style = style, softWrap = true,
        maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
}

private data class SortMenuRow(val field: FieldEntity, val option: ChoiceOptionEntity? = null, val tagPicker: Boolean = false)

@Composable
private fun CollectionSortDialog(fields: List<FieldEntity>, options: List<ChoiceOptionEntity>,
    vocabularies: Map<String, List<String>>, selectedId: String, reverseMode: Boolean,
    selectedFilter: String?, onClose: () -> Unit, onSelect: (String, Boolean, String?) -> Unit) {
    var pickerId by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = fields.firstOrNull { it.id == pickerId }
    if (picker != null) {
        TagFilterDialog(picker.name, vocabularies[picker.id].orEmpty(),
            if (picker.id == selectedId) selectedFilter else null,
            onClose = { pickerId = null }, onApply = { token ->
                onSelect(picker.id, FieldType.TAGS.sortDescendingForMode(reverseMode), token)
            })
        return
    }
    val rows = remember(fields, options, vocabularies) {
        fields.flatMap { field ->
            listOf(SortMenuRow(field)) + options.filter { it.fieldId == field.id }.sortedBy { it.position }.map { SortMenuRow(field, it) } +
                if (field.type == FieldType.TAGS.name && vocabularies[field.id].orEmpty().isNotEmpty()) listOf(SortMenuRow(field, tagPicker = true)) else emptyList()
        }
    }
    AlertDialog(onDismissRequest = onClose,
        title = { Text(stringResource(R.string.sort_title)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RatingListLazyColumn(Modifier.heightIn(max = 300.dp).selectableGroup().testTag("sortOptions")) {
                items(rows, key = { row -> if (row.tagPicker) "tags-${row.field.id}" else row.option?.let { "option-${row.field.id}-${it.id}" } ?: "field-${row.field.id}" }) { row ->
                    val field = row.field
                    val option = row.option
                    val label = if (row.tagPicker) stringResource(R.string.tag_filter_title) else option?.label ?: if (fields.count { it.nameKey == field.nameKey } > 1)
                        stringResource(R.string.duplicate_field_item, field.position + 1, field.name,
                            stringResource(FieldType.valueOf(field.type).labelResource())) else field.name
                    val tag = if (row.tagPicker) "sortTagPicker-${field.id}" else option?.let { "sortChoiceId-${field.id}-${it.id}" } ?: "sortField-${field.id}"
                    val selected = selectedId == field.id && (if (row.tagPicker) selectedFilter != null else selectedFilter == option?.id)
                    SortChoice(label, selected, tag, indent = option != null || row.tagPicker) {
                        if (row.tagPicker) pickerId = field.id
                        else onSelect(field.id, FieldType.valueOf(field.type).sortDescendingForMode(reverseMode), option?.id)
                    }
                }
            }
        } }, confirmButton = {}, dismissButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
}

/** Match any or all exact labels; an empty selection means ordinary sorting. */
@Composable
private fun TagFilterDialog(fieldName: String, labels: List<String>, initial: String?,
    onClose: () -> Unit, onApply: (String?) -> Unit) {
    var token by rememberSaveable { mutableStateOf(initial) }
    var requireAll by rememberSaveable { mutableStateOf(TagValues.filterRequiresAll(initial)) }
    val selected = TagValues.filterKeys(token)
    val colors = RatingListTokens.colors
    AlertDialog(onDismissRequest = onClose, title = { Text(fieldName) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (all in listOf(false, true)) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(selected = requireAll == all, role = Role.RadioButton, onClick = { requireAll = all })
                        .testTag(if (all) "tagFilterAll" else "tagFilterAny"), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = requireAll == all, onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = colors.dialogAction, unselectedColor = colors.muted))
                        Text(stringResource(if (all) R.string.tag_filter_all_short else R.string.tag_filter_any_short), color = colors.text)
                    }
                }
            }
            Text(stringResource(if (requireAll) R.string.tag_filter_all_instructions else R.string.tag_filter_instructions),
                style = MaterialTheme.typography.bodySmall)
            RatingListLazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 240.dp).testTag("tagFilterOptions")) {
                items(labels, key = TagValues::key) { label ->
                    val key = TagValues.key(label)
                    val checked = key in selected
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = checked, role = Role.Checkbox, onValueChange = { value ->
                            token = TagValues.filterToken(if (value) selected + key else selected - key, requireAll)
                        }).testTag("tagFilterOption-$key"), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = colors.dialogAction))
                        Text(label, Modifier.weight(1f).padding(horizontal = 8.dp), color = colors.text)
                    }
                }
            }
        } }, confirmButton = { RatingListDialogButton(onClick = { onApply(TagValues.filterToken(selected, requireAll)) }, modifier = Modifier.testTag("applyTagFilter")) {
            Text(stringResource(R.string.action_confirm))
        } }, dismissButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
private fun SortChoice(label: String, selected: Boolean, tag: String, indent: Boolean = false, onClick: () -> Unit) {
    val colors = RatingListTokens.colors
    Row(Modifier.fillMaxWidth().padding(start = if (indent) 20.dp else 0.dp).heightIn(min = 48.dp)
        .selectable(selected = selected, role = Role.RadioButton, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = colors.dialogAction, unselectedColor = colors.muted))
        Text(label, Modifier.weight(1f).padding(horizontal = 8.dp), color = colors.text)
    }
}

@Composable
fun ArchivedCollectionsScreen(collections: List<CollectionSummary>, onBack: () -> Unit,
    onRestore: suspend (String) -> Unit, onDelete: suspend (String) -> Unit, onRestored: (String) -> Unit) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val selected = collections.firstOrNull { it.id == selectedId && it.archived }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val archived = collections.filter { it.archived }
    val colors = RatingListTokens.colors
    fun select(id: String, delete: Boolean) {
        if (busy) return
        deleting = delete
        selectedId = id
    }
    fun applySelection(id: String, delete: Boolean) {
        if (busy) return
        selectedId = null
        busy = true
        scope.launch {
            try {
                if (delete) onDelete(id) else { onRestore(id); onRestored(id) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    BackHandler(enabled = busy) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        ScreenTopBar(stringResource(R.string.archived_collections), onBack, backEnabled = !busy)
        if (archived.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.archives_empty))
        } else RatingListLazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(22.dp, 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(archived, key = { it.id }) { item ->
                RatingListCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Text(pluralStringResource(R.plurals.card_count, item.cardCount, item.cardCount),
                            style = MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RatingListButton(stringResource(R.string.action_restore), { select(item.id, false) },
                                Modifier.weight(1f).testTag("restoreArchived-${item.id}"), enabled = !busy)
                            RatingListButton(stringResource(R.string.action_delete_permanently), { select(item.id, true) },
                                Modifier.weight(1.3f).testTag("deleteArchived-${item.id}"), enabled = !busy, destructive = true)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
    if (selected != null && !busy) AlertDialog(onDismissRequest = { selectedId = null },
        title = { Text(stringResource(if (deleting) R.string.action_delete_permanently else R.string.restore_collection_title)) },
        text = { Text(if (deleting) stringResource(R.string.delete_collection_message, selected.name, selected.cardCount)
            else stringResource(R.string.restore_existing_message, selected.name)) },
        confirmButton = { RatingListDialogButton(onClick = { applySelection(selected.id, deleting) },
            modifier = Modifier.testTag("confirmArchivedAction")) {
            if (deleting) Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate)
            else Text(stringResource(R.string.action_restore))
        } },
        dismissButton = { RatingListDialogButton(onClick = { selectedId = null }) { Text(stringResource(R.string.action_cancel)) } })
    if (error) SaveErrorDialog { error = false }
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})
}

@Composable
private fun SaveErrorDialog(onClose: () -> Unit) = AlertDialog(onDismissRequest = onClose,
    title = { Text(stringResource(R.string.save_error_title)) },
    text = { Text(stringResource(R.string.save_error_message)) },
    confirmButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } })
