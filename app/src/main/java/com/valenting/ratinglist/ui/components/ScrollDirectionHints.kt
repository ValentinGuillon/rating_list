package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable

/**
 * Passive overflow cue: fade the content into its actual surrounding background
 * at an edge only if that direction can scroll. The isolated layer keeps the
 * alpha mask from affecting the parent surface, app bars or other content.
 * No extra layout space is reserved and no touch events are intercepted.
 * Apply before the scrolling modifier for a non-lazy scroll container.
 */
fun Modifier.scrollDirectionHints(state: ScrollableState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        // Limit the fade to one quarter of very small viewports (e.g. with IME).
        val depth = minOf(24.dp.toPx(), size.height / 4f)
        if (depth < 1f || size.width <= 0f) return@drawWithContent
        // DstIn multiplies the content alpha by the brush alpha. The RGB
        // channels do not matter; transparency reveals the parent background.
        if (state.canScrollBackward) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color.Black),
                    startY = 0f,
                    endY = depth,
                ),
                size = Size(size.width, depth),
                blendMode = BlendMode.DstIn,
            )
        }
        if (state.canScrollForward) {
            val start = size.height - depth
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startY = start,
                    endY = size.height,
                ),
                topLeft = Offset(0f, start),
                size = Size(size.width, depth),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** A normal LazyColumn with non-interactive fading overflow edges. */
@Composable
fun RatingListLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = modifier.scrollDirectionHints(state),
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}
