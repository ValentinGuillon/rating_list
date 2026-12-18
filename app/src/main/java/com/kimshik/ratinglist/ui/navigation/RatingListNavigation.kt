package com.kimshik.ratinglist.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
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
import com.kimshik.ratinglist.R
import com.kimshik.ratinglist.data.local.CollectionRepository
import com.kimshik.ratinglist.data.local.CollectionSnapshot
import com.kimshik.ratinglist.data.local.CollectionSummary
import com.kimshik.ratinglist.ui.components.ScreenTopBar
import com.kimshik.ratinglist.ui.screens.collection.ArchivedCollectionsScreen
import com.kimshik.ratinglist.ui.screens.collection.CollectionScreen
import com.kimshik.ratinglist.ui.screens.home.HomeCollection
import com.kimshik.ratinglist.ui.screens.home.HomeScreen
import com.kimshik.ratinglist.ui.screens.template.TemplateCreationScreen
import com.kimshik.ratinglist.ui.theme.RatingListTokens
import kotlinx.coroutines.CancellationException

private object Routes {
    const val HOME = "home"
    const val CREATE = "create-collection"
    const val ARCHIVES = "archived-collections"
    const val COLLECTION = "collection/{id}"
    fun collection(id: String) = "collection/$id" // Database IDs are UUIDs.
}

@Composable
fun RatingListNavigation(repository: CollectionRepository, collections: List<CollectionSummary>,
    darkTheme: Boolean, preferencesAvailable: Boolean, onToggleTheme: () -> Unit, onToggleLanguage: () -> Unit) {
    val nav = rememberNavController()
    val currentCollections by rememberUpdatedState(collections)
    val currentDarkTheme by rememberUpdatedState(darkTheme)
    val currentPreferencesAvailable by rememberUpdatedState(preferencesAvailable)
    val toggleTheme by rememberUpdatedState(onToggleTheme)
    val toggleLanguage by rememberUpdatedState(onToggleLanguage)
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
            if (targetState.destination.route == Routes.CREATE) {
                slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it }
            } else {
                slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { it }
            }
        },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = {
            if (initialState.destination.route == Routes.CREATE) {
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
                onArchives = { if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.ARCHIVES) }) }
        }
        composable(Routes.CREATE) {
            NavigationPage { TemplateCreationScreen(currentCollections, onBack = { nav.popBackStack() },
                onCreate = { draft -> repository.createCollection(draft.name, draft.fields.map { it.toFieldDraft() }, draft.secondaryIndex()) },
                onRestore = { repository.setCollectionArchived(it, false) },
                onSaved = { id -> if (nav.currentDestination?.route == Routes.CREATE) openCollection(id, Routes.CREATE) }) }
        }
        composable(Routes.ARCHIVES) {
            NavigationPage { ArchivedCollectionsScreen(currentCollections, onBack = { nav.popBackStack() },
                onRestore = { repository.setCollectionArchived(it, false) },
                onDelete = { repository.deleteArchivedCollection(it) },
                onRestored = { id -> if (nav.currentDestination?.route == Routes.ARCHIVES) openCollection(id, Routes.ARCHIVES) }) }
        }
        composable(Routes.COLLECTION, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            NavigationPage { CollectionDestination(repository, id, onBack = { nav.popBackStack() }) }
        }
    }
}

// An opaque background per destination prevents underlying content showing through during a slide.
@Composable
private fun NavigationPage(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = RatingListTokens.colors.background, content = content)
}

@Composable
private fun CollectionDestination(repository: CollectionRepository, id: String, onBack: () -> Unit) {
    val state by produceState<Result<CollectionSnapshot?>?>(null, repository, id) {
        value = try { Result.success(repository.snapshot(id)) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }
    val result = state
    val snapshot = result?.getOrNull()
    if (snapshot != null && !snapshot.collection.archived) {
        CollectionScreen(snapshot, onBack,
            onArchive = { repository.setCollectionArchived(id, true) },
            onDelete = { repository.deleteCollection(id) }, onRemoved = onBack)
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
