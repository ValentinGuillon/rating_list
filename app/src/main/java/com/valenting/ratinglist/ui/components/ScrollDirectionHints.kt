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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import com.valenting.ratinglist.ui.theme.RatingListTokens

/**
 * Passive overflow cues: retain the content fade and draw a short, contrasting
 * directional triangle at each scrollable edge. The marker is independent of the content,
 * so a gap between rows cannot hide the indication that more content exists.
 * The isolated layer keeps the alpha mask from affecting the parent surface.
 * No extra layout space is reserved and no touch events are intercepted.
 * Apply before the scrolling modifier for a non-lazy scroll container.
 */
@Composable
fun Modifier.scrollDirectionHints(state: ScrollableState): Modifier {
    val markerColor = RatingListTokens.colors.muted
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            // Limit the fade to one quarter of very small viewports (e.g. with IME).
            val depth = minOf(24.dp.toPx(), size.height / 4f)
            if (depth < 1f || size.width <= 0f) return@drawWithContent
            // DstIn multiplies the content alpha by the brush alpha. The RGB
            // channels do not matter; transparency reveals the parent background.
            val up = state.canScrollBackward
            val down = state.canScrollForward
            if (up) {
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
            if (down) {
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
            // Draw after both alpha masks, not as part of the faded content.
            // A centered triangle points toward the hidden content. Preserve its
            // proportions when the viewport is compressed by the keyboard.
            val markerWidth = minOf(16.dp.toPx(), size.width / 2f, depth)
            val markerHeight = markerWidth / 2f
            val inset = minOf(2.dp.toPx(), depth / 3f)
            val centerX = size.width / 2f
            val halfWidth = markerWidth / 2f
            fun drawMarker(tipY: Float, baseY: Float) {
                val triangle = Path().apply {
                    moveTo(centerX, tipY)
                    lineTo(centerX - halfWidth, baseY)
                    lineTo(centerX + halfWidth, baseY)
                    close()
                }
                drawPath(path = triangle, color = markerColor)
            }
            if (up) drawMarker(inset, inset + markerHeight)
            if (down) drawMarker(size.height - inset, size.height - inset - markerHeight)
        }
}

/** A normal LazyColumn with non-interactive fading edges and overflow markers. */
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
