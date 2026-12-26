package com.valenting.ratinglist.ui.screens.template

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.local.CollectionSummary
import com.valenting.ratinglist.domain.*
import com.valenting.ratinglist.ui.components.RatingListLazyColumn
import com.valenting.ratinglist.ui.components.DuplicateCollectionWarning
import com.valenting.ratinglist.ui.components.duplicateCollectionRows
import com.valenting.ratinglist.ui.theme.RatingListTokens

/** One scrolling comparison of complete active templates; dialog actions remain fixed. */
@Composable
internal fun TemplateChangeSummary(comparison: TemplateComparison, duplicates: List<CollectionSummary>) {
    val colors = RatingListTokens.colors
    Box(Modifier.fillMaxWidth().testTag("templateChangeSummary")) {
        RatingListLazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)
            .testTag(if (duplicates.isEmpty()) "templateChangeList" else "duplicateCollectionList"),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (duplicates.isNotEmpty()) {
                item(key = "summary-duplicate-warning") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { DuplicateCollectionWarning(duplicates) }
                }
                duplicateCollectionRows(duplicates)
            }
            // A destructive consequence must be visible even before scrolling the field comparison.
            if (comparison.cardsEmptied > 0) item(key = "comparison-card-deletion") {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.template_summary_empty_cards, comparison.cardsEmptied), color = colors.duplicate,
                        style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.template_summary_empty_cards_details), color = colors.text,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (comparison.deletedArchivedFields.isNotEmpty()) {
                item(key = "comparison-archived-deletions-heading") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(R.string.template_summary_archived_deletions),
                            color = colors.duplicate, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.fillMaxWidth().testTag("comparison-archived-deletions-heading"))
                        ComparisonDetail(stringResource(R.string.template_summary_delete_loses), colors.text)
                    }
                }
                items(comparison.deletedArchivedFields.size, key = { index ->
                    "comparison-archived-deletion-${comparison.deletedArchivedFields[index].field.id}"
                }) { index ->
                    ArchivedFieldDeletion(comparison.deletedArchivedFields[index])
                }
                item(key = "comparison-archived-deletions-divider") {
                    HorizontalDivider(Modifier.fillMaxWidth().testTag("comparison-archived-deletions-divider"))
                }
            }
            item(key = "comparison-legend") { ComparisonLegend() }
            item(key = "comparison-headings") { ComparisonHeadings("active") }
            comparison.collectionRename?.let { rename ->
                item(key = "comparison-collection-name") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.template_summary_collection_rename), style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(rename.before, color = colors.archive, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).testTag("comparison-collection-before"))
                            Text(rename.after, color = colors.archive, style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f).testTag("comparison-collection-after"))
                        }
                    }
                }
            }
            if (comparison.unattributedReorder) item(key = "comparison-order-note") {
                Text(stringResource(R.string.template_summary_unattributed_order), color = colors.archive,
                    style = MaterialTheme.typography.bodySmall)
            }
            comparisonRows("active", comparison.activeRows)
        }
    }
}

/** Destructive changes outside the active template: no artificial Before/After cell. */
@Composable
private fun ArchivedFieldDeletion(cell: TemplateComparisonField) {
    val color = comparisonColor(TemplateChangeCategory.REMOVED)
    val prefix = "comparison-archived-deletion-${cell.field.id}"
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(stringResource(R.string.template_summary_archived_field,
            cell.field.name, stringResource(cell.field.type.labelResource())),
            style = MaterialTheme.typography.bodySmall.copy(color = color), softWrap = true,
            modifier = Modifier.fillMaxWidth().testTag("$prefix-removed"))
        cell.removal?.let { removal ->
            ComparisonDetail(stringResource(R.string.field_value_count, removal.valueCount), comparisonColor(null),
                Modifier.testTag("$prefix-count"))
        }
    }
}

@Composable
private fun comparisonColor(category: TemplateChangeCategory?): Color = when (category) {
    TemplateChangeCategory.ADDED -> RatingListTokens.colors.addition
    TemplateChangeCategory.REMOVED -> RatingListTokens.colors.duplicate
    TemplateChangeCategory.MODIFIED -> RatingListTokens.colors.archive
    null -> RatingListTokens.colors.text
}

@Composable
private fun ComparisonLegend() {
    val added = stringResource(R.string.template_summary_added)
    val removed = stringResource(R.string.template_summary_removed)
    val modified = stringResource(R.string.template_summary_modified)
    val addedColor = comparisonColor(TemplateChangeCategory.ADDED)
    val removedColor = comparisonColor(TemplateChangeCategory.REMOVED)
    val modifiedColor = comparisonColor(TemplateChangeCategory.MODIFIED)
    Text(buildAnnotatedString {
        withStyle(SpanStyle(color = addedColor)) { append(added) }
        append("  ·  ")
        withStyle(SpanStyle(color = removedColor)) { append(removed) }
        append("  ·  ")
        withStyle(SpanStyle(color = modifiedColor)) { append(modified) }
    }, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ComparisonHeadings(section: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.template_summary_order_before), style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f).testTag("comparison-$section-before-heading"))
        Text(stringResource(R.string.template_summary_order_after), style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f).testTag("comparison-$section-after-heading"))
    }
}

