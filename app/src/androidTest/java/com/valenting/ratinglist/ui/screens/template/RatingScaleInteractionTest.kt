package com.valenting.ratinglist.ui.screens.template

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.ChoiceOption
import com.valenting.ratinglist.domain.ChoiceScaleEdit
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChoiceScaleInteractionTest {
    @get:Rule val compose = createComposeRule()
    private var confirmed: ChoiceScaleEdit? = null
    private val initial = ChoiceScaleEdit(CollectionRules.defaultRatings.mapIndexed { i, label -> ChoiceOption("rating-$i", label) })

    private fun openEditor(usage: Map<String, Int> = emptyMap()) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    ExistingChoiceScaleDialog(initial, initial, usage, onClose = {}, onConfirm = { confirmed = it })
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun repeatedRealAddTapsFocusNewChoiceWithoutLosingPreviousEdits() {
        openEditor()
        val seen = mutableSetOf<String>()
        repeat(3) { index ->
            compose.onNodeWithTag("addRating").performTouchInput { click() }
            compose.waitUntil(timeoutMillis = 5_000) {
                val nodes = compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes()
                nodes.size == 1 && nodes.single().config[SemanticsProperties.TestTag].let {
                    it.startsWith("choiceLabel-") && it !in seen
                }
            }
            val focused = compose.onNode(isFocused() and hasSetTextAction())
            assertTrue(seen.add(focused.fetchSemanticsNode().config[SemanticsProperties.TestTag]))
            focused.performTextInput("New $index")
            focused.assertIsFocused()
        }
        compose.onNodeWithTag("confirmChoiceScale").performClick()
        compose.runOnIdle {
            assertEquals(initial.options, requireNotNull(confirmed).options.take(initial.options.size))
            assertEquals(listOf("New 0", "New 1", "New 2"), requireNotNull(confirmed).options.takeLast(3).map { it.label })
        }
    }

    @Test fun repeatedReordersAnchorTheSameChoiceArrowAndKeepItsId() {
        openEditor()
        val id = "rating-8"
        compose.onNodeWithTag("choiceOptions").performScrollToKey(id)
        val up = compose.onNodeWithTag("choiceMoveUp-$id")
        val top = up.getUnclippedBoundsInRoot().top
        repeat(2) {
            up.performTouchInput { click() }
            compose.waitForIdle()
            val current = up.getUnclippedBoundsInRoot().top
            assertTrue("Rating arrow moved from $top to $current", current >= top - 2.dp && current <= top + 2.dp)
        }
        val down = compose.onNodeWithTag("choiceMoveDown-$id")
        down.performTouchInput { click() }
        compose.waitForIdle()
        val current = down.getUnclippedBoundsInRoot().top
        assertTrue(current >= top - 2.dp && current <= top + 2.dp)
        compose.onNodeWithTag("confirmChoiceScale").performClick()
        compose.runOnIdle {
            val saved = requireNotNull(confirmed)
            assertEquals(7, saved.options.indexOfFirst { it.id == id })
            assertEquals(initial.options[8], saved.options[7])
            assertEquals(initial.options.map { it.id }.toSet(), saved.options.map { it.id }.toSet())
        }
    }

    @Test fun usedChoiceCanBeEditedAndRemovalRequiresConfirmation() {
        openEditor(mapOf("rating-0" to 3))
        val label = compose.onNodeWithTag("choiceLabel-rating-0")
        label.performTextReplacement("Excellent")
        compose.onNodeWithTag("choiceRemove-rating-0").performClick()
        compose.onNodeWithText("The choice Excellent is used by 3 cards.", substring = true).assertExists()
        compose.onNodeWithTag("cancelRemoveChoice").performClick()
        label.assertExists()
        compose.onNodeWithTag("choiceRemove-rating-0").performClick()
        compose.onNodeWithTag("confirmRemoveChoice").performClick()
        label.assertDoesNotExist()
        compose.onNodeWithTag("confirmChoiceScale").performClick()
        compose.runOnIdle {
            val saved = requireNotNull(confirmed)
            assertEquals(initial.options.drop(1), saved.options)
            assertEquals(mapOf("rating-0" to null), saved.replacements)
        }
    }

}
