package com.valenting.ratinglist.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.ui.theme.DarkRatingListColors
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** A blocked swipe acknowledges the requested edge, without intercepting input. */
internal class SwipeBoundaryFeedback {
    data class Pulse(val forward: Boolean, val sequence: Long)
    private var sequence = 0L
    var pulse by mutableStateOf<Pulse?>(null)
        private set

    fun show(forward: Boolean) { pulse = Pulse(forward, ++sequence) }
    fun clear(expected: Pulse? = pulse) { if (pulse == expected) pulse = null }
}

@Composable
internal fun BoxScope.SwipeBoundaryFade(feedback: SwipeBoundaryFeedback) {
    val pulse = feedback.pulse ?: return
    // Keep the subtle dark-mode cue; widen the light-mode cue for visibility.
    val colors = RatingListTokens.colors
    val dark = colors == DarkRatingListColors
    val fadeColor = if (dark) colors.background else colors.detailPanel
    val maxDepth = if (dark) 36.dp else 112.dp
    key(pulse) {
        val opacity = remember { Animatable(1f) }
        LaunchedEffect(pulse) {
            opacity.animateTo(0f, tween(300))
            feedback.clear(pulse)
        }
        Box(Modifier.matchParentSize().testTag(if (pulse.forward) "swipeBoundaryRight" else "swipeBoundaryLeft")
            .drawBehind {
                val depth = minOf(maxDepth.toPx(), size.width / 3f)
                if (depth <= 0f || size.height <= 0f) return@drawBehind
                val edge = fadeColor.copy(alpha = 0.8f * opacity.value)
                val start = if (pulse.forward) size.width - depth else 0f
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = if (pulse.forward) listOf(Color.Transparent, edge) else listOf(edge, Color.Transparent),
                        startX = start, endX = start + depth,
                    ),
                    topLeft = Offset(start, 0f), size = Size(depth, size.height),
                )
            })
    }
}