private fun LazyListScope.comparisonRows(section: String, rows: List<TemplateComparisonRow>) {
    // Keep both real orders; split moved IDs into separate old/new rows.
    items(rows.size, key = { index -> "comparison-$section-${rows[index].key}" }) { index ->
        val row = rows[index]
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            ComparisonCell(row.before, section, "before", row.id, Modifier.weight(1f))
            ComparisonCell(row.after, section, "after", row.id, Modifier.weight(1f))
        }
    }
}

@Composable
private fun ComparisonCell(cell: TemplateComparisonField?, section: String, side: String, id: String, modifier: Modifier) {
    val prefix = "comparison-$section-$side-$id"
    if (cell == null) {
        Spacer(modifier.height(1.dp).testTag("$prefix-empty"))
        return
    }
    val color = comparisonColor(cell.category)
    val modifiedColor = comparisonColor(TemplateChangeCategory.MODIFIED)
    val normal = comparisonColor(null)
    val before = side == "before"
    val label = fieldLabel(cell.field)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall.copy(color = color), softWrap = true,
            modifier = Modifier.fillMaxWidth().testTag("$prefix-${cell.category?.name?.lowercase() ?: "unchanged"}"))
        if (cell.category == TemplateChangeCategory.ADDED) {
            ComparisonDetail(stringResource(R.string.template_summary_new_field), color)
        }
        cell.removal?.let { removal ->
            ComparisonDetail(stringResource(if (removal.action == FieldRemoval.ARCHIVE) R.string.action_archive else R.string.action_delete_permanently), color)
            ComparisonDetail(stringResource(R.string.field_value_count, removal.valueCount), normal)
            ComparisonDetail(stringResource(if (removal.action == FieldRemoval.ARCHIVE)
                R.string.template_summary_archive_preserves else R.string.template_summary_delete_loses), normal)
        }
        cell.restoredValueCount?.let { count ->
            ComparisonDetail(stringResource(R.string.action_restore), modifiedColor)
            ComparisonDetail(stringResource(R.string.field_value_count, count), normal)
        }
        cell.renamedCounterpart?.let { counterpart ->
            ComparisonDetail(stringResource(if (before) R.string.template_summary_new_name else R.string.template_summary_previous_name,
                counterpart.name), modifiedColor)
        }
        cell.movedCounterpartPosition?.let { position ->
            ComparisonDetail(if (position == cell.field.position) stringResource(R.string.template_summary_moved)
                else stringResource(if (before) R.string.template_summary_new_position else R.string.template_summary_previous_position, position), modifiedColor)
        }
        for ((role, selected) in cell.roles) {
            ComparisonDetail(stringResource(R.string.template_summary_property,
                stringResource(if (role == TemplateFieldRole.PRIMARY) R.string.primary_field else R.string.preview_secondary_field), yesNo(selected)),
                if (cell.category == TemplateChangeCategory.ADDED || cell.category == TemplateChangeCategory.REMOVED) color else modifiedColor,
                Modifier.testTag("$prefix-role-${role.name}"))
        }
        cell.sortable?.let { sortable ->
            ComparisonDetail(stringResource(R.string.template_summary_sortable, yesNo(sortable)), color,
                Modifier.testTag("$prefix-sortable"))
        }
        cell.ratings?.let { options ->
            ComparisonDetail(stringResource(if (cell.ratingReordered) R.string.template_summary_rating_reordered else R.string.rating_scale), color)
            options.forEach { option ->
                ComparisonDetail(stringResource(R.string.template_summary_rating_label, option.option.position, option.option.label),
                    comparisonColor(option.category), Modifier.testTag("$prefix-rating-${option.option.id}-${option.category?.name?.lowercase() ?: "unchanged"}"))
                option.removedValueCount?.let { count ->
                    ComparisonDetail(stringResource(R.string.template_summary_rating_count, count), normal)
                }
            }
        }
    }
}

@Composable
private fun ComparisonDetail(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall.copy(color = color), modifier = modifier)
}

@Composable
private fun fieldLabel(field: TemplateFieldRef): String = stringResource(R.string.duplicate_field_item,
    field.position, field.name, stringResource(field.type.labelResource()))

@Composable
private fun yesNo(value: Boolean): String = stringResource(if (value) R.string.choice_yes else R.string.choice_no)
