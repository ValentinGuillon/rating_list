package com.valenting.ratinglist.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.ui.components.ScreenTopBar
import com.valenting.ratinglist.ui.screens.card.CardEditorScreen
import com.valenting.ratinglist.ui.screens.card.CardViewScreen
import com.valenting.ratinglist.ui.screens.collection.ArchivedCollectionsScreen
import com.valenting.ratinglist.ui.screens.collection.CollectionScreen
import com.valenting.ratinglist.ui.screens.home.HomeCollection
import com.valenting.ratinglist.ui.screens.home.HomeScreen
import com.valenting.ratinglist.ui.screens.template.TemplateCreationScreen
import com.valenting.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.data.local.savedSearch
import com.valenting.ratinglist.domain.SearchCodec
import com.valenting.ratinglist.domain.CardNavigation
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.data.reminders.ReminderRuntime
import com.valenting.ratinglist.ui.screens.reminders.RemindersScreen

private data class DetailSession(val order: List<String>, val collections: Map<String, String>,
    val reminderFields: Map<String, Set<String>>? = null)

private object Routes {
    const val HOME = "home"
    const val REMINDERS = "reminders/{batch}"
    fun reminders(batch: String = "home") = "reminders/$batch"
    const val CREATE = "create-collection"
    const val ARCHIVES = "archived-collections"
    const val COLLECTION = "collection/{id}"
    const val EDIT = "edit-template/{id}"
    const val CREATE_CARD = "create-card/{id}"
    const val CARD = "card/{id}/{cardId}"
    const val EDIT_CARD = "edit-card/{id}/{cardId}"
    const val QUICK_EDIT = "quick-edit/{id}/{cardId}/{fieldId}"
    fun createCard(id: String) = "create-card/$id"
    fun card(id: String, cardId: String) = "card/$id/$cardId"
    fun editCard(id: String, cardId: String) = "edit-card/$id/$cardId"
    fun quickEdit(id: String, cardId: String, fieldId: String) = "quick-edit/$id/$cardId/$fieldId"
    fun edit(id: String) = "edit-template/$id"
    fun collection(id: String) = "collection/$id" // Database IDs are UUIDs.
}

