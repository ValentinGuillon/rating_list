package com.valenting.ratinglist.ui.screens.collection

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.data.local.ChoiceOptionEntity
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.PartialPeriod
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.card.ImagePreview
import com.valenting.ratinglist.ui.screens.card.cardValueDisplay
import com.valenting.ratinglist.ui.screens.card.durationRangeLabel
import com.valenting.ratinglist.ui.screens.card.periodLabel
import com.valenting.ratinglist.ui.theme.RatingListTokens
import java.time.LocalDateTime

/** All preview roles show every stored entry in saved order. The browser's shared
 * clock keeps Present durations consistent with sorting and search. */
@Composable
internal fun previewValue(field: FieldEntity, raw: String, choices: List<ChoiceOptionEntity>,
    now: LocalDateTime): String {
    if (raw.isBlank()) return ""
    val type = FieldType.valueOf(field.type)
    if (type != FieldType.PERIOD && type != FieldType.PERIODS)
        return cardValueDisplay(field, raw, choices, multiline = true)

    val periods = remember(raw) { PartialPeriod.decodeList(raw) }
    val durations = remember(periods, now) { periods.map { it.durationAt(now) } }
    val locale = LocalResources.current.configuration.locales[0]
    val use24HourClock = LocalUse24HourClock.current
    val dayLabel = stringResource(R.string.date_component_day)
    val presentLabel = stringResource(R.string.period_present)
    val labels = mutableListOf<String>()
    periods.forEachIndexed { index, period ->
        val endpoints = periodLabel(period, locale, use24HourClock, dayLabel, presentLabel)
        labels += "$endpoints (${durationRangeLabel(durations[index])})"
    }
    return labels.joinToString("\n")
}

/** A short Secondary stays beside the Primary; longer values wrap their content
 * in a right-aligned badge below the main text, bounded by the card width.
 * Measure with the current typography/density/font scale, not character counts.
 * The inline width budget is a layout decision only, never a truncation limit. */
@Composable
internal fun CardPreviewContent(cardId: String, primary: String, secondary: String, sorting: String,
    secondaryIsNotepad: Boolean, muted: Boolean, primaryImages: List<String> = emptyList(),
    secondaryImages: List<String> = emptyList(), sortImages: List<String> = emptyList(),
    onImageClick: (() -> Unit)? = null) {
    val titleStyle = MaterialTheme.typography.titleMedium
    val bodyStyle = MaterialTheme.typography.bodySmall
    val secondaryStyle = if (secondaryIsNotepad) bodyStyle else titleStyle
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val badgeBudget = maxWidth * 0.4f
        val textBudget = with(density) { badgeBudget.roundToPx() - 2 * 10.dp.roundToPx() }
        val inline = secondaryImages.isEmpty() && secondary.isNotBlank() && '\n' !in secondary && '\r' !in secondary && textBudget > 0 &&
            measurer.measure(AnnotatedString(secondary), style = secondaryStyle, maxLines = 1,
                overflow = TextOverflow.Clip, constraints = Constraints(maxWidth = textBudget)).let {
                !it.hasVisualOverflow && it.lineCount == 1 && it.getLineEnd(0) == secondary.length
            }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    if (primaryImages.isNotEmpty()) ImagePreview(primaryImages, Modifier.testTag("primaryPreview-$cardId"), onClick = onImageClick)
                    else PreviewText(primary, Modifier.fillMaxWidth().testTag("primaryPreview-$cardId"), titleStyle)
                    if (sortImages.isNotEmpty()) ImagePreview(sortImages, Modifier.testTag("sortPreview-$cardId"), onClick = onImageClick)
                    else if (sorting.isNotBlank()) PreviewText(sorting,
                        Modifier.fillMaxWidth().testTag("sortPreview-$cardId"), bodyStyle)
                }
                if (inline) SecondaryBadge(cardId, secondary, secondaryStyle, secondaryIsNotepad, muted,
                    Modifier.widthIn(max = badgeBudget))
            }
            if (secondaryImages.isNotEmpty()) ImagePreview(secondaryImages, Modifier.align(Alignment.End).testTag("secondaryPreview-$cardId"), onClick = onImageClick)
            else if (secondary.isNotBlank() && !inline)
                SecondaryBadge(cardId, secondary, secondaryStyle, secondaryIsNotepad, muted, Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun SecondaryBadge(cardId: String, value: String, style: TextStyle, isNotepad: Boolean,
    muted: Boolean, modifier: Modifier) {
    val colors = RatingListTokens.colors
    Surface(modifier = modifier.testTag("secondaryBadge-$cardId"),
        color = if (muted) colors.standardButton else colors.primary,
        contentColor = if (muted) colors.muted else colors.onPrimary, shape = MaterialTheme.shapes.small) {
        PreviewText(value, Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(if (isNotepad) "secondaryNotePreview-$cardId" else "secondaryPreview-$cardId"),
            style.copy(textAlign = TextAlign.Left))
    }
}

/** All preview text wraps without an arbitrary line or character limit. */
@Composable
private fun PreviewText(value: String, modifier: Modifier, style: TextStyle) {
    Text(AnnotatedString(value), modifier = modifier, style = style,
        softWrap = true, maxLines = Int.MAX_VALUE, overflow = TextOverflow.Clip)
}
