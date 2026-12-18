package com.valenting.ratinglist.ui.screens.card

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.FieldValue
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.PartialPeriod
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
    private var savedValues: Map<String, FieldValue?> = emptyMap()
    private val snapshot = CollectionSnapshot(
        CollectionEntity("films", "Films", "films", secondaryFieldId = "rating"),
        listOf(FieldEntity("title", "films", "Title", "title", "TEXT", 0, true, true),
            FieldEntity("rating", "films", "Rating", "rating", "RATING", 1, true)),
        listOf(CardEntity("existing", "films", "Existing", "existing")),
        emptyList(), listOf(RatingOptionEntity("a", "rating", "A", "a", 0)))

    private fun open(cardId: String? = null, data: CollectionSnapshot = snapshot) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CardEditorScreen(data, cardId, onBack = { backs++ },
                        onSave = { _, values -> saves++; savedValues = values; "saved" }, onSaved = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun duplicatePrimaryIsLiveAndValidNameCanSave() {
        open()
        compose.onNodeWithTag("cardInput-title").assertIsFocused().performTextInput("existing")
        compose.onNodeWithTag("confirmCard").assertIsNotEnabled()
        compose.onNodeWithTag("cardInput-title").performTextReplacement("New film")
        compose.onNodeWithTag("confirmCard").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, saves); assertTrue(savedValues.isEmpty()) }
    }

    @Test fun editingUnchangedCardDoesNotWrite() {
        open("existing")
        compose.onNodeWithTag("confirmCard").performClick()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun cancelModifiedCardAsksBeforeDiscarding() {
        open("existing")
        compose.onNodeWithTag("cardInput-title").performTextReplacement("Changed")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard changes?").assertExists()
        compose.onNodeWithText("Keep editing").performClick()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(0, backs) }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.runOnIdle { assertEquals(0, saves); assertEquals(1, backs) }
    }

    @Test fun untouchedPeriodStaysEmpty() {
        val withPeriod = snapshot.copy(fields = snapshot.fields + FieldEntity("period", "films", "Period", "period", "PERIOD", 2, true))
        open(data = withPeriod)
        compose.onNodeWithTag("cardInput-title").performTextInput("New film")
        compose.onNodeWithTag("confirmCard").performClick()
        compose.runOnIdle {
            assertEquals(1, saves)
            assertNull(savedValues["period"])
        }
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
        val data = snapshot.copy(fields = snapshot.fields + listOf(dates, periods), values = listOf(
            FieldValueEntity("existing", dates.id, "films", textValue = "2001,2024-04-05"),
            FieldValueEntity("existing", periods.id, "films", textValue = "2001:2004,2024-02-29:2025-03")))
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    CardViewScreen(data, data.cards.single(), onBack = {}, onEdit = {}, onDelete = {}, onDeleted = {})
                }
            }
        }
        compose.onNodeWithTag("cardViewFields").performScrollToNode(hasTestTag("cardViewField-dates"))
        compose.onNodeWithText("2001\nApril 5, 2024").assertExists()
        compose.onNodeWithTag("cardViewFields").performScrollToNode(hasTestTag("cardViewField-periods"))
        compose.onNodeWithText("2001 – 2004\nFebruary 29, 2024 – March 2025").assertExists()
    }

    @Test fun frenchMonthYearStartsWithCapitalLetter() {
        val month = FieldEntity("month", "films", "Release", "release", "MONTH_YEAR", 2, true)
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.FRENCH) {
                    androidx.compose.material3.Text(cardValueDisplay(month, "2024-04", emptyList()))
                }
            }
        }
        compose.onNodeWithText("Avril 2024").assertExists()
    }

}
