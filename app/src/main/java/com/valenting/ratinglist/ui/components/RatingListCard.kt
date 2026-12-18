package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Shared content surface; actual Home tiles and Preview Cards will compose this later. */
@Composable
fun RatingListCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    detail: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = RatingListTokens.colors
    val shape = MaterialTheme.shapes.large
    val border = BorderStroke(1.dp, colors.border)
    val body: @Composable () -> Unit = {
        Box(modifier = Modifier.padding(16.dp), content = content)
    }
    if (onClick == null) {
        Surface(
            modifier = modifier,
            shape = shape,
            color = if (detail) colors.detailPanel else colors.card,
            contentColor = colors.text,
            border = border,
            content = body,
        )
    } else {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = if (detail) colors.detailPanel else colors.card,
            contentColor = colors.text,
            border = border,
            content = body,
        )
    }
}
