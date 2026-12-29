package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valenting.ratinglist.ui.theme.RatingListTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EndOnFocusTextInputTest {
    @get:Rule val compose = createComposeRule()
    private var first by mutableStateOf("Existing content")
    private var second by mutableStateOf("12345")
    private var changes = 0

    private fun open(compact: Boolean) {
        compose.setContent {
            RatingListTheme(darkTheme = false) {
                val next = remember { FocusRequester() }
                val options = KeyboardOptions(imeAction = ImeAction.Next)
                val actions = KeyboardActions(onNext = { next.requestFocus() })
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    if (compact) {
                        CompactTextInput(first, { first = it; changes++ },
                            Modifier.fillMaxWidth().testTag("firstInput"), keyboardOptions = options, keyboardActions = actions)
                        CompactTextInput(second, { second = it; changes++ },
                            Modifier.fillMaxWidth().focusRequester(next).testTag("secondInput"))
                    } else {
                        EndOnFocusOutlinedTextField(first, { first = it; changes++ },
                            Modifier.fillMaxWidth().testTag("firstInput"), singleLine = true,
                            keyboardOptions = options, keyboardActions = actions)
                        EndOnFocusOutlinedTextField(second, { second = it; changes++ },
                            Modifier.fillMaxWidth().focusRequester(next).testTag("secondInput"), singleLine = true)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertCaret(offset: Int) {
        assertEquals(TextRange(offset), fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
    }

    private fun checkFocusSessions(compact: Boolean) {
        open(compact)
        val input = compose.onNodeWithTag("firstInput")
        val other = compose.onNodeWithTag("secondInput")
        // Real touch near the start of populated text must still acquire focus at the end.
        input.performTouchInput { click(Offset(width * 0.1f, center.y)) }
        input.assertIsFocused().assertCaret(first.length)
        compose.runOnIdle { assertEquals(0, changes) }
        input.performSemanticsAction(SemanticsActions.SetSelection) { it(0, 0, false) }
        input.assertCaret(0)
        input.performTextInput("Prefix ")
        compose.runOnIdle { assertEquals("Prefix Existing content", first) }
        // Keyboard Next must follow the same focus rule as a tap.
        input.performImeAction()
        other.assertIsFocused().assertCaret(second.length)
        input.performTouchInput { click(Offset(width * 0.1f, center.y)) }
        input.assertIsFocused().assertCaret(first.length)
        input.performTextInput("!")
        compose.runOnIdle { assertEquals("Prefix Existing content!", first) }
    }

    @Test fun outlinedInputsPlaceCaretAtEndOnTouchAndKeyboardRefocus() = checkFocusSessions(compact = false)

    @Test fun compactInputsPlaceCaretAtEndOnTouchAndKeyboardRefocus() = checkFocusSessions(compact = true)

    @Test fun compactExternalClearAndReplacementDoNotEmitSelectionChanges() {
        open(compact = true)
        val input = compose.onNodeWithTag("firstInput").performClick().assertIsFocused()
        input.performSemanticsAction(SemanticsActions.SetSelection) { it(2, 5, false) }
        compose.runOnIdle { assertEquals(0, changes); first = "" }
        input.assertCaret(0)
        assertEquals("", input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        compose.runOnIdle { first = "Replacement" }
        input.performImeAction()
        input.performClick().assertIsFocused().assertCaret("Replacement".length)
        compose.runOnIdle { assertEquals(0, changes); assertEquals("Replacement", first) }
    }
}
