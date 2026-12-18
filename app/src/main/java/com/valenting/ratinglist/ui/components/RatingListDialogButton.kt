package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Dialog actions need contrast on the gold surface, rather than a yellow accent. */
@Composable
fun RatingListDialogButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = RatingListTokens.colors.dialogAction),
        content = content,
    )
}