@Composable
fun RatingListNavigation(repository: CollectionRepository, collections: List<CollectionSummary>,
    darkTheme: Boolean, preferencesAvailable: Boolean, onToggleTheme: () -> Unit, onToggleLanguage: () -> Unit,
    onImport: (() -> Unit)? = null, onExport: (() -> Unit)? = null, onToggleTimeFormat: (() -> Unit)? = null,
    notificationBatchId: String? = null, onNotificationOpened: () -> Unit = {},
    backupState: ProfileStateEntity? = null,
    cloudSection: (@Composable (onClose: () -> Unit) -> Unit)? = null) {
    val nav = rememberNavController()
    var refreshVersion by remember { mutableIntStateOf(0) }
    // A notification can be opened above a staged editor or an existing Card View.
    // Keep sessions per back-stack entry; a new session cannot replace an older one.
    val sessions = remember { java.util.WeakHashMap<androidx.navigation.NavBackStackEntry, DetailSession>() }
    fun rememberSession(order: List<String>, collections: Map<String, String> = emptyMap(),
        reminderFields: Map<String, Set<String>>? = null) {
        nav.currentBackStackEntry?.let { sessions[it] = DetailSession(order.toList(), collections.toMap(),
            reminderFields?.mapValues { (_, fields) -> fields.toSet() }) }
    }
    val reminderRuntime = ReminderRuntime.get(LocalContext.current.applicationContext)
    val currentCollections by rememberUpdatedState(collections)
    val currentDarkTheme by rememberUpdatedState(darkTheme)
    val currentBackupState by rememberUpdatedState(backupState)
    val currentPreferencesAvailable by rememberUpdatedState(preferencesAvailable)
    val toggleTheme by rememberUpdatedState(onToggleTheme)
    val toggleLanguage by rememberUpdatedState(onToggleLanguage)
    val toggleTimeFormat by rememberUpdatedState(onToggleTimeFormat)
    val importProfile by rememberUpdatedState(onImport)
    val exportProfile by rememberUpdatedState(onExport)
    val currentCloudSection by rememberUpdatedState(cloudSection)
    // Home stays on the back stack. Successful creation/restoration replaces its editor/list.
    fun openCollection(id: String, replace: String? = null) {
        nav.navigate(Routes.collection(id)) {
            if (replace != null) popUpTo(replace) { inclusive = true }
            launchSingleTop = true
        }
    }
    // Creation/archives enter from below, editing from above, and browsing from the right.
    // Home reminders enter from the left; notification batches retain their existing transition.
    // Keep the underlying destination stationary and reverse the departing screen's motion on Back.
    NavHost(
        navController = nav,
        startDestination = Routes.HOME,
        modifier = Modifier.fillMaxSize(),
        enterTransition = {
            when (targetState.destination.route) {
                Routes.CREATE, Routes.CREATE_CARD, Routes.ARCHIVES -> slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it }
                Routes.EDIT, Routes.EDIT_CARD, Routes.QUICK_EDIT -> slideInVertically(tween(260, easing = FastOutSlowInEasing)) { -it }
                Routes.REMINDERS -> slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) {
                    if (targetState.arguments?.getString("batch") == "home") -it else it
                }
                else -> slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it }
            }
        },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = {
            when (initialState.destination.route) {
                Routes.CREATE, Routes.CREATE_CARD, Routes.ARCHIVES -> slideOutVertically(tween(260, easing = FastOutSlowInEasing)) { it }
                Routes.EDIT, Routes.EDIT_CARD, Routes.QUICK_EDIT -> slideOutVertically(tween(260, easing = FastOutSlowInEasing)) { -it }
                Routes.REMINDERS -> slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) {
                    if (initialState.arguments?.getString("batch") == "home") -it else it
                }
                else -> slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it }
            }
        },
    ) {
        composable(Routes.HOME) {
            val reminderChange by reminderRuntime.changes.collectAsState()
            val hasActiveReminders by produceState(false, reminderRuntime, reminderChange) {
                value = try { reminderRuntime.view(null).entries.any { it.reason == null } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
            }
            NavigationPage { HomeScreen(darkTheme = currentDarkTheme, onToggleTheme = { toggleTheme() }, onToggleLanguage = { toggleLanguage() },
                preferencesAvailable = currentPreferencesAvailable,
                collections = currentCollections.filterNot { it.archived }.map { HomeCollection(it.id, it.name, it.cardCount) },
                hasArchives = currentCollections.any { it.archived },
                onOpenCollection = { id -> if (nav.currentDestination?.route == Routes.HOME) openCollection(id) },
                onAddCollection = { if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.CREATE) },
                onArchives = { if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.ARCHIVES) },
                onImport = importProfile, onExport = exportProfile, onToggleTimeFormat = toggleTimeFormat,
                onReminders = { if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.reminders()) },
                hasActiveReminders = hasActiveReminders, backupState = currentBackupState, cloudSection = currentCloudSection,
                onReorderCollections = { original, ordered -> repository.reorderCollections(original, ordered) }) }
        }
        composable(Routes.REMINDERS, arguments = listOf(navArgument("batch") { type = NavType.StringType })) { entry ->
            val batch = entry.arguments?.getString("batch")?.takeUnless { it == "home" }
            NavigationPage { RemindersScreen(reminderRuntime, batch, { nav.popBackStack() }, onOpenCard = { collectionId, cardId, order, reminderFields ->
                if (nav.currentDestination?.route == Routes.REMINDERS) {
                    nav.navigate(Routes.card(collectionId, cardId))
                    rememberSession(order.keys.toList(), order, reminderFields)
                }
            }) }
        }
        composable(Routes.CREATE) {
            NavigationPage { TemplateCreationScreen(currentCollections, onBack = { nav.popBackStack() },
                onCreate = { draft -> repository.createCollection(draft.name, draft.fields.map { it.toFieldDraft() }, draft.secondaryIndex()) },
                onRestore = { repository.restoreArchivedCollection(it) },
                onSaved = { id -> if (nav.currentDestination?.route == Routes.CREATE) openCollection(id, Routes.CREATE) }) }
        }
        composable(Routes.ARCHIVES) {
            NavigationPage { ArchivedCollectionsScreen(currentCollections, onBack = { nav.popBackStack() },
                onRestore = { repository.restoreArchivedCollection(it) },
                onDelete = { repository.deleteArchivedCollection(it) },
                onRestored = { id -> if (nav.currentDestination?.route == Routes.ARCHIVES) openCollection(id, Routes.ARCHIVES) }) }
        }
        composable(Routes.COLLECTION, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            NavigationPage { CollectionDestination(repository, id, currentCollections, refreshVersion,
                onBack = { nav.popBackStack() }, onEdit = { if (nav.currentDestination?.route == Routes.COLLECTION) nav.navigate(Routes.edit(id)) },
                onChanged = { refreshVersion++ },
                onAddCard = { if (nav.currentDestination?.route == Routes.COLLECTION) nav.navigate(Routes.createCard(id)) },
                onOpenCard = { cardId, order -> if (nav.currentDestination?.route == Routes.COLLECTION) {
                    nav.navigate(Routes.card(id, cardId))
                    rememberSession(order)
                } }) }
        }
        composable(Routes.CREATE_CARD, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            NavigationPage { CardEditDestination(repository, entry, id, null, onBack = { nav.popBackStack() }, onSaved = { cardId ->
                refreshVersion++
                if (nav.currentDestination?.route == Routes.CREATE_CARD) {
                    val created = requireNotNull(cardId)
                    nav.navigate(Routes.card(id, created)) {
                        popUpTo(Routes.CREATE_CARD) { inclusive = true }
                        launchSingleTop = true
                    }
                    rememberSession(listOf(created))
                }
            }) }
        }
        composable(Routes.CARD, arguments = listOf(navArgument("id") { type = NavType.StringType }, navArgument("cardId") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            val cardId = requireNotNull(entry.arguments?.getString("cardId"))
            val session = sessions[entry]
            NavigationPage { CardViewDestination(repository, id, cardId, session?.order.orEmpty(), session?.collections.orEmpty(), session?.reminderFields, refreshVersion, onBack = { nav.popBackStack() },
                onEdit = { collectionId, current -> if (nav.currentDestination?.route == Routes.CARD) nav.navigate(Routes.editCard(collectionId, current)) },
                onDeleted = { refreshVersion++ }, onReminderChanged = { refreshVersion++ },
                onQuickEdit = { collectionId, current, field -> if (nav.currentDestination?.route == Routes.CARD) nav.navigate(Routes.quickEdit(collectionId, current, field)) }) }
        }
        composable(Routes.EDIT_CARD, arguments = listOf(navArgument("id") { type = NavType.StringType }, navArgument("cardId") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            val cardId = requireNotNull(entry.arguments?.getString("cardId"))
            NavigationPage { CardEditDestination(repository, entry, id, cardId, onBack = { nav.popBackStack() }, onSaved = { _ ->
                refreshVersion++
                // The detail destination chooses a surviving neighbor when this edit deleted the card.
                nav.popBackStack()
            }) }
        }
        composable(Routes.QUICK_EDIT, arguments = listOf(navArgument("id") { type = NavType.StringType },
            navArgument("cardId") { type = NavType.StringType }, navArgument("fieldId") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            val cardId = requireNotNull(entry.arguments?.getString("cardId"))
            val fieldId = requireNotNull(entry.arguments?.getString("fieldId"))
            NavigationPage { CardEditDestination(repository, entry, id, cardId, onBack = { nav.popBackStack() }, onSaved = {
                refreshVersion++
                nav.popBackStack()
            }, quickFieldId = fieldId) }
        }
        composable(Routes.EDIT, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            NavigationPage { TemplateEditDestination(repository, id, currentCollections,
                onBack = { nav.popBackStack() }, onSaved = { refreshVersion++; nav.popBackStack() }) }
        }
    }
    // Open above the existing back stack, preserving a staged editor if one is
    // already open. Consume the intent only after navigation succeeds.
    LaunchedEffect(notificationBatchId) {
        notificationBatchId?.let { batch ->
            nav.navigate(Routes.reminders(batch)) { launchSingleTop = true }
            onNotificationOpened()
        }
    }
}

// An opaque background per destination prevents underlying content showing through during a slide.
@Composable
private fun NavigationPage(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = RatingListTokens.colors.background, content = content)
}

