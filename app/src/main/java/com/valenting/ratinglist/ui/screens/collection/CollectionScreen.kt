package com.valenting.ratinglist.ui.screens.collection

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.data.local.*
import java.time.LocalDateTime
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.local.activeFields
import com.valenting.ratinglist.data.local.rawValue
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.isReverseSortMode
import com.valenting.ratinglist.domain.sortDescendingForMode
import com.valenting.ratinglist.domain.sortOrderIsDescending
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
    onAddCard: () -> Unit = {}, onOpenCard: (String, List<String>) -> Unit = { _, _ -> },
    searchToken: String?, onSearchChange: (String) -> Unit, listState: LazyListState,
    searchExpanded: Boolean, onSearchExpandedChange: (Boolean) -> Unit,
    onSort: suspend (String, Boolean, String, String) -> Unit, onSorted: () -> Unit,
    onDeleteCards: (suspend (Set<String>) -> Unit)? = null, confirmationStamp: String? = null,
    protectDraft: (() -> AutoCloseable)? = null) {
    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var confirmSelectedDeletion by rememberSaveable { mutableStateOf(false) }
    var menu by rememberSaveable { mutableStateOf(false) }
    var removeDialog by rememberSaveable { mutableStateOf(false) }
    var renameDialog by rememberSaveable { mutableStateOf(false) }
    var deleteDialog by rememberSaveable { mutableStateOf(false) }
    // A sort preference write must not switch the entire screen to disabled styling.
    // Keep destructive-operation busy state separate from the short sort write lock.
    var busy by remember { mutableStateOf(false) }
    var sortSaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var staleError by remember { mutableStateOf(false) }
    var openedStamp by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmedIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var renameSaving by remember { mutableStateOf(false) }
    val colors = RatingListTokens.colors
    val scope = rememberCoroutineScope()
    var sortDialog by rememberSaveable { mutableStateOf(false) }
    var strategyDialog by rememberSaveable { mutableStateOf(false) }
    var advancedDialog by rememberSaveable { mutableStateOf(false) }
    var quickDialog by rememberSaveable { mutableStateOf(false) }
    var pendingSort by remember { mutableStateOf<Triple<String, Boolean, String>?>(null) }
    val fields = remember(snapshot) { snapshot.activeFields() }
    val primary = fields.single { it.isPrimary }
    val storedTarget = snapshot.sortTargetId()
    val storedDescending = snapshot.targetDescending()
    val storedStrategy = snapshot.collection.sortStrategy
    // An in-flight local preference write can be overtaken by a shared
    // template change. Never index a field that no longer exists/is sortable.
    val validPending = pendingSort?.takeIf { p -> p.first == ADDED_SORT || fields.any { it.id == p.first && it.sortable } }
    val target = validPending?.first ?: storedTarget
    val added = target == ADDED_SORT
    val sort = fields.firstOrNull { it.id == target && it.sortable } ?: primary
    val descending = validPending?.second ?: storedDescending
    val sortType = if (added) FieldType.TEXT else FieldType.valueOf(sort.type)
    val strategy = validPending?.third ?: storedStrategy
    val options = SortOptions.decode(sortType, strategy)
    val reverseMode = if (added) !descending else sortType.isReverseSortMode(descending)
    val rawCriteria = remember(snapshot, searchToken) { searchToken?.let(SearchCodec::decode) ?: snapshot.savedSearch() }
    val criteria = remember(snapshot, rawCriteria) { snapshot.sanitizedSearch(rawCriteria) }
    LaunchedEffect(rawCriteria, criteria) {
        if (rawCriteria != criteria) onSearchChange(SearchCodec.encode(criteria))
    }
    LaunchedEffect(snapshot, pendingSort) {
        if (pendingSort != validPending || pendingSort == Triple(storedTarget, storedDescending, storedStrategy)) pendingSort = null
    }
    val quickField = if (added) primary else sort
    val quickType = FieldType.valueOf(quickField.type)
    val quickText = quickType == FieldType.TEXT || quickType == FieldType.LONG_TEXT
    val query = (criteria[quickField.id] as? SearchCriterion.Text)?.text.orEmpty()
    // Capture one clock per sort/filter pass, not once per comparator call.
    val browseClock = remember(snapshot, target, descending, options, criteria) { LocalDateTime.now() }
    val result = remember(snapshot, target, descending, options, criteria, browseClock) {
        snapshot.advancedBrowse(target, descending, options, criteria, browseClock)
    }
    val visibleCards = result.cards
    val randomCards = result.randomCandidates
    val selectedCards = visibleCards.filter { it.id in selectedIds }
    val confirmationOpen = removeDialog || renameDialog || deleteDialog || confirmSelectedDeletion ||
        sortDialog || strategyDialog || advancedDialog || quickDialog
    val staleConfirmation = !renameSaving && confirmationOpen && (openedStamp != confirmationStamp ||
        (confirmSelectedDeletion && confirmedIds.toSet() != selectedCards.map { it.id }.toSet()))
    // Rename contains unsaved user input, unlike a simple deletion confirmation.
    // Reuse the existing editor gate while the dialog is present. A write that
    // was already in flight, or a restored dialog, still needs its stamp check.
    DisposableEffect(renameDialog && !staleConfirmation) {
        val lease = if (renameDialog && !staleConfirmation) protectDraft?.invoke() else null
        onDispose { lease?.close() }
    }
    fun beginConfirmation() { openedStamp = confirmationStamp }
    fun closeStaleConfirmation() {
        removeDialog = false; renameDialog = false; deleteDialog = false; confirmSelectedDeletion = false
        sortDialog = false; strategyDialog = false; advancedDialog = false; quickDialog = false
        staleError = false
    }
    LaunchedEffect(visibleCards) {
        val valid = visibleCards.map { it.id }.toSet()
        selectedIds = ArrayList(selectedIds.filter { it in valid })
    }
    val filledCount = if (added || sort.isPrimary) null else result.filledIds.size
    val hasFilter = criteria.isNotEmpty()
    val resetAvailable = target != primary.id || reverseMode || strategy != "DEFAULT" || hasFilter
    val secondary = fields.firstOrNull { it.id == snapshot.collection.secondaryFieldId && !it.isPrimary }
    val sorting = sort.takeUnless { added || it.isPrimary || it.id == secondary?.id }
    val storedValues = remember(snapshot) { snapshot.values.associateBy { it.cardId to it.fieldId } }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val regions = remember { TextInputRegions() }
    val clearSearchDescription = stringResource(R.string.search_clear)
    val searchFocus = remember { FocusRequester() }
    var requestSearchFocus by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    var quickInput by rememberSaveable(quickField.id, query) { mutableStateOf(query) }
    // Focus only on explicit expansion, never when returning from Card View.
    LaunchedEffect(searchExpanded, requestSearchFocus) {
        if (searchExpanded && requestSearchFocus && quickText) {
            withFrameNanos { }
            searchFocus.requestFocus()
            requestSearchFocus = false
        }
    }
    // Do not collapse during initial focus acquisition. A nonblank query remains
    // visible after focus loss, including when returning from a card.
    LaunchedEffect(searchExpanded, requestSearchFocus, searchFocused, query, quickText, advancedDialog, quickDialog) {
        if (searchExpanded && quickText && !requestSearchFocus && !searchFocused && query.isBlank() && !advancedDialog && !quickDialog) {
            quickInput = ""
            onSearchExpandedChange(false)
        }
    }
    ClearFocusOnKeyboardDismiss(enabled = !requestSearchFocus, focusSessionKey = searchExpanded)
    fun dismissInput() { focus.clearFocus(); keyboard?.hide() }
    fun changeSearch(next: Map<String, SearchCriterion>) {
        onSearchChange(SearchCodec.encode(next))
        listState.requestScrollToItem(0)
    }
    fun applyCriterion(id: String, criterion: SearchCriterion?) {
        changeSearch(if (criterion?.active == true) criteria + (id to criterion) else criteria - id)
    }
    fun changeQuery(text: String) {
        quickInput = text
        applyCriterion(quickField.id, SearchCriterion.Text(text))
    }
    fun operationsLocked() = busy || sortSaving
    fun open(cardId: String) {
        if (operationsLocked()) return
        dismissInput()
        onOpenCard(cardId, visibleCards.map { it.id })
    }
    fun exitSelection() {
        selectionMode = false
        selectedIds = arrayListOf()
        confirmSelectedDeletion = false
    }
    fun toggleSelection(id: String) {
        if (operationsLocked()) return
        selectedIds = ArrayList(if (id in selectedIds) selectedIds - id else selectedIds + id)
    }
    fun enterSelection(id: String? = null) {
        if (operationsLocked() || onDeleteCards == null) return
        dismissInput()
        selectionMode = true
        selectedIds = arrayListOf<String>().apply { if (id != null) add(id) }
    }
    fun deleteSelected() {
        val callback = onDeleteCards ?: return
        if (operationsLocked() || selectedCards.isEmpty() || staleConfirmation) return
        val ids = confirmedIds.toSet()
        confirmSelectedDeletion = false
        busy = true
        scope.launch {
            try {
                callback(ids)
                exitSelection()
                onSorted()
            } catch (e: CancellationException) { throw e }
            catch (_: BrowseActionChanged) { staleError = true }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    fun saveSort(id: String, reverse: Boolean, newStrategy: String, clearSearch: Boolean = false, afterSave: () -> Unit = {}) {
        sortDialog = false
        strategyDialog = false
        if (operationsLocked()) return
        if (id == target && reverse == descending && newStrategy == strategy) { afterSave(); return }
        sortSaving = true
        scope.launch {
            try {
                val retained = if (clearSearch) emptyMap() else searchAfterSortChange(criteria, primary.id, target, id)
                onSort(id, reverse, newStrategy, SearchCodec.encode(retained))
                pendingSort = Triple(id, reverse, newStrategy)
                if (retained != criteria) changeSearch(retained)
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
        saveSort(primary.id, FieldType.valueOf(primary.type).sortDescendingForMode(false), "DEFAULT", clearSearch = true) {
            requestSearchFocus = false
            changeSearch(emptyMap())
            onSearchExpandedChange(false)
            listState.requestScrollToItem(0)
        }
    }
    fun remove(archive: Boolean) {
        if (operationsLocked() || staleConfirmation) return
        busy = true
        scope.launch {
            try {
                if (archive) onArchive() else onDelete()
                onRemoved()
            } catch (e: CancellationException) { throw e }
            catch (_: BrowseActionChanged) { staleError = true }
            catch (_: Exception) { error = true }
            finally { busy = false }
        }
    }
    // Navigation and additional writes still wait for the in-flight preference save.
    // The enabled appearance of unrelated controls does not change during that write.
    BackHandler(enabled = selectionMode && !busy && !sortSaving) { exitSelection() }
    BackHandler(enabled = busy || sortSaving) { }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .imePadding().clearTextFocusOnOutsideTap(regions)) {
        ScreenTopBar(title = snapshot.collection.name, onBack = {
            if (!operationsLocked()) { if (selectionMode) exitSelection() else { dismissInput(); onBack() } }
        }, backEnabled = !busy) {
            if (!selectionMode) Box {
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
                        if (!operationsLocked()) { beginConfirmation(); renameDialog = true }
                    })
                    if (onDeleteCards != null) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text(stringResource(R.string.action_delete_cards)) }, onClick = {
                            menu = false; enterSelection()
                        })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.action_remove_collection)) }, onClick = {
                        menu = false
                        if (!operationsLocked()) { beginConfirmation(); removeDialog = true }
                    })
                }
            }
        }
        if (selectionMode) Surface(color = colors.bar, contentColor = colors.text) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                Text(selectedCards.size.toString(), modifier = Modifier.testTag("selectedCardCount")
                    .padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
                RatingListSquareButton(onClick = {
                    beginConfirmation(); confirmedIds = ArrayList(selectedCards.map { it.id }); confirmSelectedDeletion = true
                }, modifier = Modifier.testTag("deleteSelectedCards"),
                    enabled = !busy && selectedCards.isNotEmpty(), destructive = true) {
                    Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.action_delete_cards))
                }
            }
        } else Surface(color = colors.bar, contentColor = colors.text) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val searchDescription = stringResource(if (searchExpanded) R.string.search_close else R.string.search_hint)
                    val activeCount = criteria.size
                    RatingListSquareButton(onClick = {
                        if (!operationsLocked()) {
                            if (searchExpanded) {
                                dismissInput()
                                requestSearchFocus = false
                                onSearchExpandedChange(false)
                            } else {
                                requestSearchFocus = quickText
                                onSearchExpandedChange(true)
                            }
                        }
                    }, modifier = Modifier.testTag("toggleSearch").focusPreservingRegion(regions, "toggle-collection-search")
                        .semantics { contentDescription = searchDescription; stateDescription = activeCount.toString() }, enabled = !busy) {
                        if (activeCount == 0) Icon(painterResource(R.drawable.ic_search), contentDescription = null)
                        else Text(activeCount.toString(), maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
                            fontSize = minOf(20f, 60f / activeCount.toString().length / LocalDensity.current.fontScale).sp)
                    }
                    val fieldName = if (added) stringResource(R.string.sort_added) else if (fields.count { it.nameKey == sort.nameKey && it.sortable } > 1)
                        "${sort.position + 1}. ${sort.name}" else sort.name
                    val hasOptions = SortOptions.entries(sortType).isNotEmpty()
                    RatingListButton(if (hasOptions) fieldName else stringResource(R.string.sort_label, fieldName),
                        { if (!operationsLocked()) { dismissInput(); beginConfirmation(); sortDialog = true } },
                        Modifier.weight(1f).height(48.dp).testTag("sortCards"), enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp), maxLines = 1)
                    if (hasOptions) RatingListSquareButton(onClick = {
                        if (!operationsLocked()) { dismissInput(); beginConfirmation(); strategyDialog = true }
                    }, modifier = Modifier.testTag("sortStrategyButton"), enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_sort_options), stringResource(R.string.sort_strategy))
                    }
                    // Relative strategies compare distance, not absolute chronology.
                    val orderDescending = when {
                        options.relativeDate -> reverseMode
                        sortType == FieldType.IMAGES -> {
                            val effective = listOfNotNull(primary, secondary).map { FieldType.valueOf(it.type) }.firstOrNull { it != FieldType.IMAGES }
                            effective?.sortOrderIsDescending(effective.sortDescendingForMode(reverseMode)) ?: !reverseMode
                        }
                        else -> sortType.sortOrderIsDescending(descending)
                    }
                    val directionDescription = stringResource(if (options.relativeDate) {
                        if (reverseMode) R.string.sort_farthest_first else R.string.sort_closest_first
                    } else if (orderDescending) R.string.sort_reverse else R.string.sort_forward)
                    val modeDescription = stringResource(if (reverseMode) R.string.sort_mode_reverse else R.string.sort_mode_default)
                    RatingListSquareButton(onClick = {
                        if (!operationsLocked()) { dismissInput(); saveSort(target, !descending, strategy) }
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
                        randomCards.randomOrNull()?.let { open(it.id) }
                    }, modifier = Modifier.testTag("randomCard"), enabled = !busy && randomCards.isNotEmpty()) {
                        Icon(painterResource(R.drawable.ic_shuffle), stringResource(R.string.action_random))
                    }
                    RatingListSquareButton(onClick = ::resetBrowsing,
                        modifier = Modifier.testTag("resetBrowsing"), enabled = !busy && resetAvailable) {
                        Icon(painterResource(R.drawable.ic_reset), stringResource(R.string.action_reset_browsing))
                    }
                }
                if (searchExpanded) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RatingListSquareButton(onClick = {
                            if (!operationsLocked()) { beginConfirmation(); advancedDialog = true; dismissInput() }
                        }, modifier = Modifier.testTag("openAdvancedSearch")
                            .focusPreservingRegion(regions, "advanced-search"), enabled = !busy) {
                            Icon(painterResource(R.drawable.ic_advanced_search), stringResource(R.string.search_advanced))
                        }
                        Box(Modifier.weight(1f)) {
                            if (quickText) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    CompactSearchInput(quickInput, ::changeQuery,
                                        Modifier.weight(1f).testTag("searchCards")
                                            .focusRequester(searchFocus).onFocusChanged { searchFocused = it.isFocused }
                                            .textInputRegion(regions, "collection-search"), enabled = !busy,
                                        label = fieldSearchLabel(quickField, fields),
                                        hint = stringResource(R.string.search_hint))
                                    RatingListSquareButton(onClick = { changeQuery("") },
                                        modifier = Modifier.testTag("clearSearch")
                                            .focusPreservingRegion(regions, "clear-collection-search"),
                                        enabled = !busy && quickInput.isNotEmpty()) {
                                        Icon(painterResource(R.drawable.ic_close), clearSearchDescription)
                                    }
                                }
                            } else {
                                SearchSelectRow(fieldSearchLabel(quickField, fields), searchSummary(criteria[quickField.id], snapshot),
                                    criteria[quickField.id] != null, "quickSearchField", { beginConfirmation(); quickDialog = true }, { applyCriterion(quickField.id, null) })
                            }
                        }
                    }
                }
                if (filledCount != null) Text(stringResource(when {
                    !hasFilter -> R.string.search_result_count
                    options.relativeDate -> R.string.sort_qualifying_date_count
                    else -> R.string.sort_value_count_labeled
                }, filledCount, snapshot.cards.size), style = MaterialTheme.typography.bodySmall,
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
                    val primaryValue = previewValue(primary, primaryRaw, snapshot.choiceOptions, browseClock).ifBlank { "-" }
                    val secondaryRaw = if (secondary != null) storedValues[card.id to secondary.id]?.rawValue(FieldType.valueOf(secondary.type)).orEmpty() else ""
                    val sortRaw = if (sorting != null) storedValues[card.id to sorting.id]?.rawValue(FieldType.valueOf(sorting.type)).orEmpty() else ""
                    val secondaryValue = if (secondary != null) previewValue(secondary, secondaryRaw, snapshot.choiceOptions, browseClock) else ""
                    val sortValue = if (added) card.addedAt?.let { AddedTimestamp.display(it,
                        LocalResources.current.configuration.locales[0], LocalUse24HourClock.current,
                        stringResource(R.string.date_component_day)) }.orEmpty()
                    else if (sorting != null) previewValue(sorting, sortRaw, snapshot.choiceOptions, browseClock) else ""
                    val emptyValue = card.id !in result.filledIds
                    val hasStoredSortValue = storedValues[card.id to sort.id] != null
                    val emptyDescription = stringResource(when {
                        hasStoredSortValue && options.entry == EntryOrder.FUTURE -> R.string.sort_no_future_date
                        hasStoredSortValue && options.entry == EntryOrder.PAST -> R.string.sort_no_past_date
                        else -> R.string.sort_empty_value
                    })
                    RatingListCard(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                        .testTag("preview-${card.id}").then(if (selectionMode) Modifier.semantics { selected = card.id in selectedIds }
                            else if (emptyValue) Modifier.semantics { stateDescription = emptyDescription } else Modifier),
                        onClick = { if (selectionMode) toggleSelection(card.id) else open(card.id) }, muted = emptyValue,
                        onLongClick = if (onDeleteCards == null) null else ({ if (selectionMode) toggleSelection(card.id) else enterSelection(card.id) }),
                        selected = selectionMode && card.id in selectedIds) {
                        CardPreviewContent(card.id, primaryValue, secondaryValue, sortValue,
                            secondaryIsNotepad = secondary?.type == FieldType.LONG_TEXT.name, muted = emptyValue,
                            primaryImages = if (primary.type == FieldType.IMAGES.name) ImageValues.decode(primaryRaw) else emptyList(),
                            secondaryImages = if (secondary?.type == FieldType.IMAGES.name) ImageValues.decode(secondaryRaw) else emptyList(),
                            sortImages = if (!added && sorting?.type == FieldType.IMAGES.name) ImageValues.decode(sortRaw) else emptyList(),
                            onImageClick = { if (selectionMode) toggleSelection(card.id) else open(card.id) })
                    }
                }
            }
        }
        if (!selectionMode) ScreenBottomBar {
            RatingListButton(stringResource(R.string.action_add_card), {
                if (!operationsLocked()) { dismissInput(); onAddCard() }
            }, Modifier.weight(1f), enabled = !busy)
        } else Spacer(Modifier.navigationBarsPadding())
    }
    if (!staleConfirmation && confirmSelectedDeletion && selectionMode) AlertDialog(onDismissRequest = { confirmSelectedDeletion = false },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = {
            RatingListLazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(stringResource(R.string.delete_cards_message, selectedCards.size)) }
                items(selectedCards, key = { it.id }) { card ->
                    val raw = storedValues[card.id to primary.id]?.rawValue(FieldType.valueOf(primary.type)).orEmpty()
                    if (primary.type == FieldType.IMAGES.name && raw.isNotBlank())
                        com.valenting.ratinglist.ui.screens.card.ImagePreview(ImageValues.decode(raw), Modifier.testTag("deleteSelected-${card.id}"))
                    else Text(previewValue(primary, raw, snapshot.choiceOptions, browseClock).ifBlank { "-" }, Modifier.testTag("deleteSelected-${card.id}"))
                }
            }
        },
        confirmButton = { RatingListDialogButton(onClick = ::deleteSelected, enabled = selectedCards.isNotEmpty(),
            modifier = Modifier.testTag("confirmDeleteSelectedCards")) {
            Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate)
        } }, dismissButton = { RatingListDialogButton({ confirmSelectedDeletion = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (!staleConfirmation && sortDialog) CollectionSortDialog(fields.filter { it.sortable }, target,
        onClose = { sortDialog = false }, onSelect = { id ->
            val type = snapshot.targetType(id)
            saveSort(id, if (id == ADDED_SORT) !reverseMode else type.sortDescendingForMode(reverseMode), if (id == target) strategy else "DEFAULT")
        })
    if (!staleConfirmation && strategyDialog) SortStrategyDialog(sortType, options, { strategyDialog = false }) {
        saveSort(target, descending, SortOptions.token(sortType, it))
    }
    if (!staleConfirmation && quickDialog) FieldSearchDialog(snapshot, quickField, criteria[quickField.id], { quickDialog = false }) {
        applyCriterion(quickField.id, it); quickDialog = false
    }
    if (!staleConfirmation && advancedDialog) AdvancedSearchDialog(snapshot, criteria, { advancedDialog = false }) {
        changeSearch(it); advancedDialog = false
    }
    if (!staleConfirmation && renameDialog) RenameCollectionDialog(snapshot.collection.id, snapshot.collection.name, collections,
        onClose = { renameDialog = false }, onRename = { name ->
            renameSaving = true
            try { onRename(name) }
            catch (e: BrowseActionChanged) { renameDialog = false; staleError = true; throw e }
            finally { renameSaving = false }
        }, onRenamed = { renameDialog = false; onRenamed() })
    if (!staleConfirmation && removeDialog) AlertDialog(onDismissRequest = { removeDialog = false },
        title = { Text(stringResource(R.string.action_remove_collection)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.remove_collection_message, snapshot.collection.name))
            RatingListButton(stringResource(R.string.action_archive), { removeDialog = false; remove(true) }, Modifier.fillMaxWidth())
            RatingListButton(stringResource(R.string.action_delete_permanently), { removeDialog = false; deleteDialog = true }, Modifier.fillMaxWidth(), destructive = true)
        } }, confirmButton = { RatingListDialogButton(onClick = { removeDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (!staleConfirmation && deleteDialog) AlertDialog(onDismissRequest = { deleteDialog = false },
        title = { Text(stringResource(R.string.action_delete_permanently)) },
        text = { Text(stringResource(R.string.delete_collection_message, snapshot.collection.name, snapshot.cards.size)) },
        confirmButton = { RatingListDialogButton(onClick = { deleteDialog = false; remove(false) }) { Text(stringResource(R.string.action_delete_permanently), color = colors.duplicate) } },
        dismissButton = { RatingListDialogButton(onClick = { deleteDialog = false }) { Text(stringResource(R.string.action_cancel)) } })
    if (error) SaveErrorDialog { error = false }
    if (staleError || staleConfirmation) StaleBrowseActionDialog(::closeStaleConfirmation)
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})
}

@Composable
private fun CollectionSortDialog(fields: List<FieldEntity>, selectedId: String,
    onClose: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.sort_title)) },
        text = {
            RatingListLazyColumn(Modifier.heightIn(max = 300.dp).selectableGroup().testTag("sortOptions")) {
                item(key = ADDED_SORT) {
                    SearchRadio(stringResource(R.string.sort_added), selectedId == ADDED_SORT, "sortField-$ADDED_SORT") { onSelect(ADDED_SORT) }
                    HorizontalDivider()
                }
                items(fields, key = { it.id }) { field ->
                    SearchRadio(fieldSearchLabel(field, fields), selectedId == field.id, "sortField-${field.id}") { onSelect(field.id) }
                }
            }
        }, confirmButton = {}, dismissButton = { RatingListDialogButton(onClose) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
fun ArchivedCollectionsScreen(collections: List<CollectionSummary>, onBack: () -> Unit,
    onRestore: suspend (String) -> Unit, onDelete: suspend (String) -> Unit, onRestored: (String) -> Unit,
    confirmationStamp: String? = null) {
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val selected = collections.firstOrNull { it.id == selectedId && it.archived }
    var openedStamp by rememberSaveable { mutableStateOf<String?>(null) }
    var staleError by remember { mutableStateOf(false) }
    val staleConfirmation = selectedId != null && (openedStamp != confirmationStamp || selected == null)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val archived = collections.filter { it.archived }
    val colors = RatingListTokens.colors
    fun select(id: String, delete: Boolean) {
        if (busy) return
        deleting = delete
        openedStamp = confirmationStamp
        selectedId = id
    }
    fun applySelection(id: String, delete: Boolean) {
        if (busy || staleConfirmation) return
        selectedId = null
        busy = true
        scope.launch {
            try {
                if (delete) onDelete(id) else { onRestore(id); onRestored(id) }
            } catch (e: CancellationException) { throw e }
            catch (_: BrowseActionChanged) { staleError = true }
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
    if (selected != null && !busy && !staleConfirmation) AlertDialog(onDismissRequest = { selectedId = null },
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
    if (staleError || staleConfirmation) StaleBrowseActionDialog { staleError = false; selectedId = null }
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.saving)) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }, confirmButton = {})
}

@Composable
private fun SaveErrorDialog(onClose: () -> Unit) = AlertDialog(onDismissRequest = onClose,
    title = { Text(stringResource(R.string.save_error_title)) },
    text = { Text(stringResource(R.string.save_error_message)) },
    confirmButton = { RatingListDialogButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } })
