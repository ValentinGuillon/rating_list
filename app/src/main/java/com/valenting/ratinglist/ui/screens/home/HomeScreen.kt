package com.valenting.ratinglist.ui.screens.home

import com.valenting.ratinglist.ui.components.RatingListDialogButton
import androidx.annotation.DrawableRes
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.valenting.ratinglist.domain.moveCollection
import com.valenting.ratinglist.ui.components.RatingListSquareButton
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalResources
import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.data.local.needsBackup
import com.valenting.ratinglist.domain.AddedTimestamp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListCard
import com.valenting.ratinglist.ui.theme.RatingListTokens
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.onboarding.WelcomeMessageScreen

/** Home projection of the repository's active collection summaries. */
data class HomeCollection(val id: String, val name: String, val cardCount: Int, val hidden: Boolean = false)

private data class HomeReorderAnchor(val id: String, val offset: Int)

@Composable
fun HomeScreen(
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onToggleLanguage: () -> Unit,
    preferencesAvailable: Boolean = true,
    collections: List<HomeCollection> = emptyList(),
    hasArchives: Boolean = false,
    onOpenCollection: ((String) -> Unit)? = null,
    onAddCollection: (() -> Unit)? = null,
    onArchives: (() -> Unit)? = null,
    onImport: (() -> Unit)? = null,
    onExport: (() -> Unit)? = null,
    onToggleTimeFormat: (() -> Unit)? = null,
    onReminders: (() -> Unit)? = null,
    hasActiveReminders: Boolean = false,
    onReorderCollections: (suspend (originalIds: List<String>, orderedIds: List<String>) -> Unit)? = null,
    backupState: ProfileStateEntity? = null,
    cloudSection: (@Composable () -> Unit)? = null,
    sharedProfile: Boolean = false,
    syncConflict: Boolean = false,
    syncProblem: Boolean = false,
    homeMenuRequired: Boolean = false,
    onAcknowledgeHomeMenu: suspend () -> Unit = {},
    hiddenMode: Boolean = false,
    onEnableHiddenMode: (() -> Unit)? = null,
    onDisableHiddenMode: (() -> Unit)? = null,
    onAddHiddenCollection: (() -> Unit)? = null,
    onSetCollectionHidden: (suspend (id: String, hidden: Boolean) -> Unit)? = null,
) {
    val colors = RatingListTokens.colors
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    var menuSaving by remember { mutableStateOf(false) }
    var menuSaveError by rememberSaveable { mutableStateOf(false) }
    var backupOpen by rememberSaveable { mutableStateOf(false) }
    var contactOpen by rememberSaveable { mutableStateOf(false) }
    var updateOpen by rememberSaveable { mutableStateOf(false) }
    var privacyOpen by rememberSaveable { mutableStateOf(false) }
    var introductionOpen by rememberSaveable { mutableStateOf(false) }
    var pendingCollection by rememberSaveable { mutableStateOf(false) }
    var collectionVisibilityOpen by rememberSaveable { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val enableHiddenMode by rememberUpdatedState(onEnableHiddenMode)
    // ArrayList<String> is directly saveable. An empty original means normal Home.
    var originalOrder by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var draftOrder by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var committedOrder by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var previousOrder by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var discardDialog by rememberSaveable { mutableStateOf(false) }
    var orderError by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pendingAnchor by remember { mutableStateOf<HomeReorderAnchor?>(null) }
    val availableCollections = collections.filter { hiddenMode || !it.hidden }
    val savedOrder = availableCollections.map { it.id }
    val reordering = originalOrder.isNotEmpty() && !homeMenuRequired
    val collectionById = availableCollections.associateBy { it.id }
    // Avoid a brief jump back to the old order while Room's Flow publishes the
    // committed result. Never keep an optimistic order over a different snapshot.
    LaunchedEffect(savedOrder, committedOrder) {
        if (committedOrder.isNotEmpty() && savedOrder != previousOrder) {
            committedOrder = arrayListOf()
            previousOrder = arrayListOf()
        }
    }
    val visibleOrder = when {
        reordering -> draftOrder
        committedOrder.isNotEmpty() && savedOrder == previousOrder -> committedOrder
        else -> savedOrder
    }
    val visibleCollections = visibleOrder.mapNotNull(collectionById::get)

    if (introductionOpen && !homeMenuRequired) {
        WelcomeMessageScreen(onFinish = { introductionOpen = false })
        return
    }

    // The item provider must already contain the new order when the request
    // reaches the next lazy-list measure. Requesting during the click can let
    // a measure of the old list consume the one-shot index override, after
    // which the first-visible-key retention may hide the moved row.
    val anchor = pendingAnchor
    if (anchor != null) SideEffect {
        if (pendingAnchor === anchor) {
            val index = visibleCollections.indexOfFirst { it.id == anchor.id }
            if (reordering && savedOrder == originalOrder && index >= 0) {
                listState.requestScrollToItem(index, -anchor.offset)
            }
            pendingAnchor = null
        }
    }

    fun exitReorder() {
        pendingAnchor = null
        originalOrder = arrayListOf()
        draftOrder = arrayListOf()
        discardDialog = false
        orderError = false
    }
    // A newly required first-use step cannot restore an older Home dialog or reorder draft.
    LaunchedEffect(homeMenuRequired) {
        if (homeMenuRequired) {
            exitReorder()
            menuOpen = false
            backupOpen = false
            contactOpen = false
            updateOpen = false
            privacyOpen = false
            introductionOpen = false
            pendingCollection = false
            collectionVisibilityOpen = false
        }
    }
    fun requestBack() {
        if (busy) return
        if (draftOrder != originalOrder) discardDialog = true else exitReorder()
    }
    fun startReorder() {
        if (homeMenuRequired || onReorderCollections == null || reordering || busy || savedOrder.isEmpty() || visibleOrder != savedOrder) return
        menuOpen = false
        backupOpen = false
        contactOpen = false
        updateOpen = false
        privacyOpen = false
        pendingCollection = false
        collectionVisibilityOpen = false
        originalOrder = ArrayList(savedOrder)
        draftOrder = ArrayList(savedOrder)
    }
    fun move(id: String, delta: Int) {
        if (busy || savedOrder != originalOrder) return
        val next = moveCollection(draftOrder, id, delta)
        if (next == draftOrder) return
        val offset = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }?.offset
        // Preserve the moved row's measured position, not the first visible
        // row's position. Apply the index request after the new order is committed.
        pendingAnchor = offset?.let { HomeReorderAnchor(id, it) }
        draftOrder = ArrayList(next)
    }
    fun changeVisibility(collection: HomeCollection) {
        val save = onSetCollectionHidden ?: return
        if (!hiddenMode || !reordering || busy || savedOrder != originalOrder) return
        // The visibility write is immediate; Back/Discard affects only draftOrder.
        busy = true
        scope.launch {
            try {
                save(collection.id, !collection.hidden)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { orderError = true }
            finally { busy = false }
        }
    }
    fun confirmOrder() {
        if (busy) return
        if (draftOrder == originalOrder) { exitReorder(); return }
        val save = onReorderCollections ?: return
        if (savedOrder != originalOrder) { orderError = true; return }
        val original = originalOrder.toList()
        val ordered = draftOrder.toList()
        busy = true
        scope.launch {
            try {
                save(original, ordered)
                previousOrder = ArrayList(original)
                committedOrder = ArrayList(ordered)
                exitReorder()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { orderError = true }
            finally { busy = false }
        }
    }
    BackHandler(enabled = reordering) { requestBack() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        Surface(color = colors.bar, contentColor = colors.text) {
            Box(Modifier.fillMaxWidth().statusBarsPadding().height(64.dp)) {
                if (reordering) {
                    IconButton(onClick = ::requestBack, enabled = !busy,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp).size(48.dp)) {
                        MenuIcon(R.drawable.ic_arrow_back, stringResource(R.string.action_return))
                    }
                    IconButton(onClick = ::confirmOrder, enabled = !busy,
                        modifier = Modifier.align(Alignment.CenterEnd).padding(end = 16.dp).size(48.dp)) {
                        MenuIcon(R.drawable.ic_check, stringResource(R.string.action_confirm))
                    }
                } else {
                    if (onReminders != null) {
                        val status = stringResource(if (hasActiveReminders) R.string.home_reminders_active else R.string.home_reminders_inactive)
                        IconButton(onClick = onReminders, enabled = !homeMenuRequired,
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp).size(48.dp)
                                .semantics { stateDescription = status }) {
                            MenuIcon(if (hasActiveReminders) R.drawable.ic_reminder_filled else R.drawable.ic_reminder,
                                stringResource(R.string.reminders_title))
                        }
                    }
                    val hiddenTargetPosition = Modifier.align(Alignment.CenterStart)
                        .padding(start = if (onReminders != null) 64.dp else 16.dp).size(48.dp)
                    if (hiddenMode && onDisableHiddenMode != null) {
                        IconButton(onClick = onDisableHiddenMode, enabled = !homeMenuRequired,
                            modifier = hiddenTargetPosition) {
                            MenuIcon(R.drawable.ic_hidden, stringResource(R.string.hidden_mode_disable))
                        }
                    } else if (!hiddenMode && onEnableHiddenMode != null && !homeMenuRequired &&
                        !menuOpen && !menuSaving && !menuSaveError && !backupOpen && !contactOpen && !updateOpen && !privacyOpen &&
                        !pendingCollection && !collectionVisibilityOpen && !discardDialog && !orderError && !busy) {
                        Box(hiddenTargetPosition.testTag("homeHiddenModeTarget")
                            .hiddenModeHoldShortcut { enableHiddenMode?.invoke() })
                    }
                    // These flags are projected from the connected cloud runtime.
                    // A dirty local-only library is not a synchronization problem.
                    val warning = when {
                        sharedProfile && syncConflict -> R.string.sync_review_conflicts
                        syncProblem -> R.string.sync_attention_needed
                        else -> null
                    }
                    if (warning != null) {
                        IconButton(onClick = { backupOpen = true }, enabled = !homeMenuRequired, modifier = Modifier.align(Alignment.CenterEnd)
                            .padding(end = 64.dp).size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_backup_needed),
                                contentDescription = stringResource(warning),
                                modifier = Modifier.size(24.dp), tint = if (homeMenuRequired) colors.muted.copy(alpha = 0.6f) else colors.duplicateWarning)
                        }
                    }
                    Box(Modifier.align(Alignment.CenterEnd).padding(end = 16.dp)) {
                        IconButton(
                            onClick = {
                                if (!homeMenuRequired) menuOpen = true
                                else if (!menuSaving) {
                                    menuSaving = true
                                    scope.launch {
                                        try {
                                            onAcknowledgeHomeMenu()
                                            menuOpen = true
                                        } catch (e: CancellationException) { throw e }
                                        catch (_: IOException) { menuSaveError = true }
                                        finally { menuSaving = false }
                                    }
                                }
                            },
                            enabled = !menuSaving,
                            modifier = Modifier.size(48.dp).then(if (homeMenuRequired)
                                Modifier.background(if (darkTheme) colors.primary else colors.text, CircleShape)
                                    .testTag("homeMenuHighlighted") else Modifier),
                        ) {
                            if (homeMenuRequired) Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.home_menu),
                                modifier = Modifier.size(24.dp), tint = if (darkTheme) colors.onPrimary else colors.background)
                            else MenuIcon(R.drawable.ic_more_vert, stringResource(R.string.home_menu))
                        }
                        DropdownMenu(expanded = menuOpen && !homeMenuRequired, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(if (darkTheme) R.string.light_mode else R.string.dark_mode)) },
                                leadingIcon = { MenuIcon(if (darkTheme) R.drawable.ic_light_mode else R.drawable.ic_dark_mode) },
                                enabled = preferencesAvailable,
                                onClick = { menuOpen = false; onToggleTheme() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_language)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_language) },
                                enabled = preferencesAvailable,
                                onClick = { menuOpen = false; onToggleLanguage() },
                            )
                            if (onToggleTimeFormat != null) DropdownMenuItem(
                                text = { Text(stringResource(if (LocalUse24HourClock.current) R.string.time_format_24 else R.string.time_format_12)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_clock) },
                                enabled = preferencesAvailable,
                                onClick = { menuOpen = false; onToggleTimeFormat() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.welcome_menu)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_information) },
                                onClick = { menuOpen = false; introductionOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.update_title)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_update) },
                                onClick = { menuOpen = false; updateOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.contact_title)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_contact) },
                                onClick = { menuOpen = false; contactOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.privacy_title)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_privacy) },
                                onClick = { menuOpen = false; privacyOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_import_export)) },
                                leadingIcon = { MenuIcon(R.drawable.ic_import_export) },
                                onClick = { menuOpen = false; backupOpen = true },
                            )
                        }
                    }
                }
            }
        }
        if (!preferencesAvailable && !reordering) {
            Text(
                stringResource(R.string.settings_read_error),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                color = colors.duplicate,
            )
        }
        if (visibleCollections.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.home_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.muted,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            RatingListLazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .then(if (reordering) Modifier.navigationBarsPadding() else Modifier).testTag("homeCollectionList"),
                state = listState,
                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(visibleCollections, key = { _, collection -> collection.id }) { index, collection ->
                    Row(Modifier.fillMaxWidth().testTag("homeCollection-${collection.id}"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (reordering && hiddenMode && onSetCollectionHidden != null) {
                            RatingListSquareButton({ changeVisibility(collection) },
                                Modifier.testTag("homeVisibility-${collection.id}"),
                                enabled = !busy && savedOrder == originalOrder) {
                                MenuIcon(if (collection.hidden) R.drawable.ic_hidden else R.drawable.ic_visible,
                                    stringResource(if (collection.hidden) R.string.collection_show else R.string.collection_hide))
                            }
                        }
                        RatingListCard(
                            modifier = Modifier.weight(1f).heightIn(min = if (reordering) 100.dp else 94.dp)
                                .testTag("homeCollectionTile-${collection.id}")
                                .then(if (homeMenuRequired) Modifier.semantics { disabled() } else Modifier),
                            muted = homeMenuRequired,
                            onClick = if (reordering || homeMenuRequired) null else {
                                onOpenCollection?.let { open -> { open(collection.id) } }
                                    ?: if (onReorderCollections != null) ({}) else null
                            },
                            onLongClick = if (!homeMenuRequired && !reordering && onReorderCollections != null) ::startReorder else null,
                        ) {
                            Column(
                                Modifier.align(Alignment.Center).fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (collection.hidden && !(reordering && hiddenMode && onSetCollectionHidden != null)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Icon(painterResource(R.drawable.ic_hidden), stringResource(R.string.hidden_collection_label),
                                            Modifier.padding(end = 6.dp).size(20.dp))
                                        Text(collection.name, Modifier.weight(1f, fill = false),
                                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                                            textAlign = TextAlign.Center)
                                    }
                                } else Text(collection.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                                Text(pluralStringResource(R.plurals.card_count, collection.cardCount, collection.cardCount), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (reordering) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val canMove = !busy && savedOrder == originalOrder
                            RatingListSquareButton({ move(collection.id, -1) }, Modifier.testTag("homeMoveUp-${collection.id}"),
                                enabled = canMove && index > 0) {
                                MenuIcon(R.drawable.ic_sort_up, stringResource(R.string.collection_move_up))
                            }
                            RatingListSquareButton({ move(collection.id, 1) }, Modifier.testTag("homeMoveDown-${collection.id}"),
                                enabled = canMove && index < visibleCollections.lastIndex) {
                                MenuIcon(R.drawable.ic_sort_down, stringResource(R.string.collection_move_down))
                            }
                        }
                    }
                }
            }
        }
        if (!reordering) Surface(color = colors.bar, contentColor = colors.text) {
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasArchives) {
                    RatingListButton(
                        label = stringResource(R.string.action_archives),
                        onClick = { onArchives?.invoke() },
                        enabled = !homeMenuRequired && onArchives != null,
                        modifier = Modifier.weight(1f),
                    )
                }
                RatingListButton(
                    label = stringResource(R.string.action_add_collection),
                    onClick = {
                        if (hiddenMode && onAddCollection != null && onAddHiddenCollection != null) collectionVisibilityOpen = true
                        else if (onAddCollection != null) onAddCollection() else pendingCollection = true
                    },
                    enabled = !homeMenuRequired,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }

    if (menuSaveError) AlertDialog(onDismissRequest = { menuSaveError = false },
        title = { Text(stringResource(R.string.settings_error_title)) },
        text = { Text(stringResource(R.string.settings_write_error)) },
        confirmButton = { RatingListDialogButton(onClick = { menuSaveError = false }) { Text(stringResource(R.string.action_close)) } })

    if (!homeMenuRequired && discardDialog) AlertDialog(onDismissRequest = { discardDialog = false },
        title = { Text(stringResource(R.string.discard_title)) },
        text = { Text(stringResource(R.string.discard_message)) },
        confirmButton = { RatingListDialogButton(onClick = ::exitReorder) { Text(stringResource(R.string.action_discard)) } },
        dismissButton = { RatingListDialogButton(onClick = { discardDialog = false }) { Text(stringResource(R.string.action_keep_editing)) } })
    if (!homeMenuRequired && orderError) AlertDialog(onDismissRequest = { orderError = false },
        title = { Text(stringResource(R.string.save_error_title)) },
        text = { Text(stringResource(if (savedOrder != originalOrder) R.string.collection_order_changed else R.string.save_error_message)) },
        confirmButton = { RatingListDialogButton(onClick = { orderError = false }) { Text(stringResource(R.string.action_close)) } })

    if (!homeMenuRequired && pendingCollection) {
        AlertDialog(
            onDismissRequest = { pendingCollection = false },
            title = { Text(stringResource(R.string.action_add_collection)) },
            text = { Text(stringResource(R.string.collection_pending)) },
            confirmButton = { RatingListDialogButton(onClick = { pendingCollection = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
    if (!homeMenuRequired && hiddenMode && collectionVisibilityOpen) AlertDialog(
        onDismissRequest = { collectionVisibilityOpen = false },
        title = { Text(stringResource(R.string.action_add_collection)) },
        text = { Text(stringResource(R.string.hidden_collection_question)) },
        dismissButton = {
            RatingListDialogButton(onClick = { collectionVisibilityOpen = false; onAddCollection?.invoke() }) {
                Text(stringResource(R.string.normal_collection_choice))
            }
        },
        confirmButton = {
            RatingListDialogButton(onClick = { collectionVisibilityOpen = false; onAddHiddenCollection?.invoke() }) {
                Text(stringResource(R.string.hidden_collection_choice))
            }
        },
    )
    if (!homeMenuRequired && contactOpen) ContactDialog(onDismiss = { contactOpen = false },
        onEnableHiddenMode = onEnableHiddenMode?.takeUnless { hiddenMode }?.let { enable ->
            { contactOpen = false; enable() }
        })
    if (!homeMenuRequired && !reordering && updateOpen) UpdateDialog(onDismiss = { updateOpen = false })
    if (!homeMenuRequired && !reordering && privacyOpen) PrivacyPolicyDialog(onDismiss = { privacyOpen = false })
    if (!homeMenuRequired && backupOpen) {
        AlertDialog(
            onDismissRequest = { backupOpen = false },
            title = { Text(stringResource(R.string.action_import_export)) },
            text = {
                val scroll = rememberScrollState()
                Column(Modifier.scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(if (onImport == null || onExport == null) R.string.backup_pending else R.string.backup_description))
                    if (onImport != null && onExport != null && !sharedProfile) {
                        val last = backupState?.lastBackupAt
                        if (last != null) Text(stringResource(R.string.backup_last_success, AddedTimestamp.display(last,
                            LocalResources.current.configuration.locales[0], LocalUse24HourClock.current,
                            stringResource(R.string.date_component_day))))
                        else Text(stringResource(if (backupState == null) R.string.backup_status_unavailable else R.string.backup_no_previous))
                        if (backupState?.needsBackup == true) Text(stringResource(R.string.backup_needed), color = colors.duplicateWarning)
                        else if (backupState?.coveredStateId != null) Text(stringResource(R.string.backup_current_saved))
                    }
                    RatingListButton(
                        label = stringResource(R.string.action_import_profile),
                        enabled = onImport != null,
                        onClick = { backupOpen = false; onImport?.invoke() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RatingListButton(
                        label = stringResource(R.string.action_export_profile),
                        enabled = onExport != null,
                        onClick = { backupOpen = false; onExport?.invoke() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    cloudSection?.invoke()
                }
            },
            confirmButton = { RatingListDialogButton(onClick = { backupOpen = false }) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun MenuIcon(@DrawableRes id: Int, description: String? = null) {
    Icon(painterResource(id), contentDescription = description, modifier = Modifier.size(24.dp))
}
