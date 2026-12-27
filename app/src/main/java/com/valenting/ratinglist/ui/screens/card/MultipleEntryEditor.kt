package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.layout.*
import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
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
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListSquareButton

/** Shared row controls for ordered, repeatable values. Position, not content, identifies an entry.
 * Two lines per entry leave enough width for the actual editor on narrow devices. */
@Composable
internal fun MultipleEntryEditor(fieldId: String, rows: List<String>, type: FieldType,
    enabled: Boolean, onStructureChange: (List<String>) -> Unit, onAdd: (Int) -> Unit, onRemove: (Int) -> Unit,
    content: @Composable (Int, String, Modifier) -> Unit) {
    val add = stringResource(when (type) {
        FieldType.NUMBER -> R.string.entry_add_number
        FieldType.DATE, FieldType.DATES -> R.string.action_add_date
        FieldType.DURATION -> R.string.action_add_duration
        else -> R.string.action_add_period
    })
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rows.forEachIndexed { index, entry ->
            Column(Modifier.fillMaxWidth().testTag("entry-$fieldId-$index"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    content(index, entry, Modifier.weight(1f))
                    EntryAction(R.drawable.ic_sort_up, stringResource(R.string.entry_move_up), "entryUp-$fieldId-$index", enabled && index > 0) {
                        onStructureChange(MultipleEntryDraft.move(rows, index, -1))
                    }
                    EntryAction(R.drawable.ic_sort_down, stringResource(R.string.entry_move_down), "entryDown-$fieldId-$index", enabled && index < rows.lastIndex) {
                        onStructureChange(MultipleEntryDraft.move(rows, index, 1))
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    RatingListButton(add, { onAdd(index) },
                        Modifier.weight(1f).testTag("entryAdd-$fieldId-$index"), enabled = enabled && entry.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp))
                    EntryAction(R.drawable.ic_close, stringResource(R.string.entry_remove), "entryRemove-$fieldId-$index",
                        enabled && (rows.size > 1 || entry.isNotBlank())) { onRemove(index) }
                }
            }
        }
    }
}

@Composable
private fun EntryAction(@DrawableRes icon: Int, description: String, tag: String, enabled: Boolean, action: () -> Unit) {
    RatingListSquareButton(action, Modifier.testTag(tag).semantics { contentDescription = description }, enabled) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
    }
}
