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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.local.CollectionSummary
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
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("My collection")
        compose.onNodeWithTag("addField").assertIsEnabled()
        compose.onNodeWithText("Cancel").assertIsEnabled()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        awaitStage("collection creation", repository, hasText("+ Add Card"))
        val snapshot = runBlocking { repository.snapshot(repository.collections.first().single().id)!! }
        assertEquals(2, snapshot.fields.size)
        compose.onNodeWithTag("sortCards").assertIsEnabled()
        compose.onNodeWithTag("toggleSearch").assertIsEnabled()
        compose.onNodeWithText("+ Add Card").assertIsEnabled().performClick()
        awaitStage("card editor opening", repository, hasTestTag("confirmCard"))
        val primaryId = snapshot.fields.single { it.isPrimary }.id
        // The destination may be visible before its enter transition resumes it.
        // Still require automatic focus; never tap the input to make this pass.
        awaitStage("card creation autofocus", repository, hasTestTag("cardInput-$primaryId") and isFocused())
        compose.onNodeWithTag("cardInput-$primaryId").assertIsFocused().performTextInput("My first card")
        assertEquals("My first card", compose.onNodeWithTag("cardInput-$primaryId")
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        awaitStage("saved card opening in Card View", repository, hasTestTag("editCard"))
        val created = runBlocking { repository.snapshot(snapshot.collection.id)!! }
        assertEquals(1, created.cards.size)
        assertEquals("My first card", created.values.single().textValue)
        compose.onNodeWithTag("deleteCard").assertIsEnabled()
        compose.onNodeWithTag("editCard").assertIsEnabled().performClick()
        awaitStage("edit opening", repository, hasTestTag("confirmCard"))
        compose.onNodeWithText("Cancel").clickWhenStable()
        awaitStage("return from Cancel", repository, hasTestTag("editCard"))
        compose.onNodeWithTag("editCard").performClick()
        awaitStage("second edit opening", repository, hasTestTag("confirmCard"))
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        awaitStage("return from unchanged Confirm", repository, hasTestTag("editCard"))
        val final = runBlocking { repository.snapshot(snapshot.collection.id)!! }
        assertEquals(created.cards, final.cards)
        assertEquals(created.values, final.values)
        assertEquals(1, runBlocking { repository.collections.first().size })
    }
}
