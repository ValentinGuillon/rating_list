package com.valenting.ratinglist.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.ui.theme.RatingListTokens

@Composable
internal fun DuplicateCollectionNotice(matches: List<CollectionSummary>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DuplicateCollectionWarning(matches)
        RatingListLazyColumn(Modifier.heightIn(max = 200.dp).testTag("duplicateCollectionList"),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            duplicateCollectionRows(matches)
        }
    }
}

@Composable
internal fun DuplicateCollectionWarning(matches: List<CollectionSummary>) {
    val warning = RatingListTokens.colors.duplicateWarning
    Text(stringResource(R.string.duplicate_collection_confirmation), color = warning)
    if (matches.any { it.archived }) Text(stringResource(R.string.collection_name_archived_duplicate), color = warning)
}

/** Reused by the template summary, which scrolls warnings and changes together. */
internal fun LazyListScope.duplicateCollectionRows(matches: List<CollectionSummary>) {
    itemsIndexed(matches, key = { _, item -> item.id }) { index, item ->
        Column(Modifier.fillMaxWidth().testTag("duplicateCollection-${item.id}")) {
            Text("${index + 1}. ${item.name}", style = MaterialTheme.typography.titleSmall)
            val count = pluralStringResource(R.plurals.card_count, item.cardCount, item.cardCount)
            Text(if (item.archived) stringResource(R.string.duplicate_archived_count, count) else count,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
