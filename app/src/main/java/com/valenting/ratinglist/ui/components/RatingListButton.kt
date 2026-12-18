package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
) {
    val colors = RatingListTokens.colors
    Button(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minHeight = 48.dp),
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (destructive) colors.duplicate else if (primary) colors.primary else colors.standardButton,
            contentColor = if (destructive) colors.onDestructive else if (primary) colors.onPrimary else colors.text,
        ),
        border = if (!primary && !destructive && enabled) BorderStroke(1.dp, colors.border) else null,
    ) {
        Text(text = label)
    }
}
