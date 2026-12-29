package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/** Keep the caller's String as the draft source of truth while retaining cursor,
 * selection and IME composition locally. Each new focus session starts at the end;
 * neither recomposition nor subsequent taps within that session move the cursor.
 */
@Composable
internal fun EndOnFocusTextInput(value: String, onValueChange: (String) -> Unit, modifier: Modifier,
    content: @Composable (TextFieldValue, (TextFieldValue) -> Unit, Modifier) -> Unit) {
    var editingValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(value, selection = TextRange(value.length)))
    }
    var focused by remember { mutableStateOf(false) }
    var focusGeneration by remember { mutableIntStateOf(0) }
    var settlingFocus by remember { mutableStateOf(false) }
    val latestText = rememberUpdatedState(value)
    var lastReportedText by remember(value) { mutableStateOf(value) }

    // Like the String text-field overload, feed external changes back immediately
    // (including clear, Normalize, or rejected input), retaining valid selection.
    val rememberedValue = editingValue
    val input = if (rememberedValue.text == value) rememberedValue
        else rememberedValue.copy(text = value, composition = null)
    SideEffect {
        if (editingValue === rememberedValue && rememberedValue != input) editingValue = input
    }
    LaunchedEffect(focusGeneration) {
        if (settlingFocus) {
            // A tap that acquires focus can also report its hit-tested selection.
            // Settle that initial placement for one frame, not the whole session.
            withFrameNanos { }
            if (focused && settlingFocus) {
                val text = latestText.value
                editingValue = TextFieldValue(text, selection = TextRange(text.length))
            }
            settlingFocus = false
        }
    }
    content(input, { next ->
        val textChanged = next.text != lastReportedText
        editingValue = if (settlingFocus && !textChanged)
            next.copy(selection = TextRange(next.text.length)) else next
        if (textChanged) {
            // Never delay typing or override a selection after a real edit.
            settlingFocus = false
            lastReportedText = next.text
            onValueChange(next.text)
        }
    }, modifier.onFocusChanged { state ->
        val nowFocused = state.isFocused
        if (nowFocused && !focused) {
            val text = latestText.value
            editingValue = TextFieldValue(text, selection = TextRange(text.length))
            settlingFocus = true
            focusGeneration++
        } else if (!nowFocused) settlingFocus = false
        focused = nowFocused
    })
}

/** Outlined inputs use the same focus behavior as the compact BasicTextField. */
@Composable
internal fun EndOnFocusOutlinedTextField(value: String, onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, singleLine: Boolean = false,
    minLines: Int = 1, maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null,
    isError: Boolean = false, shape: Shape = OutlinedTextFieldDefaults.shape,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors()) {
    EndOnFocusTextInput(value, onValueChange, modifier) { input, change, focusModifier ->
        OutlinedTextField(input, change, modifier = focusModifier, enabled = enabled,
            singleLine = singleLine, minLines = minLines, maxLines = maxLines,
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            label = label, placeholder = placeholder, isError = isError, shape = shape, colors = colors)
    }
}
