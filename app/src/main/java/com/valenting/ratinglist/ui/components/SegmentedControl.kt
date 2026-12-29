package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** Two equal halves, with only the outer corners rounded. Intrinsic height keeps
 * both segments aligned even when localized labels wrap at larger font sizes. */
@Composable
fun SegmentedControl(first: String, second: String, secondSelected: Boolean,
    onSelect: (Boolean) -> Unit, modifier: Modifier = Modifier,
    secondEnabled: Boolean = true, firstModifier: Modifier = Modifier, secondModifier: Modifier = Modifier) {
    val colors = RatingListTokens.colors
    val shape = MaterialTheme.shapes.medium
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(shape).border(1.dp, colors.border, shape)
        .selectableGroup()) {
        @Composable fun RowScope.Segment(label: String, isSecond: Boolean, enabled: Boolean, extra: Modifier) {
            val selected = secondSelected == isSecond
            Box(Modifier.weight(1f).fillMaxHeight().defaultMinSize(minHeight = 48.dp)
                .background(if (selected) colors.primary else colors.standardButton)
                .then(extra).selectable(selected, enabled = enabled, role = Role.Tab, onClick = { onSelect(isSecond) })
                .padding(horizontal = 6.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                Text(label, color = (if (selected) colors.onPrimary else colors.text).let { if (enabled) it else it.copy(alpha = 0.38f) },
                    style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
        Segment(first, false, true, firstModifier)
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.border))
        Segment(second, true, secondEnabled, secondModifier)
    }
}
