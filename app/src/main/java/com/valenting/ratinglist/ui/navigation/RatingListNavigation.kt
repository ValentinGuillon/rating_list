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
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.CollectionSummary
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

private object Routes {
    const val HOME = "home"
    const val CREATE = "create-collection"
    const val ARCHIVES = "archived-collections"
    const val COLLECTION = "collection/{id}"
    const val EDIT = "edit-template/{id}"
    const val CREATE_CARD = "create-card/{id}"
    const val CARD = "card/{id}/{cardId}"
    const val EDIT_CARD = "edit-card/{id}/{cardId}"
    fun createCard(id: String) = "create-card/$id"
    fun card(id: String, cardId: String) = "card/$id/$cardId"
    fun editCard(id: String, cardId: String) = "edit-card/$id/$cardId"
    fun edit(id: String) = "edit-template/$id"
    fun collection(id: String) = "collection/$id" // Database IDs are UUIDs.
}

@Composable
fun RatingListNavigation(repository: CollectionRepository, collections: List<CollectionSummary>,
    darkTheme: Boolean, preferencesAvailable: Boolean, onToggleTheme: () -> Unit, onToggleLanguage: () -> Unit,
    onImport: (() -> Unit)? = null, onExport: (() -> Unit)? = null, onToggleTimeFormat: (() -> Unit)? = null) {
    val nav = rememberNavController()
    var refreshVersion by remember { mutableIntStateOf(0) }
    val currentCollections by rememberUpdatedState(collections)
    val currentDarkTheme by rememberUpdatedState(darkTheme)
    val currentPreferencesAvailable by rememberUpdatedState(preferencesAvailable)
    val toggleTheme by rememberUpdatedState(onToggleTheme)
    val toggleLanguage by rememberUpdatedState(onToggleLanguage)
    val toggleTimeFormat by rememberUpdatedState(onToggleTimeFormat)
    val importProfile by rememberUpdatedState(onImport)
    val exportProfile by rememberUpdatedState(onExport)
    // Home stays on the back stack. Successful creation/restoration replaces its editor/list.
    fun openCollection(id: String, replace: String? = null) {
        nav.navigate(Routes.collection(id)) {
            if (replace != null) popUpTo(replace) { inclusive = true }
            launchSingleTop = true
        }
    }
    // Creation is presented from below. Browsing is presented from the right.
    // Keep the underlying destination stationary and reverse the departing screen's motion on Back.
    NavHost(
        navController = nav,
        startDestination = Routes.HOME,
        modifier = Modifier.fillMaxSize(),
        enterTransition = {
            if (targetState.destination.route in listOf(Routes.CREATE, Routes.EDIT, Routes.CREATE_CARD, Routes.EDIT_CARD)) {
                slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it }
            } else {
                slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it }
            }
        },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = {
            if (initialState.destination.route in listOf(Routes.CREATE, Routes.EDIT, Routes.CREATE_CARD, Routes.EDIT_CARD)) {
                slideOutVertically(tween(260, easing = FastOutSlowInEasing)) { it }
            } else {
                slideOutHorizontally(tween(260, easing = FastOutSlowInEasing)) { it }
            }
        },
    ) {
        composable(Routes.HOME) {
            NavigationPage { HomeScreen(darkTheme = currentDarkTheme, onToggleTheme = { toggleTheme() }, onToggleLanguage = { toggleLanguage() },
                preferencesAvailable = currentPreferencesAvailable,
                collections = currentCollections.filterNot { it.archived }.map { HomeCollection(it.id, it.name, it.cardCount) },
                hasArchives = currentCollections.any { it.archived },
                onOpenCollection = { id -> if (nav.currentDestination?.route == Routes.HOME) openCollection(id) },
                onAddCollection = { if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.CREATE) },
                onArchives = { if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.ARCHIVES) },
                onImport = importProfile, onExport = exportProfile, onToggleTimeFormat = toggleTimeFormat) }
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
                onOpenCard = { cardId -> if (nav.currentDestination?.route == Routes.COLLECTION) nav.navigate(Routes.card(id, cardId)) }) }
        }
        composable(Routes.CREATE_CARD, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            NavigationPage { CardEditDestination(repository, id, null, onBack = { nav.popBackStack() }, onSaved = { cardId ->
                refreshVersion++
                if (nav.currentDestination?.route == Routes.CREATE_CARD) nav.navigate(Routes.card(id, requireNotNull(cardId))) {
                    popUpTo(Routes.CREATE_CARD) { inclusive = true }
                    launchSingleTop = true
                }
            }) }
        }
        composable(Routes.CARD, arguments = listOf(navArgument("id") { type = NavType.StringType }, navArgument("cardId") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            val cardId = requireNotNull(entry.arguments?.getString("cardId"))
            NavigationPage { CardViewDestination(repository, id, cardId, refreshVersion, onBack = { nav.popBackStack() },
                onEdit = { if (nav.currentDestination?.route == Routes.CARD) nav.navigate(Routes.editCard(id, cardId)) },
                onDeleted = { refreshVersion++; nav.popBackStack() }) }
        }
        composable(Routes.EDIT_CARD, arguments = listOf(navArgument("id") { type = NavType.StringType }, navArgument("cardId") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            val cardId = requireNotNull(entry.arguments?.getString("cardId"))
            NavigationPage { CardEditDestination(repository, id, cardId, onBack = { nav.popBackStack() }, onSaved = { savedId ->
                refreshVersion++
                if (savedId == null) nav.popBackStack(Routes.collection(id), inclusive = false) else nav.popBackStack()
            }) }
        }
        composable(Routes.EDIT, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            NavigationPage { TemplateEditDestination(repository, id, currentCollections,
                onBack = { nav.popBackStack() }, onSaved = { refreshVersion++; nav.popBackStack() }) }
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
    onAddCard: () -> Unit, onOpenCard: (String) -> Unit) {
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
            onSort = { fieldId, reverse, strategy, criteria -> repository.updateAdvancedSorting(id, fieldId, reverse, strategy, criteria) }, onSorted = onChanged)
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
    refreshVersion: Int, onBack: () -> Unit, onEdit: () -> Unit, onDeleted: () -> Unit) {
    val result by produceState<Result<CollectionSnapshot?>?>(null, repository, collectionId, refreshVersion) {
        value = try { Result.success(repository.snapshot(collectionId)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val snapshot = result?.getOrNull()
    val card = snapshot?.cards?.firstOrNull { it.id == cardId }
    if (snapshot != null && !snapshot.collection.archived && card != null) {
        CardViewScreen(snapshot, card, onBack, onEdit,
            onDelete = { repository.deleteCard(cardId) }, onDeleted = onDeleted)
    } else CardDestinationUnavailable(result, onBack)
}

@Composable
private fun CardEditDestination(repository: CollectionRepository, collectionId: String, cardId: String?,
    onBack: () -> Unit, onSaved: (String?) -> Unit) {
    val result by produceState<Result<CollectionSnapshot?>?>(null, repository, collectionId, cardId) {
        value = try { Result.success(repository.snapshot(collectionId)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val snapshot = result?.getOrNull()
    if (snapshot != null && !snapshot.collection.archived && (cardId == null || snapshot.cards.any { it.id == cardId })) {
        CardEditorScreen(snapshot, cardId, onBack, onSave = { values ->
            if (cardId == null) repository.createCard(collectionId, values)
            else if (repository.updateCard(cardId, values)) cardId else null
        }, onSaved = onSaved, onDelete = { repository.deleteCard(requireNotNull(cardId)) })
    } else CardDestinationUnavailable(result, onBack)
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
