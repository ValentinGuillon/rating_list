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
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.PartialPeriod
import com.valenting.ratinglist.domain.PeriodEnd
import com.valenting.ratinglist.domain.DateComponent
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Year
import java.time.LocalDateTime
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

    private fun open(cardId: String? = null, data: CollectionSnapshot = snapshot, use24HourClock: Boolean = true) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH, use24HourClock) {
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

    /** The shortcuts must stay below the component viewport and above Confirm,
     * without becoming descendants of the scroller or moving as rows scroll. */
    private fun assertFixedEntryActions(scrollTag: String, firstRow: String, lastRow: String,
        confirmTag: String, vararg actionTags: String) {
        val viewport = compose.onNodeWithTag(scrollTag)
        val first = compose.onNodeWithTag(firstRow)
        val last = compose.onNodeWithTag(lastRow)
        val actions = actionTags.map { tag ->
            compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag(scrollTag)),
                useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag(tag)
        }
        first.performScrollTo().assertIsDisplayed()
        fun actionBounds(): List<DpRect> {
            val scrollBounds = viewport.assertIsDisplayed().getBoundsInRoot()
            val confirmBounds = compose.onNodeWithTag(confirmTag).assertIsDisplayed().getBoundsInRoot()
            return actions.map { action ->
                val bounds = action.assertIsDisplayed().getBoundsInRoot()
                assertTrue(scrollBounds.bottom <= bounds.top)
                assertTrue(bounds.bottom <= confirmBounds.top)
                bounds
            }
        }
        val before = actionBounds()
        last.performScrollTo().assertIsDisplayed()
        assertEquals(before, actionBounds())
        first.performScrollTo().assertIsDisplayed()
        assertEquals(before, actionBounds())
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

    @Test fun existingDuplicateTextPrimaryWarnsOnlyForNewConflictsAndClearsWhenReverted() {
        val data = snapshot.copy(cards = snapshot.cards + listOf(CardEntity("same", "films"), CardEntity("other", "films")),
            values = snapshot.values + listOf(FieldValueEntity("same", "title", "films", textValue = "Existing"),
                FieldValueEntity("other", "title", "films", textValue = "Other")))
        open("existing", data)
        val warning = compose.onNodeWithText("This primary field value is already in use in this collection.")
        val title = compose.onNodeWithTag("cardInput-title")
        title.assertEditedTitle("Existing")
        warning.assertDoesNotExist()
        title.clickWhenStable().performTextReplacement("Other")
        warning.assertExists()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Save card changes?").assertExists()
        warning.assertExists()
        compose.onNodeWithText("Other cards with this value: 1").assertExists()
        compose.onNodeWithTag("cancelCardChanges").clickWhenStable()
        title.clickWhenStable().performTextReplacement("Existing")
        warning.assertDoesNotExist()
        compose.onNodeWithText("-", substring = false).clickWhenStable()
        compose.onNodeWithText("A", substring = false).clickWhenStable()
        warning.assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithText("Save card changes?").assertExists()
        warning.assertDoesNotExist()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("rating" to FieldValue.Choice("a")), savedValues)
        }
    }

    @Test fun numericPrimaryWarnsOnlyForTheSameCanonicalRepresentation() {
        val labels = mapOf("existing" to "2/4", "same" to "2/4", "half" to "1/2", "decimal" to "0.5")
        val data = CollectionSnapshot(CollectionEntity("numbers", "Numbers", "numbers"),
            listOf(FieldEntity("number", "numbers", "Number", "number", "NUMBER", 0, true, true)),
            labels.keys.map { CardEntity(it, "numbers") },
            labels.map { (id, value) -> FieldValueEntity(id, "number", "numbers", numberValue = value) },
            emptyList())
        open("existing", data)
        val warning = compose.onNodeWithText("This primary field value is already in use in this collection.")
        val number = compose.onNodeWithTag("cardInput-number")
        number.assertEditedTitle("2/4")
        warning.assertDoesNotExist()
        for (raw in listOf("1/2", "0.5")) {
            number.clickWhenStable().performTextReplacement(raw)
            warning.assertExists()
        }
        for (raw in listOf("3/6", "2/4")) {
            number.clickWhenStable().performTextReplacement(raw)
            warning.assertDoesNotExist()
        }
        number.clickWhenStable().performTextReplacement("1/2")
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.onNodeWithText("Other cards with this value: 1").assertExists()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("number" to CardValueDraft.parse(FieldType.NUMBER, "1/2")), savedValues)
        }
    }

    @Test fun existingDuplicateChoicePrimaryWarnsOnlyWhenSelectionIntroducesNewConflict() {
        val data = snapshot.copy(collection = snapshot.collection.copy(sortFieldId = "rating", secondaryFieldId = null),
            fields = listOf(snapshot.fields[1].copy(position = 0, isPrimary = true),
                snapshot.fields[0].copy(position = 1, isPrimary = false)),
            cards = snapshot.cards + listOf(CardEntity("same", "films"), CardEntity("other", "films")),
            values = snapshot.values + listOf(FieldValueEntity("existing", "rating", "films", choiceOptionId = "a"),
                FieldValueEntity("same", "rating", "films", choiceOptionId = "a"),
                FieldValueEntity("other", "rating", "films", choiceOptionId = "b")),
            choiceOptions = snapshot.choiceOptions + ChoiceOptionEntity("b", "rating", "B", "b", 1))
        open("existing", data)
        val warning = compose.onNodeWithText("This primary field value is already in use in this collection.")
        warning.assertDoesNotExist()
        compose.onNodeWithText("A", substring = false).clickWhenStable()
        compose.onNodeWithText("B", substring = false).clickWhenStable()
        warning.assertExists()
        compose.onNodeWithText("B", substring = false).clickWhenStable()
        compose.onNodeWithText("A", substring = false).clickWhenStable()
        warning.assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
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

    @Test fun multiDateAndPeriodValuesPreserveOrderAndShowPeriodDurationsInCardView() {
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
        for ((index, label) in listOf("February 29, 2024 – March 2025", "2001 – 2004", "February 29, 2024 – March 2025").withIndex()) {
            compose.onNodeWithTag("periodViewEntry-periods-$index").assertTextEquals(label)
            compose.onNodeWithTag("periodViewDuration-periods-$index").assertTextEquals(if (index == 1) "3 years" else "1 year, 1 day")
        }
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


    @Test fun timePreferenceChangesDisplayWithoutChangingStoredValues() {
        val field = FieldEntity("time", "films", "Time", "time", "DATE", 2, true)
        val clock = androidx.compose.runtime.mutableStateOf(true)
        val raw = "@3/0/0,,@3/12/0,@3/15/30/45,@0/2026/12/24/15/30,"
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH, clock.value) {
                    androidx.compose.material3.Text(cardValueDisplay(field, raw, emptyList(), multiline = true))
                }
            }
        }
        compose.onNodeWithText("00:00\n12:00\n15:30:45\nDecember 24, 2026, 15:30").assertExists()
        compose.runOnIdle { clock.value = false }
        compose.onNodeWithText("12:00 AM\n12:00 PM\n3:30:45 PM\nDecember 24, 2026, 3:30 PM").assertExists()
        val resources = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.resources
        val periodField = field.copy(type = "PERIOD")
        val period = "@0/2026/12/24/15/30:@0/2026/12/25/8/15"
        assertEquals("December 24, 2026, 15:30 – December 25, 2026, 08:15",
            formatCardValue(periodField, period, emptyList(), resources, java.util.Locale.ENGLISH))
        assertEquals("24 Décembre 2026, 15:30 – 25 Décembre 2026, 08:15",
            formatCardValue(periodField, period, emptyList(), resources, java.util.Locale.FRENCH))
        assertEquals("December 24, 2026, 3:30 PM – December 25, 2026, 8:15 AM",
            formatCardValue(periodField, period, emptyList(), resources, java.util.Locale.ENGLISH, use24HourClock = false))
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

    @Test fun numberEntriesAppendAndDiscardBlankRowsWhileKeepingDuplicates() {
        open(data = entryFixture("NUMBER"))
        val add = compose.onNodeWithTag("entryAdd-entries")
        val first = compose.onNodeWithTag("cardInput-entries")
        first.assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        add.assertIsEnabled().clickWhenStable()
        first.assertIsFocused().assertEditedTitle("")
        add.assertIsNotEnabled()
        first.performTextInput("7.25")
        add.performScrollTo().assertIsEnabled().clickWhenStable()
        first.assertEditedTitle("7.25")
        val second = compose.onNodeWithTag("cardInput-entries-1")
        second.assertIsFocused().assertEditedTitle("")
        second.performTextInput("-2,5")
        add.performScrollTo().clickWhenStable()
        val third = compose.onNodeWithTag("cardInput-entries-2")
        third.assertIsFocused().performTextInput("7.25")
        add.performScrollTo().clickWhenStable()
        compose.onNodeWithTag("cardInput-entries-3").assertIsFocused().assertEditedTitle("")
        first.assertEditedTitle("7.25")
        second.assertEditedTitle("-2,5")
        third.assertEditedTitle("7.25")
        add.assertIsNotEnabled()
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(mapOf("entries" to FieldValue.Numbers(listOf(ExactNumber.decimal(BigDecimal("7.25")),
                ExactNumber.decimal(BigDecimal("-2.5")), ExactNumber.decimal(BigDecimal("7.25"))))), savedValues)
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

    @Test fun numberEntryControlsUseCompactRowsAndSingleAdd() {
        open("existing", entryFixture("NUMBER", "3,2/4"))
        compose.onAllNodesWithTag("entryAdd-entries").assertCountEquals(1)
        compose.onNodeWithTag("entryAdd-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries-1").assertDoesNotExist()
        val add = compose.onNodeWithTag("entryAdd-entries").assertIsEnabled().getBoundsInRoot()
        for (index in 0..1) {
            val input = compose.onNodeWithTag(if (index == 0) "cardInput-entries" else "cardInput-entries-$index").getBoundsInRoot()
            val up = compose.onNodeWithTag("entryUp-entries-$index").getBoundsInRoot()
            val down = compose.onNodeWithTag("entryDown-entries-$index").getBoundsInRoot()
            val remove = compose.onNodeWithTag("entryRemove-entries-$index").assertIsEnabled().getBoundsInRoot()
            assertTrue(input.right <= up.left && up.right <= down.left && down.right <= remove.left)
            assertEquals(up.top, down.top)
            assertEquals(down.top, remove.top)
            assertEquals(up.bottom, remove.bottom)
            assertEquals(input.top, up.top)
            assertEquals(input.bottom, up.bottom)
            assertEquals(48f, (input.bottom - input.top).value, 1f)
            assertTrue(add.top >= maxOf(input.bottom, remove.bottom))
            assertEquals(input.left, add.left)
            assertEquals(remove.right, add.right)
        }
        compose.onNodeWithTag("entryUp-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("entryDown-entries-0").assertIsEnabled()
        compose.onNodeWithTag("entryUp-entries-1").assertIsEnabled()
        compose.onNodeWithTag("entryDown-entries-1").assertIsNotEnabled()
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

    /** Same single-row geometry as Tags, with one full-width Add after the list. */
    private fun assertCompactDialogRows() {
        compose.onAllNodesWithTag("entryAdd-entries").assertCountEquals(1)
        compose.onNodeWithTag("entryAdd-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries-1").assertDoesNotExist()
        val add = compose.onNodeWithTag("entryAdd-entries").assertIsEnabled().getBoundsInRoot()
        for (index in 0..1) {
            val entry = compose.onNodeWithTag("entrySelect-entries-$index").getBoundsInRoot()
            val up = compose.onNodeWithTag("entryUp-entries-$index").getBoundsInRoot()
            val down = compose.onNodeWithTag("entryDown-entries-$index").getBoundsInRoot()
            val remove = compose.onNodeWithTag("entryRemove-entries-$index").assertIsEnabled().getBoundsInRoot()
            assertTrue(entry.right <= up.left && up.right <= down.left && down.right <= remove.left)
            assertTrue(entry.top < up.bottom && up.top < entry.bottom)
            assertEquals(up.top, down.top)
            assertEquals(down.top, remove.top)
            assertEquals(up.bottom, remove.bottom)
            assertEquals(48f, (remove.right - remove.left).value, 1f)
            assertEquals(48f, (remove.bottom - remove.top).value, 1f)
            assertTrue(add.top >= maxOf(entry.bottom, remove.bottom))
            assertEquals(entry.left, add.left)
            assertEquals(remove.right, add.right)
        }
        compose.onNodeWithTag("entryUp-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("entryDown-entries-0").assertIsEnabled()
        compose.onNodeWithTag("entryUp-entries-1").assertIsEnabled()
        compose.onNodeWithTag("entryDown-entries-1").assertIsNotEnabled()
    }

    @Test fun dateEntriesUseCompactRowsAndSingleAddAndSupportReordering() {
        open("existing", entryFixture("DATE", "2025,1999"))
        assertCompactDialogRows()
        compose.onNodeWithTag("entryDown-entries-0").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("1999")
        compose.onNodeWithTag("entrySelect-entries-1").assertTextContains("2025")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DATE, "1999,2025"), savedValues["entries"])
        }
    }

    @Test fun periodEntriesUseCompactRowsAndSingleAddAndSupportRemoval() {
        open("existing", entryFixture("PERIOD", "2024:2025,1999:2000"))
        assertCompactDialogRows()
        compose.onNodeWithTag("entryUp-entries-1").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("1999", substring = true)
        compose.onNodeWithTag("entryRemove-entries-1").clickWhenStable()
        compose.onNodeWithTag("cancelRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").assertTextContains("2024", substring = true)
        compose.onNodeWithTag("entryRemove-entries-1").clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.PERIOD, "1999:2000"), savedValues["entries"])
        }
    }

    @Test fun emptyDateFieldStartsWithOnlyAddAndCanCreateItsFirstValue() {
        open(data = entryFixture("DATE"))
        val add = compose.onNodeWithTag("entryAdd-entries")
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryRemove-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        add.assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("cancelDateEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        add.clickWhenStable()
        compose.onNodeWithTag("dateNow-entries-0").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertExists()
        compose.onNodeWithTag("entryUp-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("entryDown-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(DateComponent.SECOND, (savedValues["entries"] as FieldValue.Dates).values.single().lastComponent)
        }
    }

    @Test fun removingLastPeriodLeavesOnlyAddAndKeepsEmptyCardDecision() {
        open("existing", entryFixture("PERIOD", "2024:2025"))
        compose.onNodeWithTag("entryRemove-entries-0").clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryRemove-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("deleteEmptiedCard").assertExists().clickWhenStable()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(0, saves) }
    }

    @Test fun dateEditorAllowsRepeatedDateAndKeepsEntryOrder() {
        val year = Year.now().value
        open("existing", entryFixture("DATE", "$year,1999"))
        compose.onNodeWithTag("entryAdd-entries").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").assertExists()
        compose.onNodeWithTag("cancelDateEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-2").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled().clickWhenStable()
        // Confirming an empty new selection also adds no placeholder.
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-2").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-2-YEAR").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("yearChoice-$year").clickWhenStable()
        compose.onNodeWithText("Month").assertExists()
        compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").assertTextContains("1999")
        compose.onNodeWithTag("entrySelect-entries-2").assertTextContains(year.toString())
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DATE, "$year,1999,$year"), savedValues["entries"])
        }
    }

    @Test fun dateComponentsCanStartWithTimeAndRejectGaps() {
        open("existing", entryFixture("DATE", "@3/12/0"), use24HourClock = false)
        compose.onNodeWithTag("entrySelect-entries-0").clickWhenStable()
        fun component(name: String) = compose.onNodeWithTag("dateComponent-entries-0-$name")
        component("YEAR").assertIsNotEnabled()
        component("MONTH").assertIsNotEnabled()
        component("DAY").assertIsEnabled()
        component("HOUR").assertTextContains("12 PM", substring = true)
        component("MINUTE").assertIsEnabled()
        component("SECOND").assertIsEnabled()
        // Hour is the first populated component, so clearing is allowed directly.
        compose.onNodeWithTag("dateClear-entries-0-HOUR").performScrollTo().clickWhenStable()
        component("DAY").assertIsNotEnabled()
        component("HOUR").assertIsEnabled()
        component("MINUTE").assertIsEnabled()
        component("MINUTE").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-1"))
        compose.onNodeWithTag("valueChoice-1").clickWhenStable()
        compose.onNodeWithText("Second").assertExists()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-2"))
        compose.onNodeWithTag("valueChoice-2").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DATE, "@4/1/2"), savedValues["entries"])
        }
    }

    @Test fun selectingDateValuesAutomaticallyAdvancesThroughFinerComponents() {
        val year = Year.now().value
        open("existing", entryFixture("DATE", "1999"))
        compose.onNodeWithTag("entryAdd-entries").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").assertExists()
        compose.onNodeWithTag("dateComponent-entries-1-YEAR").clickWhenStable()
        compose.onNodeWithTag("yearChoice-$year").clickWhenStable()
        for ((label, value) in listOf("Month" to 1, "Day" to 2, "Hour" to 3, "Minute" to 4, "Second" to 5)) {
            compose.onNodeWithText(label).assertExists()
            compose.onNodeWithTag("confirmDateEntry").assertDoesNotExist()
            compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-$value"))
            compose.onNodeWithTag("valueChoice-$value").clickWhenStable()
        }
        // Second is the finest component: return to the staged overview, not the card.
        compose.onNodeWithTag("confirmDateEntry").assertExists()
        compose.onNodeWithTag("dateComponent-entries-1-SECOND").performScrollTo().assertTextContains("05", substring = true)
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(FieldValue.Dates(listOf(PartialDate(1999), PartialDate(year, 1, 2, 3, 4, 5))), savedValues["entries"])
        }
    }

    @Test fun calendarConstraintsAndNowStoresAllComponents() {
        open("existing", entryFixture("DATE", "@1/1/31"))
        compose.onNodeWithTag("entrySelect-entries-0").clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-MONTH").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-2"))
        compose.onNodeWithTag("valueChoice-2").assertIsNotEnabled()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-1"))
        compose.onNodeWithTag("valueChoice-1").assertIsEnabled()
        compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-DAY").assertTextContains("31", substring = true)
        assertFixedEntryActions("dateComponents-entries-0", "dateComponent-entries-0-YEAR",
            "dateComponent-entries-0-SECOND", "confirmDateEntry", "dateNow-entries-0")
        val before = LocalDateTime.now().withNano(0)
        compose.onNodeWithTag("dateNow-entries-0").assertIsDisplayed().clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        val after = LocalDateTime.now().withNano(0)
        compose.runOnIdle {
            assertEquals(1, saves)
            val date = (savedValues["entries"] as FieldValue.Dates).values.single()
            assertEquals(DateComponent.YEAR, date.firstComponent)
            assertEquals(DateComponent.SECOND, date.lastComponent)
            assertTrue(date >= PartialDate.now(before) && date <= PartialDate.now(after))
        }
    }

    @Test fun dateDialogUsesVerticalRowsAndOnlyShowsClearForBoundaries() {
        open("existing", entryFixture("DATE", "2026-12-24"))
        val entry = compose.onNodeWithTag("entrySelect-entries-0")
        entry.assertTextContains("December 24, 2026")
        compose.onNodeWithTag("dateComponent-entries-0-YEAR").assertDoesNotExist()
        entry.clickWhenStable()
        fun component(name: String) = compose.onNodeWithTag("dateComponent-entries-0-$name")
        fun clear(name: String) = compose.onNodeWithTag("dateClear-entries-0-$name")
        val year = component("YEAR").getBoundsInRoot()
        val month = component("MONTH").getBoundsInRoot()
        val clearYear = clear("YEAR").getBoundsInRoot()
        assertTrue(year.bottom <= month.top)
        assertTrue(year.right <= clearYear.left && year.top < clearYear.bottom && clearYear.top < year.bottom)
        // Disabled clear buttons remain visible and keep all rows aligned.
        assertTrue(year.left == month.left && year.right == month.right)
        for (name in listOf("DAY", "HOUR", "MINUTE", "SECOND")) {
            val bounds = component(name).performScrollTo().getBoundsInRoot()
            assertTrue(year.left == bounds.left && year.right == bounds.right)
        }
        assertEquals(48f, (clearYear.right - clearYear.left).value, 1f)
        assertEquals(48f, (clearYear.bottom - clearYear.top).value, 1f)
        clear("YEAR").assertContentDescriptionEquals("Clear").assertIsEnabled()
        clear("MONTH").assertContentDescriptionEquals("Clear").assertIsNotEnabled()
        clear("DAY").assertContentDescriptionEquals("Clear").assertIsEnabled()
        for (name in listOf("HOUR", "MINUTE", "SECOND")) {
            clear(name).performScrollTo().assertContentDescriptionEquals("Clear").assertIsNotEnabled().assertIsDisplayed()
            val bounds = clear(name).getBoundsInRoot()
            assertEquals(48f, (bounds.right - bounds.left).value, 1f)
            assertEquals(48f, (bounds.bottom - bounds.top).value, 1f)
        }
        clear("YEAR").performScrollTo().clickWhenStable()
        clear("YEAR").assertIsNotEnabled()
        clear("MONTH").assertContentDescriptionEquals("Clear").assertIsEnabled()
        val yearAfter = component("YEAR").getBoundsInRoot()
        val monthAfter = component("MONTH").getBoundsInRoot()
        assertTrue(year.left == yearAfter.left && year.right == yearAfter.right)
        assertTrue(month.left == monthAfter.left && month.right == monthAfter.right)
        component("MONTH").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-11"))
        compose.onNodeWithTag("valueChoice-11").clickWhenStable()
        // Day is already populated: changing Month must return to the overview.
        compose.onNodeWithTag("confirmDateEntry").assertExists()
        compose.onNodeWithTag("cancelValueChoice").assertDoesNotExist()
        component("MONTH").performScrollTo().assertTextContains("November", substring = true)
        component("DAY").performScrollTo().assertTextContains("24", substring = true)
        compose.onNodeWithTag("cancelDateEntry").clickWhenStable()
        entry.assertTextContains("December 24, 2026")
        entry.clickWhenStable()
        component("YEAR").assertTextContains("2026", substring = true)
        component("MONTH").assertTextContains("December", substring = true)
        compose.onNodeWithTag("cancelDateEntry").clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun dateDialogClearsLastComponentWithoutRemovingOtherEntries() {
        open("existing", entryFixture("DATE", "2026,1999"))
        val first = compose.onNodeWithTag("entrySelect-entries-0")
        first.clickWhenStable()
        compose.onNodeWithTag("dateClear-entries-0-YEAR").clickWhenStable()
        DateComponent.entries.forEach { part ->
            compose.onNodeWithTag("dateComponent-entries-0-${part.name}").assertIsEnabled()
            compose.onNodeWithTag("dateClear-entries-0-${part.name}").assertIsNotEnabled()
        }
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        first.assertTextContains("1999")
        compose.onNodeWithTag("entrySelect-entries-1").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DATE, "1999"), savedValues["entries"])
        }
    }


    @Test fun emptyDatePickersSelectOnlyYearAndStartOtherListsAtTop() {
        val clock = LocalDateTime.of(2026, 12, 24, 21, 48, 55)
        var confirmed = false
        var result: PartialDate? = PartialDate(1999)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    DateEntryDialog("Date", null, "entries", 0, clock = { clock },
                        onClose = {}, onConfirm = { result = it; confirmed = true })
                }
            }
        }
        for (component in DateComponent.entries) {
            val row = compose.onNodeWithTag("dateComponent-entries-0-${component.name}")
            row.performScrollTo().assertTextContains("-", substring = true).clickWhenStable()
            val current = requireNotNull(PartialDate.now(clock)[component])
            if (component == DateComponent.YEAR) {
                compose.onNodeWithTag("dateYearInput").assertEditedTitle(current.toString())
                compose.onNodeWithTag("yearChoice-$current").assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText("+10").assertDoesNotExist()
                compose.onNodeWithText("−10").assertDoesNotExist()
                compose.onNodeWithTag("cancelYearSelector").clickWhenStable()
            } else {
                // No explicit scrolling: the first option is visible but nothing is selected.
                val first = requireNotNull(component.range).first
                compose.onNodeWithTag("valueChoice-$first").assertIsDisplayed().assertIsEnabled().assertIsNotSelected()
                compose.onNodeWithTag("confirmValueChoice").assertIsNotEnabled()
                compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
            }
            row.performScrollTo().assertTextContains("-", substring = true)
            compose.onNodeWithTag("dateClear-entries-0-${component.name}").assertIsNotEnabled()
        }
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.runOnIdle { assertTrue(confirmed); assertNull(result) }
    }

    @Test fun filledDatePickersStartAtTheirSavedValuesInsteadOfLocalClock() {
        val clock = LocalDateTime.of(2026, 12, 24, 21, 48, 55)
        val original = PartialDate(1999, 3, 10, 4, 17, 26)
        var confirmed = false
        var result: PartialDate? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    DateEntryDialog("Date", original, "entries", 0, clock = { clock },
                        onClose = {}, onConfirm = { result = it; confirmed = true })
                }
            }
        }
        for (component in DateComponent.entries) {
            compose.onNodeWithTag("dateComponent-entries-0-${component.name}").performScrollTo().clickWhenStable()
            val current = requireNotNull(original[component])
            if (component == DateComponent.YEAR) {
                compose.onNodeWithTag("dateYearInput").assertEditedTitle(current.toString())
                compose.onNodeWithTag("yearChoice-$current").assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText("+10").assertDoesNotExist()
                compose.onNodeWithText("−10").assertDoesNotExist()
                compose.onNodeWithTag("cancelYearSelector").clickWhenStable()
            } else {
                compose.onNodeWithTag("valueChoice-$current").assertIsDisplayed().assertIsEnabled().assertIsSelected()
                compose.onNodeWithTag("confirmValueChoice").assertIsEnabled()
                compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
            }
        }
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.runOnIdle { assertTrue(confirmed); assertEquals(original, result) }
    }

    @Test fun preselectedYearCanBeConfirmedAndOtherComponentsRequireExplicitSelection() {
        val clock = LocalDateTime.of(2026, 12, 24, 21, 48, 55)
        val expected = PartialDate.now(clock)
        var result: PartialDate? = null
        var confirmed = false
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    DateEntryDialog("Date", null, "entries", 0, clock = { clock },
                        onClose = {}, onConfirm = { result = it; confirmed = true })
                }
            }
        }
        compose.onNodeWithTag("dateComponent-entries-0-YEAR").clickWhenStable()
        compose.onNodeWithTag("yearChoice-2026").assertIsSelected()
        compose.onNodeWithTag("confirmYearInput").assertIsEnabled().clickWhenStable()
        for (component in DateComponent.entries.drop(1)) {
            val value = requireNotNull(expected[component])
            val first = requireNotNull(component.range).first
            compose.onNodeWithTag("valueChoice-$first").assertIsDisplayed().assertIsNotSelected()
            compose.onNodeWithTag("confirmValueChoice").assertIsNotEnabled()
            compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-$value"))
            compose.onNodeWithTag("valueChoice-$value").assertIsEnabled().assertIsNotSelected().clickWhenStable()
        }
        compose.runOnIdle { assertFalse(confirmed); assertNull(result) }
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.runOnIdle { assertTrue(confirmed); assertEquals(expected, result) }
    }

    @Test fun emptyDayStartsUnselectedAndInvalidCalendarDaysRemainDisabled() {
        val clock = LocalDateTime.of(2026, 1, 31, 12, 0, 0)
        var result: PartialDate? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    DateEntryDialog("Date", PartialDate(2025, 2), "entries", 0, clock = { clock },
                        onClose = {}, onConfirm = { result = it })
                }
            }
        }
        compose.onNodeWithTag("dateComponent-entries-0-DAY").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("valueChoice-1").assertIsDisplayed().assertIsEnabled().assertIsNotSelected()
        compose.onNodeWithTag("confirmValueChoice").assertIsNotEnabled()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-31"))
        compose.onNodeWithTag("valueChoice-31").assertIsNotEnabled().assertIsNotSelected()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-28"))
        compose.onNodeWithTag("valueChoice-28").assertIsEnabled().assertIsNotSelected().clickWhenStable()
        // Stop automatic progression at Hour; choosing a day must not fill it.
        compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-HOUR").performScrollTo()
            .assertTextContains("-", substring = true)
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.runOnIdle { assertEquals(PartialDate(2025, 2, 28), result) }
    }

    @Test fun yearSelectorAcceptsHugeYearsAndBCWithoutNestedPicker() {
        open("existing", entryFixture("DATE", "2026"))
        val entry = compose.onNodeWithTag("entrySelect-entries-0")
        entry.clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-YEAR").clickWhenStable()
        val input = compose.onNodeWithTag("dateYearInput")
        val confirm = compose.onNodeWithTag("confirmYearInput")
        input.performTextReplacement("0")
        confirm.assertIsNotEnabled()
        input.performTextReplacement("65000000")
        confirm.assertIsEnabled()
        compose.onNodeWithTag("dateYearEra").assertTextContains("AD").clickWhenStable()
        compose.onNodeWithTag("dateYearEra").assertTextContains("BC")
        confirm.clickWhenStable()
        compose.onNodeWithTag("valueChoices").assertExists()
        compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-YEAR").assertTextContains("65,000,000 BC", substring = true)
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        entry.assertTextContains("65,000,000 BC")
        entry.clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-YEAR").clickWhenStable()
        input.assertEditedTitle("65000000")
        compose.onNodeWithTag("dateYearEra").assertTextContains("BC")
        compose.onNodeWithTag("cancelYearSelector").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(FieldValue.Dates(listOf(PartialDate(-64999999))), savedValues["entries"])
        }
    }

    @Test fun manualYearSelectionRespectsExistingLeapDayAndEra() {
        open("existing", entryFixture("DATE", "2024-02-29"))
        val entry = compose.onNodeWithTag("entrySelect-entries-0")
        entry.clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-YEAR").clickWhenStable()
        val input = compose.onNodeWithTag("dateYearInput")
        val confirm = compose.onNodeWithTag("confirmYearInput")
        input.performTextReplacement("1")
        confirm.assertIsNotEnabled() // 1 AD is not a leap year.
        compose.onNodeWithTag("dateYearEra").clickWhenStable()
        confirm.assertIsEnabled() // 1 BC is astronomical year zero, a Gregorian leap year.
        confirm.clickWhenStable()
        // Month already exists: accepting Year returns directly to the overview.
        compose.onNodeWithTag("valueChoices").assertDoesNotExist()
        compose.onNodeWithTag("confirmDateEntry").clickWhenStable()
        entry.assertTextContains("February 29, 1 BC")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(FieldValue.Dates(listOf(PartialDate(0, 2, 29))), savedValues["entries"])
        }
    }

    @Test fun dateProgressionStopsBeforeAnAlreadyFilledFinerComponent() {
        open("existing", entryFixture("DATE", "@2/5/12"))
        compose.onNodeWithTag("entrySelect-entries-0").clickWhenStable()
        compose.onNodeWithTag("dateComponent-entries-0-MONTH").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("valueChoices").performScrollToNode(hasTestTag("valueChoice-3"))
        compose.onNodeWithTag("valueChoice-3").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").assertExists()
        compose.onNodeWithTag("dateComponent-entries-0-DAY").assertTextContains("5", substring = true)
        compose.onNodeWithTag("dateComponent-entries-0-MONTH").clickWhenStable()
        compose.onNodeWithTag("valueChoice-3").assertIsSelected()
        compose.onNodeWithTag("confirmValueChoice").clickWhenStable()
        compose.onNodeWithTag("confirmDateEntry").assertExists().clickWhenStable()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DATE, "@1/3/5/12"), savedValues["entries"])
        }
    }

    @Test fun periodSelectionCancellationDoesNotStorePartialRangeAndRepeatedRangesAreAllowed() {
        val year = Year.now().value
        open("existing", entryFixture("PERIOD", "$year:$year,1999:2000"))
        compose.onNodeWithTag("entryAdd-entries").clickWhenStable()
        val entry = compose.onNodeWithTag("entrySelect-entries-2")
        fun selectYear(endpoint: String) {
            compose.onNodeWithTag("periodComponent-entries-2-$endpoint-YEAR").performScrollTo().clickWhenStable()
            compose.onNodeWithTag("yearChoice-$year").clickWhenStable()
            compose.onNodeWithTag("valueChoice-1").assertIsDisplayed().assertIsNotSelected()
            compose.onNodeWithTag("confirmValueChoice").assertIsNotEnabled()
            compose.onNodeWithTag("cancelValueChoice").clickWhenStable()
        }
        compose.onNodeWithTag("confirmPeriodEntry").assertExists()
        compose.onNodeWithTag("periodEnd-entries-2").assertIsNotEnabled()
        selectYear("start")
        compose.onNodeWithTag("confirmPeriodEntry").assertIsNotEnabled()
        compose.onNodeWithTag("periodEnd-entries-2").clickWhenStable()
        compose.onNodeWithTag("cancelPeriodEntry").clickWhenStable()
        entry.assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled().clickWhenStable()
        selectYear("start")
        compose.onNodeWithTag("periodEnd-entries-2").clickWhenStable()
        compose.onNodeWithTag("periodComponent-entries-2-end-MONTH").assertIsNotEnabled()
        selectYear("end")
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").assertTextContains("1999", substring = true)
        entry.assertTextContains(year.toString(), substring = true)
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.PERIOD, "$year:$year,1999:2000,$year:$year"), savedValues["entries"])
        }
    }

    @Test fun periodStartPrecisionChangesPreserveEndUntilRepaired() {
        val clock = LocalDateTime.of(2026, 12, 27, 8, 21, 30)
        var result: PartialPeriod? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    editorView = LocalView.current
                    PeriodEntryDialog("Period", PartialPeriod.decode("@1/3:@1/6/5/12"), "entries", 0,
                        clock = { clock }, onClose = {}, onConfirm = { result = it })
                }
            }
        }
        compose.onNodeWithTag("periodComponent-entries-0-start-YEAR").clickWhenStable()
        compose.onNodeWithTag("confirmYearInput").clickWhenStable()
        // Existing Month is not opened automatically.
        compose.onNodeWithTag("confirmPeriodEntry").assertIsNotEnabled()
        compose.onNodeWithTag("periodEnd-entries-0").assertTextContains("June 5", substring = true).clickWhenStable()
        compose.onNodeWithTag("periodComponent-entries-0-end-MONTH").assertIsNotEnabled()
        compose.onNodeWithTag("periodComponent-entries-0-end-DAY").assertTextContains("5", substring = true)
        compose.onNodeWithTag("periodComponent-entries-0-end-YEAR").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("confirmYearInput").clickWhenStable()
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled()
        // Removing the Start year again preserves the complete End until explicit repair.
        compose.onNodeWithTag("periodStart-entries-0").clickWhenStable()
        compose.onNodeWithTag("periodClear-entries-0-start-YEAR").clickWhenStable()
        compose.onNodeWithTag("confirmPeriodEntry").assertIsNotEnabled()
        compose.onNodeWithTag("periodEnd-entries-0").clickWhenStable()
        compose.onNodeWithTag("periodComponent-entries-0-end-YEAR").assertIsNotEnabled()
        compose.onNodeWithTag("periodClear-entries-0-end-YEAR").clickWhenStable()
        compose.onNodeWithTag("periodComponent-entries-0-end-HOUR").performScrollTo().assertTextContains("12", substring = true)
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled().clickWhenStable()
        compose.runOnIdle { assertEquals(PartialPeriod.decode("@1/3:@1/6/5/12"), result) }
    }

    @Test fun periodNowAndPresentAreDistinctAndPresentRequiresYear() {
        val clock = LocalDateTime.of(2026, 12, 27, 8, 21, 30)
        var result: PartialPeriod? = null
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH, false) {
                    editorView = LocalView.current
                    PeriodEntryDialog("Period", PartialPeriod.decode("@3/23:@3/2"), "entries", 0,
                        clock = { clock }, onClose = {}, onConfirm = { result = it })
                }
            }
        }
        assertFixedEntryActions("periodComponents-entries-0-start", "periodComponent-entries-0-start-YEAR",
            "periodComponent-entries-0-start-SECOND", "confirmPeriodEntry", "periodNow-entries-0-start")
        compose.onNodeWithTag("periodPresent-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("periodEnd-entries-0").clickWhenStable()
        assertFixedEntryActions("periodComponents-entries-0-end", "periodComponent-entries-0-end-YEAR",
            "periodComponent-entries-0-end-SECOND", "confirmPeriodEntry", "periodNow-entries-0-end", "periodPresent-entries-0")
        val present = compose.onNodeWithTag("periodPresent-entries-0").assertIsDisplayed().assertIsNotEnabled()
        val now = compose.onNodeWithTag("periodNow-entries-0-end").assertIsDisplayed()
        assertTrue(present.getBoundsInRoot().bottom <= now.getBoundsInRoot().top)
        now.clickWhenStable()
        compose.onNodeWithTag("periodComponent-entries-0-end-YEAR").performScrollTo().assertTextContains("-", substring = true)
        compose.onNodeWithTag("periodComponent-entries-0-end-HOUR").performScrollTo().assertTextContains("8 AM", substring = true)
        compose.onNodeWithTag("periodStart-entries-0").clickWhenStable()
        compose.onNodeWithTag("periodNow-entries-0-start").assertIsDisplayed().clickWhenStable()
        compose.onNodeWithTag("periodEnd-entries-0").clickWhenStable()
        compose.onNodeWithTag("confirmPeriodEntry").assertIsNotEnabled()
        compose.onNodeWithTag("periodPresent-entries-0").assertIsDisplayed().assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("periodEnd-entries-0").assertTextContains("Present", substring = true)
        now.assertIsDisplayed().assertIsEnabled()
        present.assertIsDisplayed().assertIsNotEnabled()
        assertTrue(present.getBoundsInRoot().bottom <= now.getBoundsInRoot().top)
        compose.onNodeWithTag("confirmPeriodEntry").assertIsEnabled().clickWhenStable()
        compose.runOnIdle { assertEquals(PartialPeriod(PartialDate.now(clock), PeriodEnd.Present), result) }
    }

    @Test fun periodViewShowsLocalizedRangesWithoutRedundantDayEquivalents() {
        val data = entryFixture("PERIOD", "@1/2:@1/3,@1/2/1:@1/3,@2/25:@2/5,@3/23/0:@3/2/0,2024:PRESENT")
        val clock = LocalDateTime.of(2025, 1, 1, 0, 0)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.FRENCH, false) {
                    CardViewScreen(data, data.cards.single(), onBack = {}, onEdit = {}, onDelete = {}, onDeleted = {}, clock = { clock })
                }
            }
        }
        for ((index, expected) in listOf("1 mois", "28 à 29 jours", "8 à 11 jours", "3 heures", "1 an").withIndex()) {
            compose.onNodeWithTag("periodViewDuration-entries-$index").assertTextEquals(expected)
        }
        compose.onNodeWithTag("periodViewEntry-entries-3").assertTextEquals(periodLabel(PartialPeriod.decode("@3/23/0:@3/2/0"), java.util.Locale.FRENCH, false, "Jour", "Présent"))
        compose.onNodeWithTag("periodViewEntry-entries-4").assertTextContains("Présent", substring = true)
    }

    @Test fun removingLastNumberLeavesOnlyAddAndRequestsCardDeletion() {
        open("existing", entryFixture("NUMBER", "3"))
        compose.onNodeWithTag("entryRemove-entries-0").clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertDoesNotExist()
        compose.onNodeWithTag("cardInput-entries-1").assertDoesNotExist()
        val add = compose.onNodeWithTag("entryAdd-entries").assertIsEnabled()
        add.clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertIsFocused().assertEditedTitle("")
        compose.onNodeWithTag("entryRemove-entries-0").performScrollTo().clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertDoesNotExist()
        add.assertIsEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("cancelEmptyCard").clickWhenStable()
        compose.onNodeWithTag("cardInput-entries").assertDoesNotExist()
        add.assertIsEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("deleteEmptiedCard").clickWhenStable()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(0, saves) }
    }
    @Test fun durationNormalizeIsStagedAndUsesAllGregorianAverageUnits() {
        open("existing", entryFixture("DURATION", ":25:400:49:90:,:::::0"))
        val first = compose.onNodeWithTag("entrySelect-entries-0")
        first.clickWhenStable()
        compose.onNodeWithTag("durationInput-0").assertEditedTitle("")
        compose.onNodeWithTag("durationClear-0").assertIsNotEnabled()
        assertFixedEntryActions("durationComponents-entries-0", "durationInput-0", "durationInput-5",
            "confirmDurationEntry", "normalizeDuration")
        compose.onNodeWithTag("normalizeDuration").assertIsDisplayed().assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("durationInput-0").performScrollTo().assertEditedTitle("3")
        compose.onNodeWithTag("durationInput-1").performScrollTo().assertEditedTitle("2")
        compose.onNodeWithTag("durationInput-2").performScrollTo().assertEditedTitle("6")
        compose.onNodeWithTag("durationInput-3").performScrollTo().assertEditedTitle("10")
        compose.onNodeWithTag("durationInput-4").performScrollTo().assertEditedTitle("11")
        compose.onNodeWithTag("durationInput-5").performScrollTo().assertEditedTitle("42")
        compose.onNodeWithTag("normalizeDuration").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("cancelDurationEntry").clickWhenStable()
        first.performScrollTo().assertTextContains("25 months, 400 days, 49 hours, 90 minutes")
        first.clickWhenStable()
        compose.onNodeWithTag("normalizeDuration").assertIsDisplayed().clickWhenStable()
        compose.onNodeWithTag("confirmDurationEntry").clickWhenStable()
        first.performScrollTo().assertTextContains("3 years, 2 months, 6 days, 10 hours, 11 minutes, 42 seconds")
        compose.onNodeWithTag("entrySelect-entries-1").performScrollTo().assertTextContains("0 seconds")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DURATION, "3:2:6:10:11:42,:::::0"), savedValues["entries"])
        }
    }

    @Test fun durationEntriesUseCompactRowsAndSingleAddAndSupportReordering() {
        open("existing", entryFixture("DURATION", "::::90:,:::::15"))
        assertCompactDialogRows()
        compose.onNodeWithTag("entryDown-entries-0").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("15 seconds")
        compose.onNodeWithTag("entrySelect-entries-1").assertTextContains("90 minutes")
        compose.onNodeWithTag("entryRemove-entries-0").clickWhenStable()
        compose.onNodeWithTag("cancelRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("15 seconds")
        compose.onNodeWithTag("entryRemove-entries-1").clickWhenStable()
        compose.onNodeWithTag("confirmRemoveEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-1").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DURATION, ":::::15"), savedValues["entries"])
        }
    }

    @Test fun durationEditorAllowsIndependentInputsAndAppendsOnlyConfirmedEntries() {
        open("existing", entryFixture("DURATION", "::::90:,:::::15"))
        val add = compose.onNodeWithTag("entryAdd-entries")
        add.performScrollTo().clickWhenStable()
        compose.onNodeWithTag("confirmDurationEntry").assertExists()
        compose.onNodeWithTag("normalizeDuration").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("cancelDurationEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-2").assertDoesNotExist()
        add.performScrollTo().clickWhenStable()
        compose.onNodeWithTag("confirmDurationEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-2").assertDoesNotExist()
        add.performScrollTo().clickWhenStable()
        val minutes = compose.onNodeWithTag("durationInput-4").performScrollTo()
        minutes.clickWhenStable().performTextInput("90")
        minutes.assertEditedTitle("90")
        compose.onNodeWithTag("confirmDurationEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").performScrollTo().assertTextContains("90 minutes")
        compose.onNodeWithTag("entrySelect-entries-1").performScrollTo().assertTextContains("15 seconds")
        compose.onNodeWithTag("entrySelect-entries-2").performScrollTo().assertTextContains("90 minutes")
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DURATION, "::::90:,:::::15,::::90:"), savedValues["entries"])
        }
    }

    @Test fun emptyDurationFieldStartsWithOnlyAddAndCanCreateItsFirstValue() {
        open(data = entryFixture("DURATION"))
        val add = compose.onNodeWithTag("entryAdd-entries")
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryRemove-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        add.assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("cancelDurationEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        add.clickWhenStable()
        compose.onNodeWithTag("durationInput-5").performScrollTo().clickWhenStable().performTextInput("0")
        compose.onNodeWithTag("confirmDurationEntry").clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("0 seconds")
        compose.onNodeWithTag("entryUp-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("entryDown-entries-0").assertIsNotEnabled()
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DURATION, ":::::0"), savedValues["entries"])
        }
    }

    @Test fun clearingLastDurationLeavesOnlyAddAndKeepsEmptyCardDecision() {
        open("existing", entryFixture("DURATION", ":::::0"))
        compose.onNodeWithTag("entrySelect-entries-0").clickWhenStable()
        compose.onNodeWithTag("durationClear-5").performScrollTo().assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("confirmDurationEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryRemove-entries-0").assertDoesNotExist()
        compose.onNodeWithTag("entryAdd-entries").assertIsEnabled()
        compose.onNodeWithTag("confirmCard").clickWhenStable()
        compose.onNodeWithTag("deleteEmptiedCard").assertExists().clickWhenStable()
        compose.runOnIdle { assertEquals(1, deletes); assertEquals(0, saves) }
    }

    @Test fun durationInputsAlignWithClearButtonsAndKeepImeActions() {
        open("existing", entryFixture("DURATION", "::::90:"))
        compose.onNodeWithTag("entrySelect-entries-0").clickWhenStable()
        val fontScale = compose.runOnIdle { editorView!!.resources.configuration.fontScale }
        for (index in 0..5) {
            val input = compose.onNodeWithTag("durationInput-$index").performScrollTo().getBoundsInRoot()
            val clear = compose.onNodeWithTag("durationClear-$index").getBoundsInRoot()
            assertEquals(48f, (clear.bottom - clear.top).value, 1f)
            assertEquals(48f, (clear.right - clear.left).value, 1f)
            assertTrue(input.right <= clear.left)
            assertTrue((input.bottom - input.top).value >= 47f)
            if (fontScale <= 1f) {
                assertEquals(input.top.value, clear.top.value, 1f)
                assertEquals(input.bottom.value, clear.bottom.value, 1f)
            }
        }
        val years = compose.onNodeWithTag("durationInput-0").performScrollTo()
        years.clickWhenStable().performTextInput("2")
        years.performImeAction()
        val months = compose.onNodeWithTag("durationInput-1").assertIsFocused()
        months.performTextInput("3")
        val seconds = compose.onNodeWithTag("durationInput-5").performScrollTo()
        seconds.clickWhenStable().performTextInput("7")
        seconds.performImeAction()
        seconds.assertIsNotFocused()
        compose.onNodeWithTag("durationInput-0").performScrollTo().assertEditedTitle("2")
        compose.onNodeWithTag("durationInput-1").performScrollTo().assertEditedTitle("3")
        compose.onNodeWithTag("durationInput-4").performScrollTo().assertEditedTitle("90")
        seconds.performScrollTo().assertEditedTitle("7")
        compose.onNodeWithTag("confirmDurationEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("2 years, 3 months, 90 minutes, 7 seconds")
    }

    @Test fun durationInputsKeepExplicitZeroAndRejectInvalidQuantities() {
        open("existing", entryFixture("DURATION", ":::0::"))
        compose.onNodeWithTag("entrySelect-entries-0").assertTextContains("0 hours").clickWhenStable()
        val hour = compose.onNodeWithTag("durationInput-3").performScrollTo()
        hour.assertEditedTitle("0")
        compose.onNodeWithTag("durationClear-3").assertIsEnabled()
        hour.clickWhenStable().performTextReplacement("-1")
        compose.onNodeWithTag("confirmDurationEntry").assertIsNotEnabled()
        val normalize = compose.onNodeWithTag("normalizeDuration")
        awaitStableTapTarget(normalize)
        normalize.assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("durationClear-3").performScrollTo().clickWhenStable()
        hour.assertEditedTitle("")
        val second = compose.onNodeWithTag("durationInput-5").performScrollTo()
        second.clickWhenStable().performTextInput("0")
        compose.onNodeWithTag("confirmDurationEntry").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("entrySelect-entries-0").performScrollTo().assertTextContains("0 seconds")
        compose.onNodeWithTag("confirmCard").assertIsEnabled().clickWhenStable()
        compose.onNodeWithTag("confirmCardChanges").clickWhenStable()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertEquals(CardValueDraft.parse(FieldType.DURATION, ":::::0"), savedValues["entries"])
        }
    }

    @Test fun durationViewUsesLocalizedUnitsAndRetainsEachEnteredRepresentation() {
        val data = entryFixture("DURATION", "2::3:::,::::90:,:::1:30:,1:0::::,:::::0")
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.FRENCH, true) {
                    CardViewScreen(data, data.cards.single(), onBack = {}, onEdit = {}, onDelete = {}, onDeleted = {})
                }
            }
        }
        compose.onNodeWithText("2 ans, 3 jours\n90 minutes\n1 heure, 30 minutes\n1 an, 0 mois\n0 seconde").assertExists()
    }

}
