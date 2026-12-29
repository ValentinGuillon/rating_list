package com.valenting.ratinglist.ui.screens.template

import android.view.View
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.data.local.CollectionEntity
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.TemplateCreationDraft
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TemplateCreationFocusTest {
    @get:Rule val compose = createComposeRule()
    private var saves = 0
    private var restores = 0
    private var backs = 0
    private var savedId: String? = null
    private var savedDraft: TemplateCreationDraft? = null
    private var editorView: View? = null

    private fun openEditor(initialCollections: List<CollectionSummary> = emptyList(), editing: CollectionSnapshot? = null,
        afterSave: (String) -> Unit = {}) {
        var collections by mutableStateOf(initialCollections)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    TemplateCreationScreen(collections, onBack = { backs++ },
                        onCreate = { draft ->
                            saves++
                            savedDraft = draft
                            // Emulate Room's live summaries updating while the editor is still mounted.
                            val id = editing?.collection?.id ?: "new-collection"
                            collections = collections.filterNot { it.id == id } + CollectionSummary(id, draft.name,
                                CollectionRules.nameKey(draft.name), false, 0)
                            id
                        }, onRestore = { id ->
                            restores++
                            collections = collections.map { if (it.id == id) it.copy(archived = false) else it }
                        }, onSaved = { savedId = it; afterSave(it) }, editing = editing)
                }
            }
        }
        compose.waitForIdle()
        if (editing == null) {
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodes(hasTestTag("collectionName") and isFocused()).fetchSemanticsNodes().size == 1
            }
        }
        awaitStableTapTarget(compose.onNodeWithTag("collectionName"))
    }

    private data class TapLayout(val bounds: DpRect, val imeBottom: Int, val imeVisible: Boolean)

    /** Compose's virtual clock does not drive the platform keyboard animation.
     * Observe the real, clipped target bounds and IME insets before injecting a
     * touch. Do not retry clicks: a missing action must still fail its test.
     */
    private fun awaitStableTapTarget(target: SemanticsNodeInteraction) {
        var previous: TapLayout? = null
        var stableSince = 0L
        compose.waitUntil(timeoutMillis = 5_000) {
            val current = try {
                if (!target.isDisplayed()) null else {
                    val bounds = target.getBoundsInRoot()
                    val insets = compose.runOnIdle {
                        editorView?.let { ViewCompat.getRootWindowInsets(it) }
                    }
                    if (bounds.right <= bounds.left || bounds.bottom <= bounds.top) null
                    else TapLayout(bounds, insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0,
                        insets?.isVisible(WindowInsetsCompat.Type.ime()) == true)
                }
            } catch (_: AssertionError) {
                // A lazy row can temporarily disappear while the IME is resizing it.
                null
            }
            val now = SystemClock.elapsedRealtime()
            if (current == null || current != previous) {
                previous = current
                stableSince = now
            }
            current != null && now - stableSince >= 350L
        }
    }

    private fun SemanticsNodeInteraction.clickWhenStable(): SemanticsNodeInteraction {
        awaitStableTapTarget(this)
        performClick()
        return this
    }

    private fun keyboardIsVisible(): Boolean = compose.runOnIdle {
        editorView?.let { ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) } == true
    }

    private fun assumeSoftwareKeyboardVisible() {
        // The original assumption was sampled immediately after composition.
        // Give the platform IME a chance to appear before deciding to skip.
        try {
            compose.waitUntil(timeoutMillis = 3_000) { keyboardIsVisible() }
        } catch (_: ComposeTimeoutException) {
            assumeTrue("No software keyboard became visible within 3 seconds", false)
        }
    }

    private fun addFieldAndWaitForFocus(realTap: Boolean = false): SemanticsNodeInteraction {
        val existingTags = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()
            .map { it.config[SemanticsProperties.TestTag] }.toSet()
        val add = compose.onNodeWithTag("addField")
        if (realTap) {
            awaitStableTapTarget(add)
            add.performTouchInput { click() }
        } else add.clickWhenStable()
        compose.waitUntil(timeoutMillis = 5_000) {
            val nodes = compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes()
            nodes.size == 1 && nodes.single().config[SemanticsProperties.TestTag].let {
                it.startsWith("fieldName-") && it != "fieldName-primary" &&
                    it != "fieldName-default-rating" && it !in existingTags
            }
        }
        return compose.onNode(isFocused() and hasSetTextAction()).assertIsFocused()
    }

    @Test fun primarySelectorAppearsBeforeSecondarySelector() {
        openEditor()
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("Anime")
        compose.onNodeWithText("Secondary field").assertExists()
        val selector = compose.onNodeWithTag("secondaryPreview").getUnclippedBoundsInRoot()
        val primary = compose.onNodeWithTag("primarySelection").getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(primary.bottom <= selector.top)
    }

    @Test fun secondaryFieldDashClearsTheSelection() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        // The selector's test tag belongs to its Box, not the inner Button.
        // Match the actual clickable descendant and verify both labels.
        val selector = compose.onNode(hasAnyAncestor(hasTestTag("secondaryPreview")) and hasClickAction())
        selector.assertTextEquals("Rating").clickWhenStable()
        compose.onNodeWithText("-", substring = false).clickWhenStable()
        selector.assertTextEquals("-")
        compose.onNodeWithText("Confirm").clickWhenStable()
        compose.runOnIdle {
            assertEquals(null, requireNotNull(savedDraft).secondaryId)
            assertEquals(listOf("Name", "Rating"), requireNotNull(savedDraft).fields.map { it.name })
        }
    }

    @Test fun collectionNameAutofocusAndConfirmRequiresValidDraft() {
        openEditor()
        val name = compose.onNodeWithTag("collectionName").assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").assertIsNotEnabled()
        name.performTextInput("Films")
        compose.onNodeWithTag("templateConfirm").assertIsEnabled()
        name.performTextReplacement("")
        compose.onNodeWithTag("templateConfirm").assertIsNotEnabled()
        val label = compose.onNodeWithTag("primarySelectorLabel")
        awaitStableTapTarget(label)
        label.performTouchInput { click() }
        name.assertIsNotFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Enter a collection name.")
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun tappingALabelBlursTheCollectionName() {
        openEditor()
        val label = compose.onNodeWithTag("primarySelectorLabel")
        awaitStableTapTarget(label)
        label.performTouchInput { click() }
        compose.onNodeWithTag("collectionName").assertIsNotFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Enter a collection name.")
    }

    @Test fun realAddFieldTapsTransferFocusToEachNewName() {
        openEditor()
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("Anime")
        val ids = mutableSetOf<String>()
        repeat(5) { index ->
            // Explicit touch injection exercises the root pointer-input tap-away handler.
            val name = addFieldAndWaitForFocus(realTap = true)
            val tag = name.fetchSemanticsNode().config[SemanticsProperties.TestTag]
            org.junit.Assert.assertTrue(ids.add(tag))
            name.assertIsFocused()
            compose.onNodeWithTag("templateValidation").assertDoesNotExist()
            name.performTextInput("Field ${index + 1}")
            name.assertIsFocused()
        }
        compose.onNodeWithText("Confirm").assertIsEnabled()
    }

    @Test fun addingWhileEmptyNameFocusedChecksOnlyThePreviousInput() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        val previous = addFieldAndWaitForFocus(realTap = true)
        val oldTag = previous.fetchSemanticsNode().config[SemanticsProperties.TestTag]
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        val next = addFieldAndWaitForFocus(realTap = true)
        val newTag = next.fetchSemanticsNode().config[SemanticsProperties.TestTag]
        org.junit.Assert.assertNotEquals(oldTag, newTag)
        org.junit.Assert.assertTrue(newTag.startsWith("fieldName-"))
        next.assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Every field needs a name.")
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun systemBackStillUnfocusesAfterRealAddFieldTap() {
        openEditor()
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("Anime")
        // Skip the IME-specific part in environments without a software keyboard.
        assumeSoftwareKeyboardVisible()
        val name = addFieldAndWaitForFocus(realTap = true)
        org.junit.Assert.assertTrue(name.fetchSemanticsNode().config[SemanticsProperties.TestTag].startsWith("fieldName-"))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.runOnIdle {
                editorView?.let { ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) } == true
            }
        }
        name.assertIsFocused()
        Espresso.pressBack()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("templateValidation").assertTextEquals("Every field needs a name.")
        compose.runOnIdle { assertEquals(0, backs); assertEquals(0, saves) }
    }

    @Test fun focusedFieldControlsRemainInsideTheListViewport() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        repeat(3) { index ->
            addFieldAndWaitForFocus().performTextInput("Field ${index + 1}")
        }
        val name = compose.onNode(isFocused() and hasSetTextAction())
        val fieldId = name.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
        val group = compose.onNodeWithTag("fieldControls-$fieldId", useUnmergedTree = true)
        val viewport = compose.onNodeWithTag("templateFields", useUnmergedTree = true)
        // A very small viewport cannot physically show all three controls at once.
        val groupBounds = group.getUnclippedBoundsInRoot()
        val viewportBounds = viewport.getUnclippedBoundsInRoot()
        assumeTrue(groupBounds.bottom - groupBounds.top <= viewportBounds.bottom - viewportBounds.top)
        compose.waitUntil(timeoutMillis = 5_000) {
            val controls = group.getUnclippedBoundsInRoot()
            val visible = viewport.getUnclippedBoundsInRoot()
            controls.top >= visible.top - 1.dp && controls.bottom <= visible.bottom + 1.dp
        }
        name.assertIsFocused()
    }

    @Test fun primaryHasNoActionsAndFirstOptionalFieldCannotMoveUp() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        val id = "default-rating"
        compose.onNodeWithTag("templateFields").performScrollToKey("primary")
        compose.onNodeWithTag("fieldMoveUp-primary").assertDoesNotExist()
        compose.onNodeWithTag("fieldMoveDown-primary").assertDoesNotExist()
        compose.onNodeWithTag("fieldRemove-primary").assertDoesNotExist()
        compose.onNodeWithTag("templateFields").performScrollToKey(id)
        compose.onNodeWithTag("fieldMoveUp-$id").assertIsNotEnabled()
        compose.onNodeWithTag("fieldMoveDown-$id").assertIsNotEnabled()
        compose.onNodeWithTag("fieldRemove-$id").assertIsEnabled()
    }

    @Test fun reorderKeepsTheMovedArrowAtTheSameScreenPosition() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        val ids = List(8) { index ->
            val name = addFieldAndWaitForFocus()
            val id = name.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
            name.performTextInput("Field ${index + 1}")
            id
        }
        // Tap the list's horizontal padding to clear focus before checking scroll anchoring.
        val list = compose.onNodeWithTag("templateFields")
        awaitStableTapTarget(list)
        list.performTouchInput { click(Offset(2f, center.y)) }
        compose.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
        val id = ids[3]
        compose.onNodeWithTag("templateFields").performScrollToKey(id)
        val arrow = compose.onNodeWithTag("fieldMoveUp-$id")
        awaitStableTapTarget(arrow)
        val before = arrow.getUnclippedBoundsInRoot().top
        repeat(2) {
            arrow.assertIsEnabled().clickWhenStable()
            compose.waitForIdle()
            val after = arrow.getUnclippedBoundsInRoot().top
            org.junit.Assert.assertTrue("Moved arrow drifted: $before -> $after", after >= before - 2.dp && after <= before + 2.dp)
        }
        compose.onNodeWithTag("fieldMoveDown-$id").assertIsEnabled().clickWhenStable()
        compose.waitForIdle()
        val after = arrow.getUnclippedBoundsInRoot().top
        org.junit.Assert.assertTrue(after >= before - 2.dp && after <= before + 2.dp)
    }

    @Test fun newFieldStaysNeutralUntilSelectorClearsItsFocus() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        addFieldAndWaitForFocus(realTap = true).assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNode(hasText("Text") and hasClickAction() and isEnabled()).clickWhenStable()
        compose.onNodeWithText("Number(s)").clickWhenStable()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("templateValidation").assertTextEquals("Every field needs a name.")
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun activeCollectionDuplicateIsInformationalAndCanSave() {
        openEditor(listOf(CollectionSummary("existing", "Anime", "anime", false, 3),
            CollectionSummary("other", "ANIME", "anime", false, 7)))
        val name = compose.onNodeWithTag("collectionName")
        name.performTextInput(" ANIME ")
        name.assertIsFocused()
        compose.onNodeWithText("This collection name is already in use.").assertExists()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").assertIsEnabled()
        name.performTextReplacement("Series")
        compose.onNodeWithText("This collection name is already in use.").assertDoesNotExist()
        name.performTextReplacement("Anime")
        compose.onNodeWithText("This collection name is already in use.").assertExists()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Duplicate collection name").assertExists()
        compose.onNodeWithTag("duplicateCollection-existing").assertExists()
        compose.onNodeWithText("3 cards").assertExists()
        compose.onNodeWithText("7 cards").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithText("Keep editing").clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("confirmDuplicateCollection").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals("Anime", savedDraft?.name) }
    }

    @Test fun duplicateFieldsWarnOnlyAtConfirmationAndCanBeKept() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        val name = addFieldAndWaitForFocus()
        name.performTextInput("Name")
        name.assertIsFocused()
        compose.onNodeWithText("Duplicate fields").assertDoesNotExist()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").assertIsEnabled().clickWhenStable()
        compose.onNodeWithText("Duplicate fields").assertExists()
        compose.onNodeWithText("1. Name — Text").assertExists()
        compose.onNodeWithText("3. Name — Text").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("keepDuplicateFields").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            val duplicate = requireNotNull(savedDraft).fields.filter { it.name == "Name" }
            assertEquals(2, duplicate.size)
            assertEquals(2, duplicate.map { it.id }.distinct().size)
            assertEquals(listOf(FieldType.TEXT, FieldType.TEXT), duplicate.map { it.type })
        }
    }

    @Test fun duplicateDialogCanRemoveAnUnwantedNewField() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        val name = addFieldAndWaitForFocus()
        val id = name.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
        name.performTextInput("Name")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("duplicateFieldList").performScrollToKey(id)
        compose.onNodeWithTag("removeDuplicate-$id").clickWhenStable()
        compose.onNodeWithText("Duplicate fields").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(listOf("Name", "Rating"), savedDraft!!.fields.map { it.name })
        }
    }

    @Test fun committedCollectionNavigationRetryDoesNotCreateAnotherCollection() {
        var attempts = 0
        openEditor(afterSave = { id ->
            assertEquals("new-collection", id)
            assertEquals(android.os.Looper.getMainLooper(), android.os.Looper.myLooper())
            attempts++
            if (attempts == 1) error("Simulated post-commit navigation failure")
        })
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("My collection")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("retrySavedNavigation").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("Saved successfully").assertIsDisplayed()
        compose.onNodeWithText("Could not save").assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(1, attempts) }
        compose.onNodeWithTag("retrySavedNavigation").performClick()
        compose.waitUntil(5_000) { compose.runOnIdle { attempts == 2 } }
        compose.onNodeWithTag("retrySavedNavigation").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, saves); assertEquals("new-collection", savedId) }
    }

    @Test fun successfulSaveDoesNotRevealTheNewCollectionsOwnNameAsADuplicate() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        compose.onNodeWithText("Confirm").clickWhenStable()
        compose.waitUntil(timeoutMillis = 5_000) { compose.runOnIdle { savedId != null } }
        compose.runOnIdle { assertEquals(1, saves); assertEquals("new-collection", savedId) }
        // Keep the departing editor mounted, as navigation does during an animation.
        compose.onNodeWithText("This collection name is already in use.").assertDoesNotExist()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
    }

    @Test fun cancelUntouchedEditorDoesNotRevealRequiredNameDuringExit() {
        openEditor()
        compose.onNodeWithText("Cancel").clickWhenStable()
        compose.runOnIdle { assertEquals(1, backs); assertEquals(0, saves) }
        compose.onNodeWithText("Enter a collection name.").assertDoesNotExist()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
    }

    @Test fun discardDialogAndExitDoNotRevealNewRequiredNameErrors() {
        openEditor()
        // A whitespace-only name modifies the raw draft but is still missing
        // under the same trimmed-name validation as an empty string. This avoids
        // blurring another empty input or racing the new row's autofocus scroll.
        val name = compose.onNodeWithTag("collectionName")
        name.assertIsFocused().performTextInput(" ")
        name.assertIsFocused()
        assertEquals(" ", name.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Cancel").clickWhenStable()
        compose.onNodeWithText("Discard changes?").assertIsDisplayed()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Discard").clickWhenStable()
        compose.runOnIdle { assertEquals(1, backs); assertEquals(0, saves) }
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Enter a collection name.").assertDoesNotExist()
    }

    @Test fun archivedMatchOffersExplicitRestoreOnBlur() {
        openEditor(listOf(CollectionSummary("archived", "Anime", "anime", true, 0)))
        compose.onNodeWithTag("collectionName").performTextInput("anime")
        compose.onNodeWithTag("collectionName").assertIsFocused()
        compose.onNodeWithText("A collection with this name is archived. Restore it or continue creating a new collection.").assertExists()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        val list = compose.onNodeWithTag("templateFields")
        awaitStableTapTarget(list)
        list.performTouchInput { click(Offset(2f, center.y)) }
        compose.onNodeWithText("Restore collection?").assertExists()
        compose.runOnIdle { assertEquals(null, savedId); assertEquals(0, saves) }
        compose.onNodeWithTag("restoreCollection-archived").clickWhenStable()
        compose.runOnIdle { assertEquals("archived", savedId); assertEquals(0, saves) }
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
    }

    @Test fun ignoringArchivedCollectionMatchKeepsDraftAndRemovesBlueFeedback() {
        openEditor(listOf(CollectionSummary("archived", "Anime", "anime", true, 0)))
        compose.onNodeWithTag("collectionName").performTextInput("anime")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("ignoreArchiveMatch").clickWhenStable()
        compose.onNodeWithText("A collection with this name is archived. Restore it or continue creating a new collection.").assertDoesNotExist()
        compose.onNodeWithText("This collection name is already in use.").assertExists()
        compose.runOnIdle { assertEquals(null, savedId); assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Archived · 0 cards").assertExists()
        compose.onNodeWithTag("confirmDuplicateCollection").clickWhenStable()
        compose.runOnIdle { assertEquals("new-collection", savedId); assertEquals(1, saves) }
    }

    @Test fun multipleArchivedCollectionsRestoreOnlyTheSelectedId() {
        openEditor(listOf(CollectionSummary("old-a", "Anime", "anime", true, 1),
            CollectionSummary("old-b", "Anime", "anime", true, 2)))
        compose.onNodeWithTag("collectionName").performTextInput("anime")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("archiveMatchList").performScrollToKey("old-b")
        compose.onNodeWithTag("restoreCollection-old-b").clickWhenStable()
        compose.runOnIdle { assertEquals("old-b", savedId); assertEquals(0, saves) }
    }

    @Test fun systemBackDismissesVisibleKeyboardAndChecksTheNameWithoutNavigating() {
        openEditor()
        // Some instrumentation environments use a hardware keyboard. Only run
        // this device-specific assertion if a real software IME is visible.
        assumeSoftwareKeyboardVisible()
        compose.onNodeWithTag("collectionName").assertIsFocused()
        Espresso.pressBack()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("collectionName").assertIsNotFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Enter a collection name.")
        compose.runOnIdle { assertEquals(0, backs); assertEquals(0, saves) }
    }

    @Test fun newCollectionDefaultsToChoiceAndSecondaryPreview() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        compose.onNodeWithText("Confirm").clickWhenStable()
        compose.runOnIdle {
            val draft = requireNotNull(savedDraft)
            assertEquals(listOf("Name", "Rating"), draft.fields.map { it.name })
            assertEquals(FieldType.CHOICE, draft.fields[1].type)
            org.junit.Assert.assertTrue(draft.fields[1].sortable)
            assertEquals(draft.fields[1].id, draft.secondaryId)
        }
    }

    @Test fun newFieldCanUseIndependentYears() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        addFieldAndWaitForFocus().performTextInput("Release years")
        compose.onNode(hasText("Text") and hasClickAction() and isEnabled()).clickWhenStable()
        compose.onNodeWithText("Date(s)", substring = false).clickWhenStable()
        compose.onNodeWithText("Confirm").clickWhenStable()
        compose.runOnIdle { assertEquals(FieldType.DATE, requireNotNull(savedDraft).fields.last().type) }
    }

    private fun existingEditor(additionalCollections: List<CollectionSummary> = emptyList()) {
        val collection = CollectionEntity("films", "Films", "films")
        val snapshot = CollectionSnapshot(collection, listOf(
            FieldEntity("name", "films", "Name", "name", FieldType.TEXT.name, 0, true, isPrimary = true),
            FieldEntity("review", "films", "Review", "review", FieldType.LONG_TEXT.name, 1, true),
            FieldEntity("release", "films", "Release", "release", FieldType.DATE.name, 2, true, archived = true),
        ), emptyList(), emptyList(), emptyList())
        openEditor(listOf(CollectionSummary("films", "Films", "films", false, 0)) + additionalCollections, editing = snapshot)
    }

    @Test fun sortableTogglesDirectlyAndPrimaryRemainsLocked() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        // This test checks the toggle and persistence, not input handoff. End
        // the text editing session before moving the list to the toggle.
        val list = compose.onNodeWithTag("templateFields")
        awaitStableTapTarget(list)
        list.performTouchInput { click(Offset(2f, center.y)) }
        compose.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
        awaitStableTapTarget(list)
        list.performScrollToKey("primary")
        compose.onNodeWithTag("fieldSortable-primary").assertIsNotEnabled()
        list.performScrollToKey("default-rating")
        val toggle = compose.onNodeWithTag("fieldSortable-default-rating").performScrollTo()
        toggle.assertTextEquals("Yes").clickWhenStable()
        toggle.assertTextEquals("No").clickWhenStable()
        toggle.assertTextEquals("Yes").clickWhenStable()
        toggle.assertTextEquals("No")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.runOnIdle {
            assertEquals(false, requireNotNull(savedDraft).fields.last().sortable)
            assertEquals(true, requireNotNull(savedDraft).fields.first().sortable)
        }
    }

    @Test fun modifiedTemplateRequiresConfirmationAndCanKeepEditing() {
        existingEditor()
        compose.onNodeWithTag("templateFields").performScrollToKey("review")
        compose.onNodeWithTag("fieldSortable-review").clickWhenStable().assertTextEquals("No")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.onNodeWithTag("templateChangeList").performScrollToKey("comparison-active-review")
        compose.onNodeWithTag("comparison-active-before-review-sortable").assertTextEquals("Sortable: Yes")
        compose.onNodeWithTag("comparison-active-after-review-sortable").assertTextEquals("Sortable: No")
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("cancelTemplateChanges").clickWhenStable()
        compose.onNodeWithTag("fieldSortable-review").assertTextEquals("No")
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(false, requireNotNull(savedDraft).fields.last().sortable)
        }
    }

    @Test fun editingTemplateWithAlreadyAcceptedCollectionNameDoesNotWarn() {
        existingEditor(listOf(CollectionSummary("same-active", "Films", "films", false, 4),
            CollectionSummary("same-archived", "FILMS", "films", true, 6)))
        compose.onNodeWithText("This collection name is already in use.").assertDoesNotExist()
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("templateFields").performScrollToKey("review")
        compose.onNodeWithTag("fieldSortable-review").clickWhenStable().assertTextEquals("No")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.onNodeWithTag("duplicateCollectionList").assertDoesNotExist()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, restores) }
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals("Films", savedDraft?.name); assertEquals(0, restores) }
    }

    @Test fun changingTemplateNameToArchivedNameWarnsWithoutOfferingRestore() {
        existingEditor(listOf(CollectionSummary("old-anime", "Anime", "anime", true, 6)))
        val name = compose.onNodeWithTag("collectionName")
        name.clickWhenStable().assertIsFocused().performTextReplacement("Anime")
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertExists()
        compose.onNodeWithText("A collection with this name is archived. Restore it or continue creating a new collection.").assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        compose.onNodeWithTag("restoreCollection-old-anime").assertDoesNotExist()
        compose.onNodeWithText("Archived collections will remain archived.", substring = true).assertExists()
        compose.onNodeWithTag("duplicateCollectionList").performScrollToKey("old-anime")
        compose.onNodeWithText("Archived · 6 cards").assertExists()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, restores) }
        compose.onNodeWithTag("cancelTemplateChanges").clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals("Anime", savedDraft?.name); assertEquals(0, restores); assertEquals("films", savedId) }
    }

    @Test fun changingTemplateNameBackToOriginalClearsBothWarnings() {
        existingEditor(listOf(CollectionSummary("same-active", "Films", "films", false, 4),
            CollectionSummary("same-archived", "Films", "films", true, 6),
            CollectionSummary("active-anime", "Anime", "anime", false, 8),
            CollectionSummary("archived-anime", "Anime", "anime", true, 3)))
        val name = compose.onNodeWithTag("collectionName")
        name.clickWhenStable().assertIsFocused().performTextReplacement("Anime")
        compose.onNodeWithText("This collection name is already in use.").assertExists()
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertExists()
        name.performTextReplacement("Films")
        compose.onNodeWithText("This collection name is already in use.").assertDoesNotExist()
        compose.onNodeWithText("This name is used in the collection archives.", substring = true).assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertDoesNotExist()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, restores); assertEquals(1, backs) }
    }

    @Test fun changingTemplateNameToActiveAndArchivedDuplicatesListsBothCounts() {
        existingEditor(listOf(CollectionSummary("active-anime", "Anime", "anime", false, 8),
            CollectionSummary("archived-anime", "Anime", "anime", true, 3)))
        compose.onNodeWithTag("collectionName").clickWhenStable().assertIsFocused().performTextReplacement("Anime")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.onNodeWithText("Restore collection?").assertDoesNotExist()
        compose.onNodeWithText("Archived collections will remain archived.", substring = true).assertExists()
        compose.onNodeWithTag("duplicateCollectionList").performScrollToKey("active-anime")
        compose.onNodeWithText("8 cards").assertExists()
        compose.onNodeWithTag("duplicateCollectionList").performScrollToKey("archived-anime")
        compose.onNodeWithText("Archived · 3 cards").assertExists()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, restores) }
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals("Anime", savedDraft?.name); assertEquals(0, restores) }
    }

    @Test fun revertedTemplateClosesWithoutPromptOrWrite() {
        existingEditor()
        compose.onNodeWithTag("templateFields").performScrollToKey("review")
        compose.onNodeWithTag("fieldSortable-review").clickWhenStable().clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun fieldRecoveryUsesSingleFinalConfirmation() {
        existingEditor()
        compose.onNodeWithTag("fieldArchives").clickWhenStable()
        compose.onNodeWithText("Changes take effect only when you confirm the template.").assertDoesNotExist()
        compose.onNodeWithText("Restore").clickWhenStable()
        compose.onNodeWithText("Close").clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.onNodeWithTag("templateChangeList").performScrollToKey("comparison-active-release")
        compose.onNodeWithTag("comparison-active-after-release-modified").assertExists()
        compose.onNodeWithText("Restore", substring = false).assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(listOf("name", "review", "release"), requireNotNull(savedDraft).fields.map { it.id })
        }
    }

    @Test fun matchingArchivedFieldCanBeIgnoredWithoutRestoring() {
        existingEditor()
        val name = addFieldAndWaitForFocus()
        val id = name.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
        name.performTextInput("Release")
        compose.onNodeWithText("A field with this name is archived. Restore it or create a separate field.").assertExists()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithText("Restore archived field?").assertExists()
        compose.onNodeWithTag("ignoreArchiveMatch").clickWhenStable()
        compose.onNodeWithText("A field with this name is archived. Restore it or create a separate field.").assertDoesNotExist()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(listOf("name", "review", id), savedDraft!!.fields.map { it.id })
            assertEquals(FieldType.TEXT, savedDraft!!.fields.last().type)
        }
    }

    @Test fun matchingArchivedFieldExplicitRestoreUsesOriginalIdAndType() {
        existingEditor()
        val name = addFieldAndWaitForFocus()
        name.performTextInput("Release")
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("restoreMatchedField-release").clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("templateChangeList").performScrollToKey("comparison-active-release")
        compose.onNodeWithTag("comparison-active-after-release-modified").assertExists()
        compose.onNodeWithText("Restore", substring = false).assertExists()
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(listOf("name", "review", "release"), savedDraft!!.fields.map { it.id })
            assertEquals(FieldType.DATE, savedDraft!!.fields.last().type)
        }
    }

    @Test fun newChoiceScaleUsesRowEditorAndReturnsOrderedLabels() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        val list = compose.onNodeWithTag("templateFields")
        awaitStableTapTarget(list)
        list.performTouchInput { click(Offset(2f, center.y)) }
        compose.onNodeWithTag("templateFields").performScrollToKey("default-rating")
        compose.onNodeWithText("Choices (16)").clickWhenStable()
        val addRating = compose.onNodeWithTag("addRating")
        awaitStableTapTarget(addRating)
        addRating.performTouchInput { click() }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().any {
                it.config[SemanticsProperties.TestTag].startsWith("choiceLabel-")
            }
        }
        compose.onNode(isFocused() and hasSetTextAction()).performTextInput("F")
        compose.onNodeWithTag("confirmChoiceScale").clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.runOnIdle {
            val field = requireNotNull(savedDraft).fields.last()
            assertEquals(CollectionRules.defaultRatings + "F", field.choiceLabels)
            assertEquals(null, field.choiceEdit)
        }
    }

    @Test fun choosingChoiceAsPrimaryClearsSecondaryAndMovesTheRoleAndControls() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        val selector = compose.onNode(hasAnyAncestor(hasTestTag("primarySelection")) and hasClickAction())
        selector.assertTextEquals("Name").clickWhenStable()
        compose.onNodeWithTag("primaryOption-default-rating").clickWhenStable()
        selector.assertTextEquals("Rating")
        compose.onNode(hasAnyAncestor(hasTestTag("secondaryPreview")) and hasClickAction()).assertTextEquals("-")
        val list = compose.onNodeWithTag("templateFields")
        list.performScrollToKey("default-rating")
        compose.onNodeWithTag("fieldSortable-default-rating").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("fieldRemove-default-rating").assertDoesNotExist()
        list.performScrollToKey("primary")
        compose.onNodeWithTag("fieldRemove-primary").assertIsEnabled()
        compose.onNodeWithTag("fieldSortable-primary").performScrollTo().assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.runOnIdle {
            val saved = requireNotNull(savedDraft)
            assertEquals(listOf("default-rating", "primary"), saved.fields.map { it.id })
            assertEquals(FieldType.CHOICE, saved.fields.first().type)
            assertEquals(true, saved.fields.first().primary)
            assertEquals(true, saved.fields.first().sortable)
            assertEquals(false, saved.fields.last().sortable)
            assertEquals(null, saved.secondaryId)
        }
    }

    @Test fun newlyCreatedPrimaryMayChangeTypeWhileRemainingSortable() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Numbers")
        val list = compose.onNodeWithTag("templateFields")
        // Dismiss the keyboard before testing the type dropdown.
        val label = compose.onNodeWithTag("primarySelectorLabel")
        awaitStableTapTarget(label)
        label.performTouchInput { click() }
        list.performScrollToKey("primary")
        val type = compose.onNode(hasAnyAncestor(hasTestTag("fieldType-primary")) and hasClickAction() and hasText("Text"))
        type.performScrollTo().clickWhenStable()
        compose.onNodeWithText("Number(s)", substring = false).clickWhenStable()
        compose.onNodeWithTag("fieldSortable-primary").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.runOnIdle {
            assertEquals(FieldType.NUMBER, requireNotNull(savedDraft).fields.first().type)
            assertEquals(true, requireNotNull(savedDraft).fields.first().sortable)
        }
    }

    @Test fun summaryReportsAddArchiveAndRenameTogetherWithoutWritingUntilConfirmed() {
        existingEditor()
        val name = compose.onNodeWithTag("collectionName")
        name.clickWhenStable().performTextReplacement("Cinema")
        val added = addFieldAndWaitForFocus()
        val addedId = added.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
        added.performTextInput("Country")
        val list = compose.onNodeWithTag("templateFields")
        // Dismiss the platform IME before tapping the row header actions.
        awaitStableTapTarget(list)
        list.performTouchInput { click(Offset(2f, center.y)) }
        list.performScrollToKey("review")
        compose.onNodeWithTag("fieldRemove-review").clickWhenStable()
        compose.onNodeWithText("Archive", substring = false).clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        val summary = compose.onNodeWithTag("templateChangeList")
        summary.performScrollToKey("comparison-active-$addedId")
        compose.onNodeWithText("2. Country — Text").assertExists()
        compose.onNodeWithText("New field").assertExists()
        compose.onNodeWithTag("comparison-active-before-$addedId-empty").assertExists()
        summary.performScrollToKey("comparison-active-review")
        compose.onNodeWithTag("comparison-active-before-review-removed").assertExists()
        compose.onNodeWithTag("comparison-active-after-review-empty").assertExists()
        compose.onNodeWithText("Archive", substring = false).assertExists()
        compose.onNodeWithText("Cards using this field: 0").assertExists()
        summary.performScrollToKey("comparison-collection-name")
        compose.onNodeWithTag("comparison-collection-before").assertTextEquals("Films")
        compose.onNodeWithTag("comparison-collection-after").assertTextEquals("Cinema")
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("cancelTemplateChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals("Cinema", savedDraft?.name)
            assertEquals(com.valenting.ratinglist.domain.FieldRemoval.ARCHIVE, savedDraft?.removals?.get("review"))
            assertEquals(listOf("Name", "Country"), savedDraft?.fields?.map { it.name })
        }
    }

    @Test fun addedThenRemovedFieldDoesNotOpenSummaryOrWrite() {
        existingEditor()
        val added = addFieldAndWaitForFocus()
        val id = added.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
        added.performTextInput("Temporary")
        val list = compose.onNodeWithTag("templateFields")
        awaitStableTapTarget(list)
        list.performTouchInput { click(Offset(2f, center.y)) }
        list.performScrollToKey(id)
        compose.onNodeWithTag("fieldRemove-$id").clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("templateChangeSummary").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun deliberateFieldMoveHighlightsOnlyTheMovedFieldInConfirmation() {
        val data = CollectionSnapshot(CollectionEntity("films", "Films", "films"), listOf(
            FieldEntity("name", "films", "Name", "name", FieldType.TEXT.name, 0, true, isPrimary = true),
            FieldEntity("a", "films", "First", "first", FieldType.TEXT.name, 1, true),
            FieldEntity("b", "films", "Second", "second", FieldType.TEXT.name, 2, true),
            FieldEntity("c", "films", "Third", "third", FieldType.TEXT.name, 3, true)
        ), emptyList(), emptyList(), emptyList())
        openEditor(editing = data)
        val fields = compose.onNodeWithTag("templateFields")
        fields.performScrollToKey("c")
        compose.onNodeWithTag("fieldMoveUp-c").clickWhenStable()
        fields.performScrollToKey("c")
        compose.onNodeWithTag("fieldMoveUp-c").clickWhenStable()
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        val summary = compose.onNodeWithTag("templateChangeList")
        summary.performScrollToKey("comparison-active-a")
        compose.onNodeWithTag("comparison-active-before-a-unchanged").assertExists()
        compose.onNodeWithTag("comparison-active-after-a-unchanged").assertExists()
        compose.onNodeWithTag("comparison-active-after-a-modified").assertDoesNotExist()
        summary.performScrollToKey("comparison-active-b")
        compose.onNodeWithTag("comparison-active-before-b-unchanged").assertExists()
        compose.onNodeWithTag("comparison-active-after-b-unchanged").assertExists()
        summary.performScrollToKey("comparison-active-split-before-c")
        compose.onNodeWithTag("comparison-active-before-c-modified").assertExists()
        compose.onNodeWithTag("comparison-active-after-c-empty").assertExists()
        compose.onNodeWithText("New position: 2").assertExists()
        summary.performScrollToKey("comparison-active-split-after-c")
        compose.onNodeWithTag("comparison-active-before-c-empty").assertExists()
        compose.onNodeWithTag("comparison-active-after-c-modified").assertExists()
        compose.onNodeWithText("Previous position: 4").assertExists()
        compose.onNodeWithTag("cancelTemplateChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").clickWhenStable()
        compose.onNodeWithTag("confirmTemplateChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(listOf("name", "c", "a", "b"), savedDraft?.fields?.map { it.id })
        }
    }

}
