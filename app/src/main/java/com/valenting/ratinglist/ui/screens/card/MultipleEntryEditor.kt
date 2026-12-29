package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.MultipleEntryDraft
import com.valenting.ratinglist.ui.components.EntryRowMeasurements
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListSquareButton

/** All ordered multi-entry fields share the compact row and trailing Add action.
 * Number inputs are inline; Date, Period and Duration use staged dialogs. */
@Composable
internal fun MultipleEntryListEditor(fieldId: String, rows: List<String>, type: FieldType,
    enabled: Boolean, onStructureChange: (List<String>) -> Unit, onAdd: () -> Unit,
    onRemove: (Int) -> Unit, addEnabled: Boolean = enabled, addModifier: Modifier = Modifier,
    onReorderScroll: (Int) -> Unit = {},
    onMove: (Int, Int) -> Unit = { _, _ -> },
    content: @Composable (Int, String, Modifier) -> Unit) {
    val measurements = remember(fieldId) { EntryRowMeasurements<Int>() }
    val spacingPx = with(LocalDensity.current) { 6.dp.roundToPx() }
    fun move(index: Int, direction: Int) {
        val movement = measurements.movementAcross(index + direction, direction, spacingPx)
        onMove(index, direction)
        onStructureChange(MultipleEntryDraft.move(rows, index, direction))
        movement?.let(onReorderScroll)
    }
    val add = stringResource(when (type) {
        FieldType.NUMBER -> R.string.entry_add_number
        FieldType.DATE, FieldType.DATES -> R.string.action_add_date
        FieldType.PERIOD, FieldType.PERIODS -> R.string.action_add_period
        FieldType.DURATION -> R.string.action_add_duration
        else -> error("Expected Number, Date, Period or Duration")
    })
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEachIndexed { index, entry ->
            // Equal values may occur more than once: position identifies the row.
            Row(Modifier.fillMaxWidth().then(measurements.modifier(index)).testTag("entry-$fieldId-$index"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                content(index, entry, Modifier.weight(1f))
                EntryAction(R.drawable.ic_sort_up, stringResource(R.string.entry_move_up), "entryUp-$fieldId-$index", enabled && index > 0) {
                    move(index, -1)
                }
                EntryAction(R.drawable.ic_sort_down, stringResource(R.string.entry_move_down), "entryDown-$fieldId-$index", enabled && index < rows.lastIndex) {
                    move(index, 1)
                }
                EntryAction(R.drawable.ic_close, stringResource(R.string.entry_remove), "entryRemove-$fieldId-$index", enabled) {
                    onRemove(index)
                }
            }
        }
        RatingListButton(add, onAdd, addModifier.fillMaxWidth().testTag("entryAdd-$fieldId"), enabled = addEnabled)
    }
}

@Composable
private fun EntryAction(@DrawableRes icon: Int, description: String, tag: String, enabled: Boolean, action: () -> Unit) {
    RatingListSquareButton(action, Modifier.testTag(tag).semantics { contentDescription = description }, enabled) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}
