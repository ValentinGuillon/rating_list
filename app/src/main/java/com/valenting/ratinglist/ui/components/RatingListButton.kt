package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Standard actions (including Add Collection and Add Card) are not bright yellow. */
@Composable
fun RatingListButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    destructive: Boolean = false,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    maxLines: Int = Int.MAX_VALUE,
) {
    RatingListActionButton(onClick, modifier, primary, enabled, destructive, contentPadding) {
        Text(text = label, maxLines = maxLines, overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis)
    }
}

/** A standard action button with a fixed, accessible 48 dp square footprint. */
@Composable
fun RatingListSquareButton(onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    RatingListActionButton(onClick, modifier.size(48.dp), false, enabled, false, PaddingValues(0.dp), content)
}

@Composable
private fun RatingListActionButton(onClick: () -> Unit, modifier: Modifier, primary: Boolean,
    enabled: Boolean, destructive: Boolean, contentPadding: PaddingValues,
    content: @Composable RowScope.() -> Unit) {
    val colors = RatingListTokens.colors
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        enabled = enabled,
        contentPadding = contentPadding,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (destructive) colors.duplicate else if (primary) colors.primary else colors.standardButton,
            contentColor = if (destructive) colors.onDestructive else if (primary) colors.onPrimary else colors.text,
        ),
        border = if (!primary && !destructive && enabled) BorderStroke(1.dp, colors.border) else null,
        content = content,
    )
}
