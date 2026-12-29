package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Compact single-line input: no floating-label inset or Material text-field minimum.
 * At normal font scales it shares the standard 48 dp button height; larger
 * accessibility fonts may expand it rather than clipping the editable text. */
@Composable
internal fun CompactTextInput(value: String, onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier, label: String? = null, hint: String? = null,
    enabled: Boolean = true, trailing: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    errorMessage: String? = null, duplicateWarning: Boolean = false) {
    val colors = RatingListTokens.colors
    val shape = MaterialTheme.shapes.medium
    val style = MaterialTheme.typography.bodyLarge
    val borderColor = when {
        errorMessage != null -> colors.duplicate
        duplicateWarning -> colors.duplicateWarning
        else -> colors.border
    }
    val labelColor = if (errorMessage != null) colors.duplicate else colors.muted
    EndOnFocusTextInput(value, onValueChange, modifier) { input, change, focusModifier ->
        BasicTextField(value = input, onValueChange = change,
            modifier = focusModifier.heightIn(min = 48.dp).then(
                if (errorMessage == null) Modifier else Modifier.semantics { error(errorMessage) }),
            enabled = enabled, singleLine = true,
            keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
            textStyle = style.copy(color = if (enabled) colors.text else colors.muted),
            cursorBrush = SolidColor(if (errorMessage != null) colors.duplicate else colors.text), decorationBox = { innerTextField ->
                Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp)
                    .background(colors.input, shape).border(1.dp, borderColor, shape),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 3.dp)) {
                        if (label != null) Text(label, color = labelColor,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
                            if (value.isEmpty() && hint != null) Text(hint, color = colors.muted,
                                style = style, fontStyle = FontStyle.Italic, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            innerTextField()
                        }
                    }
                    trailing?.invoke()
                }
            })
    }
}