@Composable
private fun CollectionDestination(repository: CollectionRepository, id: String, collections: List<CollectionSummary>,
    refreshVersion: Int, onBack: () -> Unit, onEdit: () -> Unit, onChanged: () -> Unit,
    onAddCard: () -> Unit, onOpenCard: (String, List<String>) -> Unit) {
    // Owned by the collection destination, even while the snapshot is loading.
    // NavHost restores both values when returning from card/template destinations.
    var searchToken by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var searchExpanded by rememberSaveable(id) { mutableStateOf(false) }
    var searchSaveError by remember { mutableStateOf(false) }
    var searchRetry by remember { mutableIntStateOf(0) }
    var leaving by remember { mutableStateOf(false) }
    val saveScope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val state by produceState<Result<CollectionSnapshot?>?>(null, repository, id, refreshVersion) {
        value = try { Result.success(repository.snapshot(id)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val result = state
    val snapshot = result?.getOrNull()
    if (snapshot != null && !snapshot.collection.archived) {
        // Navigation-owned draft keeps the visible results immediate. Coalesce
        // keystrokes into one transactional preference update; structured searches
        // share the same state and remain saved on reopening the collection.
        val storedToken = SearchCodec.encode(snapshot.savedSearch())
        LaunchedEffect(id, searchToken, storedToken, searchRetry) {
            val pending = searchToken ?: return@LaunchedEffect
            if (pending == storedToken) { searchToken = null; return@LaunchedEffect }
            delay(180.milliseconds)
            try {
                repository.updateSearch(id, pending)
                onChanged()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { searchSaveError = true }
        }
        fun leave() {
            if (leaving) return
            val pending = searchToken
            if (pending == null || pending == storedToken) { onBack(); return }
            leaving = true
            saveScope.launch {
                try { repository.updateSearch(id, pending); onBack() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { searchSaveError = true }
                finally { leaving = false }
            }
        }
        BackHandler { leave() }
        CollectionScreen(snapshot, ::leave,
            onArchive = { repository.setCollectionArchived(id, true) },
            onDelete = { repository.deleteCollection(id) }, onRemoved = onBack,
            collections = collections, onEdit = onEdit,
            onRename = { repository.renameCollection(id, it) }, onRenamed = onChanged,
            onAddCard = onAddCard, onOpenCard = onOpenCard,
            searchToken = searchToken, onSearchChange = { searchToken = it }, listState = listState,
            searchExpanded = searchExpanded, onSearchExpandedChange = { searchExpanded = it },
            onSort = { fieldId, reverse, strategy, criteria -> repository.updateAdvancedSorting(id, fieldId, reverse, strategy, criteria) }, onSorted = onChanged,
            onDeleteCards = { ids -> repository.deleteCards(id, ids) })
        if (searchSaveError) AlertDialog(onDismissRequest = { searchSaveError = false },
            title = { Text(stringResource(R.string.save_error_title)) },
            text = { Text(stringResource(R.string.save_error_message)) },
            confirmButton = { RatingListDialogButton({ searchSaveError = false; searchRetry++ }) { Text(stringResource(R.string.action_confirm)) } },
            dismissButton = { RatingListDialogButton({ searchSaveError = false }) { Text(stringResource(R.string.action_cancel)) } })
    } else {
        Column(Modifier.fillMaxSize()) {
            ScreenTopBar(onBack = onBack)
            Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
                if (result == null) CircularProgressIndicator()
                else Text(stringResource(if (result.isFailure) R.string.database_read_error else R.string.collection_unavailable))
            }
        }
    }
}

@Composable
private fun TemplateEditDestination(repository: CollectionRepository, id: String, collections: List<CollectionSummary>,
    onBack: () -> Unit, onSaved: () -> Unit) {
    // Freeze the snapshot throughout the edit. The repository checks it again atomically at save.
    val state by produceState<Result<CollectionSnapshot?>?>(null, repository, id) {
        value = try { Result.success(repository.snapshot(id)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val result = state
    val snapshot = result?.getOrNull()
    if (snapshot != null && !snapshot.collection.archived) {
        TemplateCreationScreen(collections, onBack = onBack,
            onCreate = { draft -> repository.updateTemplate(snapshot, draft); id },
            onRestore = { error("Collection restoration is not an edit operation") },
            onSaved = { onSaved() }, editing = snapshot)
    } else Column(Modifier.fillMaxSize()) {
        ScreenTopBar(onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
            if (result == null) CircularProgressIndicator()
            else Text(stringResource(if (result.isFailure) R.string.database_read_error else R.string.collection_unavailable))
        }
    }
}

@Composable
private fun CardViewDestination(repository: CollectionRepository, collectionId: String, cardId: String,
    sessionOrder: List<String>, sessionCollections: Map<String, String>, reminderFields: Map<String, Set<String>>?,
    refreshVersion: Int, onBack: () -> Unit,
    onEdit: (String, String) -> Unit, onDeleted: () -> Unit, onReminderChanged: () -> Unit, onQuickEdit: (String, String, String) -> Unit) {
    var currentId by rememberSaveable(cardId) { mutableStateOf(cardId) }
    var currentCollectionId by rememberSaveable(cardId) { mutableStateOf(collectionId) }
    var navigationForward by rememberSaveable(cardId) { mutableStateOf(true) }
    // Normal browsing still reads exactly one collection. Reminder sessions may cross collections.
    val crossCollection = sessionCollections[cardId] == collectionId
    val order = sessionOrder.takeIf { cardId in it }.orEmpty().ifEmpty { listOf(currentId) }
    val collectionIds = if (crossCollection) sessionCollections.values.toSet() + collectionId else setOf(currentCollectionId)
    val result by produceState<Result<List<CollectionSnapshot>>?>(null, repository, collectionIds, refreshVersion) {
        value = try { Result.success(collectionIds.mapNotNull { repository.snapshot(it) }) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val snapshots = result?.getOrNull().orEmpty().filterNot { it.collection.archived }
    val snapshot = snapshots.firstOrNull { s -> s.cards.any { it.id == currentId } }
    val card = snapshot?.cards?.firstOrNull { it.id == currentId }
    val surviving = snapshots.flatMap { it.cards }.map { it.id }.toSet()
    fun moveTo(next: String) {
        if (next == currentId) return
        navigationForward = order.indexOf(next) > order.indexOf(currentId)
        currentCollectionId = sessionCollections[next] ?: snapshots.firstOrNull { it.cards.any { card -> card.id == next } }?.collection?.id ?: currentCollectionId
        currentId = next
    }
    fun leaveDeleted(deleted: String) {
        val next = CardNavigation.afterDeletion(order, deleted, surviving - deleted)
        if (next == null) onBack() else moveTo(next)
    }
    if (snapshot != null && card != null) {
        val reminders = ReminderRuntime.get(LocalContext.current.applicationContext)
        val activeReminders = rememberActiveReminderActivations(snapshot, card.id)
        CardViewScreen(snapshot, card, onBack, { onEdit(snapshot.collection.id, card.id) },
            onDelete = { repository.deleteCard(card.id) }, onDeleted = { leaveDeleted(card.id); onDeleted() },
            onSwipe = { forward -> CardNavigation.neighbor(order, card.id, forward, surviving)?.let(::moveTo) },
            onQuickEdit = { field -> onQuickEdit(snapshot.collection.id, card.id, field) }, navigationForward = navigationForward,
            canSwipeBackward = CardNavigation.neighbor(order, card.id, false, surviving) != null,
            canSwipeForward = CardNavigation.neighbor(order, card.id, true, surviving) != null,
            reminderFieldsByCard = reminderFields, activeReminderActivations = activeReminders,
            onSaveReminder = { field, date, entry, reminder ->
                repository.updateDateReminder(card.id, field, date, entry, reminder)
                onReminderChanged()
                reminders.safeReconcile()
                if (reminder?.enabled == true) reminders.offerAccess()
            })
    } else if (result?.isSuccess == true && (crossCollection || snapshots.any { it.collection.id == currentCollectionId }) && currentId in order) {
        // A deletion through the full editor also returns here, retaining the original session.
        LaunchedEffect(currentId, result) { leaveDeleted(currentId) }
    } else CardDestinationUnavailable(result?.map { it.firstOrNull { s -> s.collection.id == currentCollectionId } }, onBack)
}

@Composable
private fun CardEditDestination(repository: CollectionRepository, entry: NavBackStackEntry, collectionId: String, cardId: String?,
    onBack: () -> Unit, onSaved: (String?) -> Unit, quickFieldId: String? = null) {
    // Navigation Compose resumes an incoming entry after its transition has
    // finished. Requesting initial text focus during that transition can lose
    // the request or the keyboard handoff from the previous destination.
    val lifecycle = entry.lifecycle
    var initialFocusReady by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            initialFocusReady = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        initialFocusReady = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val result by produceState<Result<CollectionSnapshot?>?>(null, repository, collectionId, cardId) {
        value = try { Result.success(repository.snapshot(collectionId)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val snapshot = result?.getOrNull()
    if (snapshot != null && !snapshot.collection.archived && (cardId == null || snapshot.cards.any { it.id == cardId }) &&
        (quickFieldId == null || snapshot.fields.any { it.id == quickFieldId && !it.archived })) {
        val imageDraftId = rememberSaveable(collectionId, cardId, quickFieldId) { com.valenting.ratinglist.domain.CollectionRules.newId() }
        val reminders = ReminderRuntime.get(LocalContext.current.applicationContext)
        CardEditorScreen(snapshot, cardId, onBack, onSave = { values ->
            val saved = if (cardId == null) repository.createCard(collectionId, values, imageDraftId)
                else if (repository.updateCard(cardId, values, imageDraftId, preserveDateReminders = true)) cardId else null
            // The observer also handles archive/delete paths; complete reconciliation
            // before a saved Date edit reports success, not only after the next resume.
            if (values.keys.any { key -> snapshot.fields.any { it.id == key && it.type == FieldType.DATE.name } })
                reminders.safeReconcile()
            saved
        }, onSaved = onSaved, onDelete = { repository.deleteCard(requireNotNull(cardId)) }, quickFieldId = quickFieldId,
            imageDraftId = imageDraftId, initialFocusReady = initialFocusReady)
    } else CardDestinationUnavailable(result, onBack)
}

/** Use the same real scheduling status as Upcoming, not merely the portable enabled flag.
 * Activation tokens prevent a stale result from marking a newly edited reminder active. */
@Composable
private fun rememberActiveReminderActivations(snapshot: CollectionSnapshot, cardId: String?): Set<String> {
    val hasActivation = remember(snapshot, cardId) {
        cardId != null && snapshot.values.any { row -> row.cardId == cardId &&
            row.dateEntryMetadata?.let { raw -> DateEntryMetadataCodec.decode(raw).any { it.activation != null } } == true }
    }
    if (!hasActivation) return emptySet()
    val runtime = ReminderRuntime.get(LocalContext.current.applicationContext)
    val changed by runtime.changes.collectAsState()
    val active by produceState(emptySet<String>(), runtime, snapshot, cardId, changed) {
        value = try {
            runtime.view(null).entries.asSequence()
                .filter { it.reason == null && it.row.card.id == cardId }
                .mapNotNull { it.row.entry.activation }.toSet()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { emptySet() }
    }
    return active
}

@Composable
private fun CardDestinationUnavailable(result: Result<CollectionSnapshot?>?, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenTopBar(onBack = onBack)
        Box(Modifier.weight(1f).fillMaxWidth().padding(22.dp), contentAlignment = Alignment.Center) {
            if (result == null) CircularProgressIndicator()
            else Text(stringResource(if (result.isFailure) R.string.database_read_error else R.string.card_unavailable))
        }
    }
}
