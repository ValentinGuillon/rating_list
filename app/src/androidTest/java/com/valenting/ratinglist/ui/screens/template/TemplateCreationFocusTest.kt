package com.valenting.ratinglist.ui.screens.template

import android.view.View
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
    private var backs = 0
    private var savedId: String? = null
    private var savedDraft: TemplateCreationDraft? = null
    private var editorView: View? = null

    private fun openEditor(initialCollections: List<CollectionSummary> = emptyList(), editing: CollectionSnapshot? = null) {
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
                            collections = collections.map { if (it.id == id) it.copy(archived = false) else it }
                        }, onSaved = { savedId = it }, editing = editing)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun secondaryPreviewAppearsBeforePrimaryField() {
        openEditor()
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("Anime")
        compose.onNodeWithText("Secondary preview").assertExists()
        val selector = compose.onNodeWithTag("secondaryPreview").getUnclippedBoundsInRoot()
        val primary = compose.onNodeWithText("Primary field").getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(selector.bottom <= primary.top)
    }

    @Test fun collectionNameAutofocusAndConfirmationRevealsRequiredError() {
        openEditor()
        compose.onNodeWithTag("collectionName").assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Confirm").assertIsEnabled().performClick()
        compose.onNodeWithTag("collectionName").assertIsNotFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Enter a collection name.")
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun tappingALabelBlursTheCollectionName() {
        openEditor()
        compose.onNodeWithText("Primary field").performTouchInput { click() }
        compose.onNodeWithTag("collectionName").assertIsNotFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Enter a collection name.")
    }

    @Test fun realAddFieldTapsTransferFocusToEachNewName() {
        openEditor()
        compose.onNodeWithTag("collectionName").assertIsFocused().performTextInput("Anime")
        val ids = mutableSetOf<String>()
        repeat(5) { index ->
            // Unlike performClick(), this exercises the root pointer-input tap-away handler.
            compose.onNodeWithTag("addField").performTouchInput { click() }
            compose.waitUntil(timeoutMillis = 5_000) {
                val nodes = compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes()
                nodes.size == 1 && nodes.single().config[SemanticsProperties.TestTag]
                    .let { it.startsWith("fieldName-") && it !in ids }
            }
            val name = compose.onNode(isFocused() and hasSetTextAction())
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
        compose.onNodeWithTag("addField").performTouchInput { click() }
        val previous = compose.onNode(isFocused() and hasSetTextAction())
        val oldTag = previous.fetchSemanticsNode().config[SemanticsProperties.TestTag]
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithTag("addField").performTouchInput { click() }
        val next = compose.onNode(isFocused() and hasSetTextAction())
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
        assumeTrue(compose.runOnIdle {
            editorView?.let { ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) } == true
        })
        compose.onNodeWithTag("addField").performTouchInput { click() }
        val name = compose.onNode(isFocused() and hasSetTextAction())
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
            compose.onNodeWithText("+ Field").performClick()
            compose.onNode(isFocused() and hasSetTextAction()).performTextInput("Field ${index + 1}")
        }
        val name = compose.onNode(isFocused() and hasSetTextAction())
        val fieldId = name.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
        val group = compose.onNodeWithTag("fieldControls-$fieldId", useUnmergedTree = true)
        val viewport = compose.onNodeWithTag("templateFields", useUnmergedTree = true)
        // A very small viewport cannot physically show all three controls at once.
        assumeTrue(group.getUnclippedBoundsInRoot().height <= viewport.getUnclippedBoundsInRoot().height)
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
            compose.onNodeWithText("+ Field").performClick()
            val name = compose.onNode(isFocused() and hasSetTextAction())
            val id = name.fetchSemanticsNode().config[SemanticsProperties.TestTag].removePrefix("fieldName-")
            name.performTextInput("Field ${index + 1}")
            id
        }
        // Tap the list's horizontal padding to clear focus before checking scroll anchoring.
        compose.onNodeWithTag("templateFields").performTouchInput { click(Offset(2f, center.y)) }
        compose.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
        val id = ids[3]
        compose.onNodeWithTag("templateFields").performScrollToKey(id)
        val arrow = compose.onNodeWithTag("fieldMoveUp-$id")
        val before = arrow.getUnclippedBoundsInRoot().top
        repeat(2) {
            arrow.assertIsEnabled().performClick()
            compose.waitForIdle()
            val after = arrow.getUnclippedBoundsInRoot().top
            org.junit.Assert.assertTrue("Moved arrow drifted: $before -> $after", after >= before - 2.dp && after <= before + 2.dp)
        }
        compose.onNodeWithTag("fieldMoveDown-$id").assertIsEnabled().performClick()
        compose.waitForIdle()
        val after = arrow.getUnclippedBoundsInRoot().top
        org.junit.Assert.assertTrue(after >= before - 2.dp && after <= before + 2.dp)
    }

    @Test fun newFieldStaysNeutralUntilSelectorClearsItsFocus() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        compose.onNodeWithText("+ Field").performClick()
        compose.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(1)
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNode(hasText("Text") and hasClickAction() and isEnabled()).performClick()
        compose.onNodeWithText("Number").performClick()
        compose.onAllNodes(isFocused() and hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithTag("templateValidation").assertTextEquals("Every field needs a name.")
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(0, saves) }
    }

    @Test fun activeCollectionDuplicateIsVisibleWhileTypingAndClearsImmediately() {
        openEditor(listOf(CollectionSummary("existing", "Anime", "anime", false, 0)))
        val name = compose.onNodeWithTag("collectionName")
        name.performTextInput(" ANIME ")
        name.assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("This collection name is already in use.")
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        name.performTextReplacement("Series")
        name.assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Confirm").assertIsEnabled()
    }

    @Test fun fieldDuplicateIsVisibleWhileTypingAndClearsImmediately() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        compose.onNodeWithText("+ Field").performClick()
        val name = compose.onNode(isFocused() and hasSetTextAction())
        name.performTextInput(" NAME ")
        name.assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Field names must be unique.")
        compose.onNodeWithText("Confirm").assertIsNotEnabled()
        name.performTextReplacement("Episodes")
        name.assertIsFocused()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Confirm").assertIsEnabled()
    }

    @Test fun successfulSaveDoesNotRevealTheNewCollectionsOwnNameAsADuplicate() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Anime")
        compose.onNodeWithText("Confirm").performClick()
        compose.runOnIdle { assertEquals(1, saves); assertEquals("new-collection", savedId) }
        // Keep the departing editor mounted, as navigation does during an animation.
        compose.onNodeWithText("This name is already in use.").assertDoesNotExist()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
    }

    @Test fun cancelUntouchedEditorDoesNotRevealRequiredNameDuringExit() {
        openEditor()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, backs); assertEquals(0, saves) }
        compose.onNodeWithText("Enter a collection name.").assertDoesNotExist()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
    }

    @Test fun discardDialogAndExitDoNotRevealNewRequiredNameErrors() {
        openEditor()
        // Change the draft but leave the collection name empty and focused.
        compose.onNodeWithText("+ Field").performClick()
        compose.onNodeWithTag("templateFields").performScrollToKey("collection-name")
        compose.onNodeWithTag("collectionName").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard changes?").assertIsDisplayed()
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle { assertEquals(1, backs); assertEquals(0, saves) }
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
        compose.onNodeWithText("Enter a collection name.").assertDoesNotExist()
    }

    @Test fun archivedMatchRemainsRecoverableWhileFocused() {
        openEditor(listOf(CollectionSummary("archived", "Anime", "anime", true, 0)))
        compose.onNodeWithTag("collectionName").performTextInput("anime")
        compose.onNodeWithTag("collectionName").assertIsFocused()
        compose.onNodeWithText("This name belongs to an archived collection. Confirm to restore its original template and cards.").assertExists()
        compose.onNodeWithText("Confirm").assertIsEnabled()
        compose.onNodeWithText("Confirm").performClick()
        compose.onNodeWithText("Restore").performClick()
        compose.runOnIdle { assertEquals("archived", savedId); assertEquals(0, saves) }
        compose.onNodeWithTag("templateValidation").assertDoesNotExist()
    }

    @Test fun systemBackDismissesVisibleKeyboardAndChecksTheNameWithoutNavigating() {
        openEditor()
        // Some instrumentation environments use a hardware keyboard. Only run
        // this device-specific assertion if a real software IME is visible.
        assumeTrue(compose.runOnIdle {
            editorView?.let { ViewCompat.getRootWindowInsets(it)?.isVisible(WindowInsetsCompat.Type.ime()) } == true
        })
        compose.onNodeWithTag("collectionName").assertIsFocused()
        Espresso.pressBack()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag("collectionName").assertIsNotFocused()
        compose.onNodeWithTag("templateValidation").assertTextEquals("Enter a collection name.")
        compose.runOnIdle { assertEquals(0, backs); assertEquals(0, saves) }
    }

    @Test fun newCollectionDefaultsToRatingAndSecondaryPreview() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        compose.onNodeWithText("Confirm").performClick()
        compose.runOnIdle {
            val draft = requireNotNull(savedDraft)
            assertEquals(listOf("Name", "Rating"), draft.fields.map { it.name })
            assertEquals(FieldType.RATING, draft.fields[1].type)
            org.junit.Assert.assertTrue(draft.fields[1].sortable)
            assertEquals(draft.fields[1].id, draft.secondaryId)
        }
    }

    @Test fun newFieldCanUseIndependentYears() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        compose.onNodeWithText("+ Field").performClick()
        compose.onNode(isFocused() and hasSetTextAction()).performTextInput("Release years")
        compose.onNode(hasText("Text") and hasClickAction() and isEnabled()).performClick()
        compose.onNodeWithText("Date", substring = false).performClick()
        compose.onNodeWithText("Confirm").performClick()
        compose.runOnIdle { assertEquals(FieldType.DATE, requireNotNull(savedDraft).fields.last().type) }
    }

    private fun existingEditor() {
        val collection = CollectionEntity("films", "Films", "films")
        val snapshot = CollectionSnapshot(collection, listOf(
            FieldEntity("name", "films", "Name", "name", FieldType.TEXT.name, 0, true, isPrimary = true),
            FieldEntity("review", "films", "Review", "review", FieldType.LONG_TEXT.name, 1, true),
            FieldEntity("release", "films", "Release", "release", FieldType.YEAR.name, 2, true, archived = true),
        ), emptyList(), emptyList(), emptyList())
        openEditor(listOf(CollectionSummary("films", "Films", "films", false, 0)), editing = snapshot)
    }

    @Test fun sortableTogglesDirectlyAndPrimaryRemainsLocked() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        compose.onNodeWithTag("templateFields").performScrollToKey("primary")
        compose.onNodeWithTag("fieldSortable-primary").assertIsNotEnabled()
        compose.onNodeWithTag("templateFields").performScrollToKey("default-rating")
        val toggle = compose.onNodeWithTag("fieldSortable-default-rating")
        toggle.assertTextEquals("Yes").performClick()
        toggle.assertTextEquals("No").performClick()
        toggle.assertTextEquals("Yes").performClick()
        toggle.assertTextEquals("No")
        compose.onNodeWithTag("templateConfirm").performClick()
        compose.runOnIdle {
            assertEquals(false, requireNotNull(savedDraft).fields.last().sortable)
            assertEquals(true, requireNotNull(savedDraft).fields.first().sortable)
        }
    }

    @Test fun modifiedTemplateRequiresConfirmationAndCanKeepEditing() {
        existingEditor()
        compose.onNodeWithTag("templateFields").performScrollToKey("review")
        compose.onNodeWithTag("fieldSortable-review").performClick().assertTextEquals("No")
        compose.onNodeWithTag("templateConfirm").performClick()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("cancelTemplateChanges").performClick()
        compose.onNodeWithTag("fieldSortable-review").assertTextEquals("No")
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("templateConfirm").performClick()
        compose.onNodeWithTag("confirmTemplateChanges").performClick()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(false, requireNotNull(savedDraft).fields.last().sortable)
        }
    }

    @Test fun revertedTemplateClosesWithoutPromptOrWrite() {
        existingEditor()
        compose.onNodeWithTag("templateFields").performScrollToKey("review")
        compose.onNodeWithTag("fieldSortable-review").performClick().performClick()
        compose.onNodeWithTag("templateConfirm").performClick()
        compose.onNodeWithText("Save template changes?").assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun fieldRecoveryUsesSingleFinalConfirmation() {
        existingEditor()
        compose.onNodeWithTag("fieldArchives").performClick()
        compose.onNodeWithText("Changes take effect only when you confirm the template.").assertDoesNotExist()
        compose.onNodeWithText("Restore").performClick()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithTag("templateConfirm").performClick()
        compose.onNodeWithText("Save template changes?").assertExists()
        compose.onNodeWithText("Fields to restore:").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("confirmTemplateChanges").performClick()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(listOf("name", "review", "release"), requireNotNull(savedDraft).fields.map { it.id })
        }
    }

    @Test fun newRatingScaleUsesRowEditorAndReturnsOrderedLabels() {
        openEditor()
        compose.onNodeWithTag("collectionName").performTextInput("Films")
        compose.onNodeWithTag("templateFields").performTouchInput { click(Offset(2f, center.y)) }
        compose.onNodeWithTag("templateFields").performScrollToKey("default-rating")
        compose.onNodeWithText("Rating scale (16)").performClick()
        compose.onNodeWithTag("addRating").performTouchInput { click() }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes().any {
                it.config[SemanticsProperties.TestTag].startsWith("ratingLabel-")
            }
        }
        compose.onNode(isFocused() and hasSetTextAction()).performTextInput("F")
        compose.onNodeWithTag("confirmRatingScale").performClick()
        compose.onNodeWithTag("templateConfirm").performClick()
        compose.runOnIdle {
            val field = requireNotNull(savedDraft).fields.last()
            assertEquals(CollectionRules.defaultRatings + "F", field.ratingLabels)
            assertEquals(null, field.ratingEdit)
        }
    }
}
