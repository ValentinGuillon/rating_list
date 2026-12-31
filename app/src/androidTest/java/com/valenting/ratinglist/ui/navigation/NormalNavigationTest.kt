package com.valenting.ratinglist.ui.navigation

import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.DpRect
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.material3.Text
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.sync.SyncEditorGate
import com.valenting.ratinglist.data.sync.SyncEditorOpen
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.After
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NormalNavigationTest {
    @get:Rule val compose = createComposeRule()

    private var db: RatingListDatabase? = null
    private var editorView: View? = null
    @After fun closeDatabase() { db?.close() }

    private data class TapLayout(val bounds: DpRect, val imeBottom: Int, val imeVisible: Boolean)

    /** Match CardEditorTest's real-IME synchronization: the Compose test clock
     * does not settle the Android keyboard or the clipped button bounds. */
    private fun SemanticsNodeInteraction.clickWhenStable() {
        var previous: TapLayout? = null
        var stableSince = 0L
        compose.waitUntil(timeoutMillis = 5_000) {
            val current = try {
                if (!isDisplayed()) null else {
                    val bounds = getBoundsInRoot()
                    val insets = compose.runOnIdle { editorView?.let { ViewCompat.getRootWindowInsets(it) } }
                    if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) null
                    else TapLayout(bounds, insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0,
                        insets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
                }
            } catch (_: AssertionError) { null }
            val now = SystemClock.elapsedRealtime()
            if (current == null || current != previous) {
                previous = current
                stableSince = now
            }
            current != null && now - stableSince >= 350L
        }
        assertIsEnabled()
        performClick() // Exactly one click; a missing action must still fail the test.
    }

    /** If a required transition stalls, report both the isolated database and
     * every Compose root (including any error/confirmation dialog). */
    private fun awaitStage(stage: String, repository: CollectionRepository, matcher: SemanticsMatcher) {
        try {
            compose.waitUntil(10_000) {
                compose.onAllNodes(matcher).fetchSemanticsNodes().size == 1 &&
                    compose.onNode(matcher).isDisplayed()
            }
        } catch (e: ComposeTimeoutException) {
            val saved = runCatching {
                runBlocking {
                    withTimeout(3_000) {
                        repository.collections.first().map { collection ->
                            val snapshot = repository.snapshot(collection.id)
                            "${collection.name}: cards=${snapshot?.cards?.size}, values=${snapshot?.values?.size}"
                        }.joinToString("; ").ifEmpty { "No collections" }
                    }
                }
            }.getOrElse { "Database diagnostic failed: $it" }
            val screen = runCatching {
                val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
                roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() }
            }.getOrElse { "Screen diagnostic failed: $it" }
            // The editor logs the original caught exception with its full stack,
            // without putting implementation details in the user's error dialog.
            val editorErrors = runCatching {
                val command = "logcat -d --pid=${android.os.Process.myPid()} -s RatingListEditor:E"
                val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            }.getOrElse { "Editor log diagnostic failed: $it" }
            throw AssertionError("Navigation stalled at $stage.\nSaved data: $saved\nEditor errors:\n$editorErrors\nScreen:\n$screen", e)
        }
    }

    @Test fun collectionAndCardCreationOpenTheirDestinationsAndEditingReturns() {
        val database = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            RatingListDatabase::class.java).build().also { db = it }
        val repository = CollectionRepository(database)
        val gate = SyncEditorGate.forDatabase(database)
        fun assertEditorProtected() {
            assertTrue(runCatching { gate.requireApplicationAllowed() }.exceptionOrNull() is SyncEditorOpen)
        }
        fun awaitEditorClosed() {
            compose.waitUntil(5_000) { runCatching { gate.requireApplicationAllowed() }.isSuccess }
        }
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    val collections by repository.collections.collectAsState(initial = emptyList<CollectionSummary>())
                    RatingListNavigation(repository, collections, false, true, {}, {})
                }
            }
        }
        compose.onNodeWithContentDescription("Home menu").assertIsEnabled()
        compose.onNodeWithContentDescription("Reminders").assertIsEnabled()
        compose.onNodeWithText("+ Collection").assertIsEnabled().performClick()
        awaitStage("template opening", repository, hasTestTag("collectionName"))
        assertEditorProtected()
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("My collection")
        compose.onNodeWithTag("addField").assertIsEnabled()
        compose.onNodeWithText("Cancel").assertIsEnabled()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        awaitStage("collection creation", repository, hasText("+ Add Card"))
        awaitEditorClosed()
        val snapshot = runBlocking { repository.snapshot(repository.collections.first().single().id)!! }
        assertEquals(2, snapshot.fields.size)
        compose.onNodeWithTag("sortCards").assertIsEnabled()
        compose.onNodeWithTag("toggleSearch").assertIsEnabled()
        compose.onNodeWithText("+ Add Card").assertIsEnabled().performClick()
        awaitStage("card editor opening", repository, hasTestTag("confirmCard"))
        assertEditorProtected()
        val primaryId = snapshot.fields.single { it.isPrimary }.id
        // The destination may be visible before its enter transition resumes it.
        // Still require automatic focus; never tap the input to make this pass.
        awaitStage("card creation autofocus", repository, hasTestTag("cardInput-$primaryId") and isFocused())
        compose.onNodeWithTag("cardInput-$primaryId").assertIsFocused().performTextInput("My first card")
        assertEquals("My first card", compose.onNodeWithTag("cardInput-$primaryId")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        awaitStage("saved card opening in Card View", repository, hasTestTag("editCard"))
        awaitEditorClosed()
        val created = runBlocking { repository.snapshot(snapshot.collection.id)!! }
        assertEquals(1, created.cards.size)
        assertEquals("My first card", created.values.single().textValue)
        compose.onNodeWithTag("deleteCard").assertIsEnabled()
        compose.onNodeWithTag("editCard").assertIsEnabled().performClick()
        awaitStage("edit opening", repository, hasTestTag("confirmCard"))
        assertEditorProtected()
        compose.onNodeWithText("Cancel").clickWhenStable()
        awaitStage("return from Cancel", repository, hasTestTag("editCard"))
        awaitEditorClosed()
        compose.onNodeWithTag("editCard").performClick()
        awaitStage("second edit opening", repository, hasTestTag("confirmCard"))
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        awaitStage("return from unchanged Confirm", repository, hasTestTag("editCard"))
        awaitEditorClosed()
        val final = runBlocking { repository.snapshot(snapshot.collection.id)!! }
        assertEquals(created.cards, final.cards)
        assertEquals(created.values, final.values)
        assertEquals(1, runBlocking { repository.collections.first().size })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun restoredEditorKeepsOriginalSharedBaseInsteadOfAcceptingNewSnapshot() {
        val restoration = StateRestorationTester(compose)
        var stamp by mutableStateOf("profile/original")
        restoration.setContent {
            Text(if (rememberSyncDraftBase(stamp)) "Current draft" else "Stale draft")
        }
        compose.onNodeWithText("Current draft").assertExists()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Current draft").assertExists()
        compose.runOnIdle { stamp = "profile/remote" }
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Stale draft").assertExists()
        compose.runOnIdle { stamp = "profile/original" }
        compose.onNodeWithText("Current draft").assertExists()
    }

    @Test fun liveBrowsingRefreshesAndDeletionUsesFrozenSessionWithoutStaleConfirmation() {
        val database = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            RatingListDatabase::class.java).build().also { db = it }
        val repository = CollectionRepository(database)
        val other = CollectionRepository(database)
        val (collection, field, cards) = runBlocking {
            val id = repository.createCollection("Live library", listOf(com.valenting.ratinglist.domain.FieldDraft(
                "Title", com.valenting.ratinglist.domain.FieldType.TEXT, isPrimary = true)))
            val title = repository.snapshot(id)!!.fields.single().id
            val ids = listOf("Alpha", "Bravo", "Charlie").map { label -> repository.createCard(id,
                mapOf(title to com.valenting.ratinglist.domain.FieldValue.Text(label))) }
            Triple(id, title, ids)
        }
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                val collections by repository.collections.collectAsState(initial = emptyList<CollectionSummary>())
                RatingListNavigation(repository, collections, false, true, {}, {})
            } }
        }
        awaitStage("live collection on home", repository, hasText("Live library"))
        compose.onNodeWithText("Live library").performClick()
        awaitStage("live collection list", repository, hasTestTag("preview-${cards[1]}"))
        runBlocking { other.updateCard(cards[1], mapOf(field to com.valenting.ratinglist.domain.FieldValue.Text("Changed Bravo"))) }
        awaitStage("updated collection preview", repository, hasText("Changed Bravo"))
        compose.onNodeWithTag("preview-${cards[1]}").performClick()
        awaitStage("live detail", repository, hasTestTag("detailPage-${cards[1]}"))
        compose.onNodeWithTag("deleteCard").performClick()
        compose.onNodeWithText("Permanently delete Changed Bravo and all its values, including archived field values? This cannot be undone.").assertIsDisplayed()
        runBlocking { other.updateCard(cards[1], mapOf(field to com.valenting.ratinglist.domain.FieldValue.Text("Updated again"))) }
        awaitStage("stale delete blocked", repository, hasText("Content changed"))
        compose.onNode(hasText("Delete permanently") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        awaitStage("new value in same card", repository, hasText("Updated again"))
        assertEquals(3, runBlocking { repository.snapshot(collection)!!.cards.size })
        // The session was Alpha, Changed Bravo, Charlie; the updated title is
        // now last by sort, but deleting it must still choose Alpha, not Charlie.
        runBlocking { other.deleteCard(cards[1]) }
        awaitStage("previous surviving frozen neighbor", repository, hasTestTag("detailPage-${cards[0]}"))
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        runBlocking { other.setCollectionArchived(collection, true) }
        awaitStage("archived collection returns to Home", repository, hasText("+ Collection"))
        compose.onNodeWithTag("preview-${cards[2]}").assertDoesNotExist()
        assertTrue(runBlocking { repository.snapshot(collection)!!.collection.archived })
    }

    @Test fun hiddenCreationUsesNormalTemplateAndReturnsToCombinedHomeUntilDisabled() {
        val database = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            RatingListDatabase::class.java).build().also { db = it }
        val repository = CollectionRepository(database)
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                editorView = LocalView.current
                val collections by repository.collections.collectAsState(initial = emptyList<CollectionSummary>())
                RatingListNavigation(repository, collections, false, true, {}, {})
            } }
        }
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithTag("contactHiddenMode").performTouchInput { click() }
        compose.onNodeWithText("+ Collection").performClick()
        compose.onNodeWithText("Hidden").performClick()
        awaitStage("hidden template opening", repository, hasTestTag("collectionName") and isFocused())
        compose.onNodeWithTag("collectionName").performTextInput("My hidden collection")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        awaitStage("hidden collection creation", repository, hasText("+ Add Card"))
        val id = runBlocking { repository.collections.first().single().id }
        assertTrue(runBlocking { repository.snapshot(id)!!.collection.hidden })
        compose.onNodeWithContentDescription("Back").performClick()
        awaitStage("hidden collection on Home", repository, hasTestTag("homeCollectionTile-$id"))
        compose.onNodeWithContentDescription("Disable Hidden mode").performClick()
        compose.onNodeWithTag("homeCollectionTile-$id").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithTag("contactHiddenMode").performTouchInput { click() }
        awaitStage("hidden collection visible again", repository, hasTestTag("homeCollectionTile-$id"))
    }

    @Test fun hiddenReorderVisibilityWritesReachRepositoryBeforeOrderConfirmation() {
        val database = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            RatingListDatabase::class.java).build().also { db = it }
        val repository = CollectionRepository(database)
        val primary = com.valenting.ratinglist.domain.FieldDraft("Name", com.valenting.ratinglist.domain.FieldType.TEXT, isPrimary = true)
        val (normal, hidden) = runBlocking {
            repository.createCollection("Normal item", listOf(primary)) to
                repository.createCollection("Hidden item", listOf(primary), hidden = true)
        }
        compose.setContent {
            RatingListTheme(darkTheme = false) { RatingListLanguage(AppLanguage.ENGLISH) {
                val collections by repository.collections.collectAsState(initial = emptyList<CollectionSummary>())
                RatingListNavigation(repository, collections, false, true, {}, {})
            } }
        }
        awaitStage("normal item visible", repository, hasTestTag("homeCollectionTile-$normal"))
        compose.onNodeWithTag("homeCollectionTile-$hidden").assertDoesNotExist()
        compose.onNodeWithContentDescription("Home menu").performClick()
        compose.onNodeWithText("Contact").performClick()
        compose.onNodeWithTag("contactHiddenMode").performTouchInput { click() }
        awaitStage("combined home", repository, hasTestTag("homeCollectionTile-$hidden"))
        compose.onNodeWithText("Normal item").performTouchInput { longClick() }
        compose.onNode(hasTestTag("homeVisibility-$normal") and hasContentDescription("Hide collection")).performClick()
        awaitStage("normal item now hidden", repository, hasTestTag("homeVisibility-$normal") and hasContentDescription("Show collection") and isEnabled())
        assertTrue(runBlocking { repository.snapshot(normal)!!.collection.hidden })
        compose.onNode(hasTestTag("homeVisibility-$hidden") and hasContentDescription("Show collection")).performClick()
        awaitStage("hidden item now normal", repository, hasTestTag("homeVisibility-$hidden") and hasContentDescription("Hide collection") and isEnabled())
        assertFalse(runBlocking { repository.snapshot(hidden)!!.collection.hidden })
        compose.onNodeWithTag("homeMoveUp-$hidden").performClick()
        compose.onNodeWithContentDescription("Return").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithContentDescription("Disable Hidden mode").performClick()
        compose.onNodeWithTag("homeCollectionTile-$normal").assertDoesNotExist()
        compose.onNodeWithTag("homeCollectionTile-$hidden").assertIsDisplayed()
        val saved = runBlocking { repository.collections.first() }
        assertEquals(listOf(normal, hidden), saved.map { it.id })
        assertEquals(listOf(true, false), saved.map { it.hidden })
    }

}
