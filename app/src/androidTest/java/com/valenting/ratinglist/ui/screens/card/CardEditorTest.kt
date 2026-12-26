package com.valenting.ratinglist.ui.screens.card

import android.os.SystemClock
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.DpRect
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.FieldValue
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.CardValueDraft
import com.valenting.ratinglist.domain.ExactNumber
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Year
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardEditorTest {
    @get:Rule val compose = createComposeRule()
    private var saves = 0
    private var backs = 0
    private var deletes = 0
    private var deletedNavigation = 0
    private var editorView: View? = null
    private var savedValues: Map<String, FieldValue?> = emptyMap()
    private val snapshot = CollectionSnapshot(
        CollectionEntity("films", "Films", "films", secondaryFieldId = "rating"),
        listOf(FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("rating", "films", "Rating", "rating", "CHOICE", 1, true)),
        listOf(CardEntity("existing", "films")),
        listOf(FieldValueEntity("existing", "title", "films", textValue = "Existing")), listOf(ChoiceOptionEntity("a", "rating", "A", "a", 0)))

    private fun open(cardId: String? = null, data: CollectionSnapshot = snapshot) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    CardEditorScreen(data, cardId, onBack = { backs++ },
                        onSave = { values -> saves++; savedValues = values; "saved" },
                        onSaved = { if (it == null) deletedNavigation++ }, onDelete = { deletes++ })
                }
            }
        }
        compose.waitForIdle()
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

    private fun SemanticsNodeInteraction.assertEditedTitle(expected: String): SemanticsNodeInteraction {
        assertEquals(expected, fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        return this
    }

    @Test fun duplicatePrimaryWarningIsInformationalAndCanSave() {
        open()
        val title = compose.onNodeWithTag("cardInput-title")
        title.assertIsFocused().performTextInput("existing")
        val warning = compose.onNodeWithText("This primary field value is already in use in this collection.")
        warning.assertExists()
        compose.onNodeWithTag("confirmCard").assertIsEnabled()
        title.performTextReplacement("New film")
        warning.assertDoesNotExist()
        title.performTextReplacement("Existing")
        warning.assertExists()
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.onNodeWithText("Duplicate primary value").assertExists()
        compose.onNodeWithText("Other cards with this value: 1").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("cancelCardChanges").clickWhenStable()
        title.assertEditedTitle("Existing")
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(mapOf("title" to FieldValue.Text("Existing")), savedValues) }
    }

    @Test fun editingChangedCardRequiresConfirmationAndCancelKeepsDraft() {
        open("existing")
        val title = compose.onNodeWithTag("cardInput-title")
        title.clickWhenStable().performTextReplacement("Changed")
        title.assertEditedTitle("Changed")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Save card changes?").assertExists()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, backs) }
        compose.onNodeWithTag("cancelCardChanges").clickWhenStable()
        title.assertEditedTitle("Changed")
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, backs) }
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(0, backs) }
    }

    @Test fun editingUnchangedCardDoesNotWrite() {
        open("existing")
        compose.onNodeWithTag("confirmCard").performClick()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun cancelModifiedCardAsksBeforeDiscarding() {
        open("existing")
        val title = compose.onNodeWithTag("cardInput-title")
        title.assertEditedTitle("Existing").clickWhenStable()
        title.assertIsFocused().performTextReplacement("Changed")
        // Prove the edit was actually applied before testing cancellation.
        title.assertEditedTitle("Changed")
        val cancel = compose.onNodeWithText("Cancel", substring = false)
        val dialogTitle = compose.onNodeWithText("Discard changes?", substring = false)
        cancel.clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, backs) }
        awaitStableTapTarget(dialogTitle)
        dialogTitle.assertIsDisplayed()
        compose.onNodeWithText("Keep editing", substring = false).clickWhenStable()
        dialogTitle.assertDoesNotExist()
        title.assertEditedTitle("Changed")
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, backs) }
        cancel.clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, backs) }
        awaitStableTapTarget(dialogTitle)
        dialogTitle.assertIsDisplayed()
        compose.onNodeWithText("Discard", substring = false).clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
        dialogTitle.assertDoesNotExist()
    }

    @Test fun untouchedPeriodStaysEmpty() {
        val withPeriod = snapshot.copy(fields = snapshot.fields + FieldEntity("period", "films", "Period", "period", "PERIOD", 2, true))
        open(data = withPeriod)
        val title = compose.onNodeWithTag("cardInput-title")
        title.assertIsFocused().performTextInput("New film")
        title.assertEditedTitle("New film")
        // The real IME animation can move Confirm immediately after text input.
        // Wait for stable geometry before the single tap, as in the other editor tests.
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertNull(savedValues["period"])
            assertEquals(mapOf("title" to FieldValue.Text("New film")), savedValues)
        }
    }

    @Test fun cardViewHasDirectSquareDeleteAndEditActionsWithEditAtRight() {
        var edits = 0
        var deletes = 0
        var deleted = 0
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CardViewScreen(snapshot, snapshot.cards.single(), onBack = {},
                        onEdit = { edits++ }, onDelete = { deletes++ }, onDeleted = { deleted++ })
                }
            }
        }
        val edit = compose.onNodeWithTag("editCard")
        val remove = compose.onNodeWithTag("deleteCard")
        edit.assertContentDescriptionEquals("Edit card").assertIsEnabled()
        remove.assertContentDescriptionEquals("Delete card").assertIsEnabled()
        compose.onNodeWithContentDescription("Card menu").assertDoesNotExist()
        val editBounds = edit.getUnclippedBoundsInRoot()
        val deleteBounds = remove.getUnclippedBoundsInRoot()
        for (bounds in listOf(editBounds, deleteBounds)) {
            assertEquals(48f, bounds.right.value - bounds.left.value, 1f)
            assertEquals(48f, bounds.bottom.value - bounds.top.value, 1f)
        }
        assertTrue(editBounds.left >= deleteBounds.right)
        assertEquals(editBounds.top.value, deleteBounds.top.value, 1f)
        edit.performClick()
        compose.runOnIdle { assertEquals(1, edits); assertEquals(0, deletes) }
        remove.performClick()
        compose.onNodeWithText("Permanently delete Existing and all its values, including archived field values? This cannot be undone.").assertExists()
        compose.runOnIdle { assertEquals(0, deletes); assertEquals(0, deleted) }
        compose.onNodeWithText("Cancel", substring = false).performClick()
        compose.runOnIdle { assertEquals(0, deletes); assertEquals(0, deleted) }
        remove.performClick()
        compose.onNode(hasText("Delete permanently", substring = false) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(1, deleted); assertEquals(1, edits) }
    }

    @Test fun shortCardFieldsAreVerticallyCentered() {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CardViewScreen(snapshot, snapshot.cards.single(), onBack = {}, onEdit = {}, onDelete = {}, onDeleted = {})
                }
            }
        }
        val area = compose.onNodeWithTag("cardViewFields").getUnclippedBoundsInRoot()
        val label = compose.onNodeWithTag("cardViewLabel-title").getUnclippedBoundsInRoot()
        val panel = compose.onNodeWithTag("cardViewValue-title").getUnclippedBoundsInRoot()
        assertTrue(label.bottom <= panel.top)
        val first = compose.onNodeWithTag("cardViewField-title").getUnclippedBoundsInRoot()
        val last = compose.onNodeWithTag("cardViewField-rating").getUnclippedBoundsInRoot()
        val topGap = first.top - area.top
        val bottomGap = area.bottom - last.bottom
        assertTrue(kotlin.math.abs((topGap - bottomGap).value) <= 2f)
    }

    @Test fun multiDateAndPeriodValuesUseOneLinePerEntryInCardView() {
        val dates = FieldEntity("dates", "films", "Releases", "releases", "DATE", 2, true)
        val periods = FieldEntity("periods", "films", "Runs", "runs", "PERIOD", 3, true)
        val numbers = FieldEntity("numbers", "films", "Numbers", "numbers", "NUMBER", 4, true)
        val data = snapshot.copy(fields = snapshot.fields + listOf(dates, periods, numbers), values = snapshot.values + listOf(
            FieldValueEntity("existing", dates.id, "films", textValue = "2024-04-05,2001,2024-04-05"),
            FieldValueEntity("existing", periods.id, "films", textValue = "2024-02-29:2025-03,2001:2004,2024-02-29:2025-03"),
            FieldValueEntity("existing", numbers.id, "films", numberValue = "3,-2.5,3")))
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CardViewScreen(data, data.cards.single(), onBack = {}, onEdit = {}, onDelete = {}, onDeleted = {})
                }
            }
        }
        compose.onNodeWithTag("cardViewFields").performScrollToNode(hasTestTag("cardViewField-dates"))
        compose.onNodeWithText("April 5, 2024\n2001\nApril 5, 2024").assertExists()
        compose.onNodeWithTag("cardViewFields").performScrollToNode(hasTestTag("cardViewField-periods"))
        compose.onNodeWithText("February 29, 2024 – March 2025\n2001 – 2004\nFebruary 29, 2024 – March 2025").assertExists()
        compose.onNodeWithTag("cardViewFields").performScrollToNode(hasTestTag("cardViewField-numbers"))
        compose.onNodeWithText("3\n-2.5\n3").assertExists()
    }

    @Test fun frenchMonthYearStartsWithCapitalLetter() {
        val month = FieldEntity("month", "films", "Release", "release", "DATE", 2, true)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.FRENCH) {
                    androidx.compose.material3.Text(cardValueDisplay(month, "2024-04", emptyList()))
                }
            }
        }
        compose.onNodeWithText("Avril 2024").assertExists()
    }


    @Test fun emptyCardCreationDisabledButEmptyPrimaryCanBeSaved() {
        open()
        val title = compose.onNodeWithTag("cardInput-title")
        title.assertIsFocused()
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        title.performTextInput("   ")
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        compose.onNodeWithText("Fill at least one field to create a card.").assertDoesNotExist()
        compose.onNodeWithText("-", substring = false).clickWhenStable()
        compose.onNodeWithText("A", substring = false).clickWhenStable()
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(mapOf("rating" to FieldValue.Choice("a")), savedValues) }
        compose.onNodeWithText("Duplicate primary value").assertDoesNotExist()
    }

    @Test fun choicePrimaryUsesSelectorAndDuplicateConfirmationWithoutTextFocus() {
        val data = snapshot.copy(collection = snapshot.collection.copy(sortFieldId = "rating", secondaryFieldId = null),
            fields = listOf(snapshot.fields[1].copy(position = 0, isPrimary = true),
                snapshot.fields[0].copy(position = 1, isPrimary = false)),
            values = snapshot.values + FieldValueEntity("existing", "rating", "films", choiceOptionId = "a"))
        open(data = data)
        compose.onNodeWithTag("cardInput-title").assertIsNotFocused()
        compose.onNodeWithText("-", substring = false).clickWhenStable()
        compose.onNodeWithText("A", substring = false).clickWhenStable()
        compose.onNodeWithText("This primary field value is already in use in this collection.").assertExists()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Duplicate primary value").assertExists()
        compose.onNodeWithText("Other cards with this value: 1").assertExists()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(mapOf("rating" to FieldValue.Choice("a")), savedValues) }
    }

    @Test fun clearingExistingPrimaryStillRequiresSaveConfirmation() {
        open("existing", snapshot.copy(values = snapshot.values + FieldValueEntity("existing", "rating", "films", choiceOptionId = "a")))
        val title = compose.onNodeWithTag("cardInput-title")
        title.clickWhenStable().performTextClearance()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(mapOf("title" to null), savedValues) }
    }


    @Test fun clearingLastValueRequiresDeletionConfirmationAndCancelKeepsDraft() {
        open("existing")
        val title = compose.onNodeWithTag("cardInput-title")
        title.clickWhenStable().performTextClearance()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Delete empty card?").assertExists()
        compose.onNodeWithTag("keepArchivedCard").assertDoesNotExist()
        compose.onNodeWithTag("cancelEmptyCard").clickWhenStable()
        title.assertEditedTitle("")
        compose.runOnIdle { assertEquals(0, deletes); assertEquals(0, saves) }
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("deleteEmptiedCard").clickWhenStable()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(1, deletedNavigation); assertEquals(0, saves) }
    }

    private fun archivedOnlyFixture() = snapshot.copy(
        fields = snapshot.fields + FieldEntity("hidden", "films", "Hidden note", "hidden note", "LONG_TEXT", 2, true, archived = true),
        values = snapshot.values + FieldValueEntity("existing", "hidden", "films", textValue = "A retained archived note"))

    @Test fun clearingVisibleValuesListsArchivedContentAndCanKeepIt() {
        open("existing", archivedOnlyFixture())
        compose.onNodeWithTag("cardInput-title").clickWhenStable().performTextClearance()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Only archived values remain").assertExists()
        compose.onNodeWithText("Hidden note", substring = true).assertExists()
        compose.onNodeWithText("A retained archived note").assertExists()
        compose.onNodeWithTag("keepArchivedCard").clickWhenStable()
        compose.runOnIdle { assertEquals(1, saves); assertEquals(mapOf("title" to null), savedValues); assertEquals(0, deletes) }
    }

    @Test fun clearingVisibleValuesCanDeleteCardIncludingArchivedContent() {
        open("existing", archivedOnlyFixture())
        compose.onNodeWithTag("cardInput-title").clickWhenStable().performTextClearance()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Only archived values remain").assertExists()
        compose.onNodeWithTag("deleteEmptiedCard").clickWhenStable()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(1, deletedNavigation); assertEquals(0, saves) }
    }

    @Test fun tagEditorSuggestsCaseInsensitivelyButCreatesExactLabelsAndReordersDraft() {
        val data = CollectionSnapshot(CollectionEntity("films", "Films", "films", sortFieldId = "tags"),
            listOf(FieldEntity("tags", "films", "Genres", "genres", "TAGS", 0, true, true)),
            listOf(CardEntity("existing", "films")), listOf(FieldValueEntity("existing", "tags", "films", textValue = "Horror\nDrama")), emptyList())
        open(data = data)
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        compose.onNodeWithTag("addTag-tags").performClick()
        compose.onNodeWithTag("tagInput").performTextReplacement("horror")
        compose.onNodeWithTag("tagSuggestion-Horror").performClick()
        compose.onNodeWithTag("tagEdit-tags-0").assertTextEquals("Horror")
        compose.onNodeWithTag("addTag-tags").clickWhenStable()
        compose.onNodeWithTag("tagInput").performTextReplacement("Horror")
        compose.onNodeWithTag("confirmTag").assertIsNotEnabled()
        compose.onNodeWithTag("tagInput").performTextReplacement("horror")
        compose.onNodeWithTag("confirmTag").assertIsEnabled().performClick()
        compose.onNodeWithTag("tagEdit-tags-1").assertTextEquals("horror")
        compose.onNodeWithTag("tagUp-tags-1").clickWhenStable()
        compose.onNodeWithTag("tagEdit-tags-0").assertTextEquals("horror")
        compose.onNodeWithTag("tagEdit-tags-1").assertTextEquals("Horror")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.runOnIdle { assertEquals(FieldValue.Tags(listOf("horror", "Horror")), savedValues["tags"]) }
    }

    @Test fun editingExistingTagReplacesOnlyItsOwnEntryAndPreservesOrder() {
        val data = CollectionSnapshot(CollectionEntity("films", "Films", "films", sortFieldId = "tags"),
            listOf(FieldEntity("tags", "films", "Genres", "genres", "TAGS", 0, true, true)),
            listOf(CardEntity("existing", "films")),
            listOf(FieldValueEntity("existing", "tags", "films", textValue = "Horror\nDrama")), emptyList())
        open(cardId = "existing", data = data)
        compose.onNodeWithTag("tagEdit-tags-0").clickWhenStable()
        val input = compose.onNodeWithTag("tagInput")
        input.assertEditedTitle("Horror")
        input.performTextReplacement("Drama")
        compose.onNodeWithTag("confirmTag").assertIsNotEnabled()
        input.performTextReplacement("horror")
        compose.onNodeWithTag("confirmTag").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("tagEdit-tags-0").assertTextEquals("horror")
        compose.onNodeWithTag("tagEdit-tags-1").assertTextEquals("Drama")
        compose.onNodeWithTag("tagEdit-tags-2").assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("tags" to FieldValue.Tags(listOf("horror", "Drama"))), savedValues)
        }
    }

    @Test fun removingLastTagRespectsEmptyCardConfirmationAndCancel() {
        val data = CollectionSnapshot(CollectionEntity("films", "Films", "films", sortFieldId = "tags"),
            listOf(FieldEntity("tags", "films", "Genres", "genres", "TAGS", 0, true, true)),
            listOf(CardEntity("existing", "films")), listOf(FieldValueEntity("existing", "tags", "films", textValue = "Horror")), emptyList())
        open(cardId = "existing", data = data)
        compose.onNodeWithTag("tagRemove-tags-0").performClick()
        compose.onNodeWithTag("cancelRemoveTag").performClick()
        compose.onNodeWithTag("tagEdit-tags-0").assertExists()
        compose.onNodeWithTag("tagRemove-tags-0").performClick()
        compose.onNodeWithTag("confirmRemoveTag").performClick()
        compose.onNodeWithTag("tagEdit-tags-0").assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").performClick()
        compose.onNodeWithTag("deleteEmptiedCard").assertExists().performClick()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(0, saves) }
    }

    private fun entryFixture(type: String, stored: String? = null): CollectionSnapshot {
        val value = stored?.let {
            if (type == "NUMBER") FieldValueEntity("existing", "entries", "films", numberValue = it)
            else FieldValueEntity("existing", "entries", "films", textValue = it)
        }
        return CollectionSnapshot(CollectionEntity("films", "Films", "films", sortFieldId = "entries"),
            listOf(FieldEntity("entries", "films", "Entries", "entries", type, 0, true, true)),
            if (value == null) emptyList() else listOf(CardEntity("existing", "films")), listOfNotNull(value), emptyList())
    }

    @Test fun numberEntriesInsertBelowAndDiscardBlankRowsWhileKeepingDuplicates() {
        open(data = entryFixture("NUMBER"))
        val first = compose.onNodeWithTag("cardInput-entries")
        compose.onNodeWithTag("entryAdd-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        first.assertIsFocused().performTextInput("7.25")
        compose.onNodeWithTag("entryAdd-entries-0").performScrollTo().assertIsEnabled().clickWhenStable()
        first.assertEditedTitle("7.25")
        val second = compose.onNodeWithTag("cardInput-entries-1")
        second.assertEditedTitle("")
        second.performScrollTo().clickWhenStable().performTextInput("7.25")
        second.assertEditedTitle("7.25")
        compose.onNodeWithTag("entryAdd-entries-0").performScrollTo().clickWhenStable()
        first.assertEditedTitle("7.25")
        compose.onNodeWithTag("cardInput-entries-1").assertEditedTitle("")
        compose.onNodeWithTag("cardInput-entries-2").assertEditedTitle("7.25")
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("entries" to FieldValue.Numbers(listOf(ExactNumber.decimal(BigDecimal("7.25")), ExactNumber.decimal(BigDecimal("7.25"))))), savedValues)
        }
    }

    @Test fun numberEditorAcceptsFractionsAndPreservesUnreducedDisplay() {
        open("existing", entryFixture("NUMBER", "2/4,1/3"))
        val first = compose.onNodeWithTag("cardInput-entries")
        first.assertEditedTitle("2/4")
        first.clickWhenStable().performTextReplacement("1/0")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Enter a valid number or fraction (e.g. 1/3).").assertExists()
        compose.runOnIdle { assertEquals(0, saves) }
        first.performScrollTo().clickWhenStable().performTextReplacement("3/6")
        first.assertEditedTitle("3/6")
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("entries" to FieldValue.Numbers(listOf(ExactNumber.fraction(BigInteger.valueOf(3), BigInteger.valueOf(6)), ExactNumber.fraction(BigInteger.ONE, BigInteger.valueOf(3))))), savedValues)
        }
    }

    @Test fun numberEntryControlsUseTwoRowsWithInputAndArrowsAboveAddAndRemove() {
        open("existing", entryFixture("NUMBER", "3"))
        val input = compose.onNodeWithTag("cardInput-entries").getBoundsInRoot()
        val up = compose.onNodeWithTag("entryUp-entries-0").getBoundsInRoot()
        val down = compose.onNodeWithTag("entryDown-entries-0").getBoundsInRoot()
        val add = compose.onNodeWithTag("entryAdd-entries-0").getBoundsInRoot()
        val remove = compose.onNodeWithTag("entryRemove-entries-0").getBoundsInRoot()
        assertTrue(input.right <= up.left && up.right <= down.left)
        assertTrue(input.top < up.bottom && up.top < input.bottom)
        assertTrue(up.top == down.top && up.bottom == down.bottom)
        assertTrue(add.top >= maxOf(input.bottom, up.bottom, down.bottom))
        assertTrue(add.right <= remove.left && add.top < remove.bottom && remove.top < add.bottom)
        assertTrue(remove.right == down.right)
        compose.onNodeWithTag("entryUp-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("entryDown-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("entryAdd-entries-0").assertIsEnabled()
    }

    @Test fun numberEntryRemovalIsConfirmedAndRemovesOnlyTheSelectedOccurrence() {
        open("existing", entryFixture("NUMBER", "3,-2.5,3"))
        compose.onNodeWithTag("entryRemove-entries-0").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("cancelRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertEditedTitle("3")
        compose.onNodeWithTag("entryRemove-entries-0").clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertEditedTitle("-2.5")
        compose.onNodeWithTag("entryUp-entries-1").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertEditedTitle("3")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("entries" to FieldValue.Numbers(listOf(ExactNumber.decimal(BigDecimal("3")), ExactNumber.decimal(BigDecimal("-2.5"))))), savedValues)
        }
    }

    @Test fun dateEditorAllowsRepeatedDateAndKeepsEntryOrder() {
        val year = Year.now().value
        open("existing", entryFixture("DATE", "$year,1999"))
        compose.onNodeWithTag("entryAdd-entries-0").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("yearChoice-$year").clickWhenStable()
        compose.onNodeWithTag("valueChoice-none").clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DATE, "$year,$year,1999"), savedValues["entries"])
        }
    }

    @Test fun periodSelectionCancellationDoesNotStorePartialRangeAndRepeatedRangesAreAllowed() {
        val year = Year.now().value
        open("existing", entryFixture("PERIOD", "$year:$year"))
        compose.onNodeWithTag("entryAdd-entries-0").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("yearChoice-$year").clickWhenStable()
        compose.onNodeWithTag("valueChoice-none").clickWhenStable()
        compose.onNodeWithTag("cancelYearSelector").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").assertTextContains("Select")
        compose.onNodeWithTag("entrySelect-entries-1").performScrollTo().clickWhenStable()
        repeat(2) {
            compose.onNodeWithTag("yearChoice-$year").clickWhenStable()
            compose.onNodeWithTag("valueChoice-none").clickWhenStable()
        }
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.PERIOD, "$year:$year,$year:$year"), savedValues["entries"])
        }
    }
    @Test fun removingLastNumberLeavesOneEmptyEntryAndRequestsCardDeletion() {
        open("existing", entryFixture("NUMBER", "3"))
        compose.onNodeWithTag("entryRemove-entries-0").clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertEditedTitle("")
        compose.onNodeWithTag("cardInput-entries-1").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("cancelEmptyCard").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertEditedTitle("")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("deleteEmptiedCard").clickWhenStable()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(0, saves) }
    }
}
