package com.valenting.ratinglist.ui.screens.template

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.data.preferences.AppLanguage
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.RatingChoice
import com.valenting.ratinglist.domain.RatingScaleEdit
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RatingScaleInteractionTest {
    @get:Rule val compose = createComposeRule()
    private var confirmed: RatingScaleEdit? = null
    private val initial = RatingScaleEdit(CollectionRules.defaultRatings.mapIndexed { i, label -> RatingChoice("rating-$i", label) })

    private fun openEditor(usage: Map<String, Int> = emptyMap()) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                RatingListLanguage(AppLanguage.ENGLISH) {
                    ExistingRatingScaleDialog(initial, initial, usage, onClose = {}, onConfirm = { confirmed = it })
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun repeatedRealAddTapsFocusNewRatingWithoutLosingPreviousEdits() {
        openEditor()
        val seen = mutableSetOf<String>()
        repeat(3) { index ->
            compose.onNodeWithTag("addRating").performTouchInput { click() }
            compose.waitUntil(timeoutMillis = 5_000) {
                val nodes = compose.onAllNodes(isFocused() and hasSetTextAction()).fetchSemanticsNodes()
                nodes.size == 1 && nodes.single().config[SemanticsProperties.TestTag].let {
                    it.startsWith("ratingLabel-") && it !in seen
                }
            }
            val focused = compose.onNode(isFocused() and hasSetTextAction())
            assertTrue(seen.add(focused.fetchSemanticsNode().config[SemanticsProperties.TestTag]))
            focused.performTextInput("New $index")
            focused.assertIsFocused()
        }
        compose.onNodeWithTag("confirmRatingScale").performClick()
        compose.runOnIdle {
            assertEquals(initial.options, requireNotNull(confirmed).options.take(initial.options.size))
            assertEquals(listOf("New 0", "New 1", "New 2"), requireNotNull(confirmed).options.takeLast(3).map { it.label })
        }
    }

    @Test fun repeatedReordersAnchorTheSameRatingArrowAndKeepItsId() {
        openEditor()
        val id = "rating-8"
        compose.onNodeWithTag("ratingOptions").performScrollToKey(id)
        val up = compose.onNodeWithTag("ratingMoveUp-$id")
        val top = up.getUnclippedBoundsInRoot().top
        repeat(2) {
            up.performTouchInput { click() }
            compose.waitForIdle()
            val current = up.getUnclippedBoundsInRoot().top
            assertTrue("Rating arrow moved from $top to $current", current >= top - 2.dp && current <= top + 2.dp)
        }
        val down = compose.onNodeWithTag("ratingMoveDown-$id")
        down.performTouchInput { click() }
        compose.waitForIdle()
        val current = down.getUnclippedBoundsInRoot().top
        assertTrue(current >= top - 2.dp && current <= top + 2.dp)
        compose.onNodeWithTag("confirmRatingScale").performClick()
        compose.runOnIdle {
            val saved = requireNotNull(confirmed)
            assertEquals(7, saved.options.indexOfFirst { it.id == id })
            assertEquals(initial.options[8], saved.options[7])
            assertEquals(initial.options.map { it.id }.toSet(), saved.options.map { it.id }.toSet())
        }
    }

    @Test fun usedScaleHasNoEditingControls() {
        openEditor(mapOf("rating-0" to 3))
        compose.onNodeWithTag("readOnlyRatingOptions").assertExists()
        compose.onNodeWithText("S").assertExists()
        compose.onNodeWithTag("addRating").assertDoesNotExist()
        compose.onNodeWithTag("ratingRemove-rating-1").assertDoesNotExist()
        compose.onNodeWithTag("confirmRatingScale").assertDoesNotExist()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        compose.onNodeWithTag("closeReadOnlyScale").performClick()
        compose.runOnIdle { assertNull(confirmed) }
    }
}
