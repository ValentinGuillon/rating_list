package com.valenting.ratinglist.ui.screens.backup

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.dp
import com.valenting.ratinglist.R
import com.valenting.ratinglist.data.sync.SyncResolutionReview
import com.valenting.ratinglist.data.sync.SyncResolutionRequest
import com.valenting.ratinglist.data.sync.SyncReviewDisplay
import com.valenting.ratinglist.data.sync.SyncReviewStructure
import com.valenting.ratinglist.data.local.CardEntity
import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.sync.SyncConflict
import com.valenting.ratinglist.data.sync.SyncTarget
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.AddedTimestamp
import com.valenting.ratinglist.ui.localization.LocalUse24HourClock
import com.valenting.ratinglist.ui.screens.template.labelResource
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.ui.components.RatingListDialogButton
import com.valenting.ratinglist.ui.components.RatingListButton
import com.valenting.ratinglist.ui.components.RatingListCard
import com.valenting.ratinglist.ui.components.scrollDirectionHints
import com.valenting.ratinglist.ui.screens.card.cardValueDisplay
import com.valenting.ratinglist.ui.screens.card.ImageGallery
import com.valenting.ratinglist.ui.screens.card.StoredImage
import com.valenting.ratinglist.ui.theme.RatingListTokens

@Composable
private fun reviewText(value: SyncReviewDisplay): String {
    value.orderedLabels?.let { labels ->
        val order = labels.mapIndexed { i, label -> "${i + 1}. $label" }.joinToString("\n")
        return value.field?.let { "${structuralFieldLabel(it)}\n$order" } ?: order
    }
    value.templateLayout?.let { layout ->
        val lines = mutableListOf<String>()
        for (field in layout.fields) {
            val type = stringResource(FieldType.valueOf(field.type).labelResource())
            val roles = listOfNotNull(
                if (field.isPrimary) stringResource(R.string.primary_field) else null,
                if (layout.secondaryId == field.id) stringResource(R.string.preview_secondary_field) else null)
            val role = if (roles.isEmpty()) "" else " - ${roles.joinToString(" / ")}"
            lines += "${structuralFieldLabel(field)} ($type)$role"
        }
        if (layout.secondaryId == null) lines += stringResource(R.string.sync_resolution_no_secondary)
        return lines.joinToString("\n")
    }
    val raw = value.raw ?: return stringResource(R.string.sync_resolution_empty)
    val field = value.field ?: return raw
    if (field.type != FieldType.DATE.name) return cardValueDisplay(field, raw, value.options, multiline = true)
    val tokens = raw.split(',')
    // Shared Date(s) displays carry the exact aligned portable sidecar.
    // Show configured state, not the current device's activation or next alarm.
    return tokens.mapIndexed { index, token ->
        val date = cardValueDisplay(field, token, value.options, multiline = true)
        val reminder = value.dateEntries[index].reminder
        val label = if (tokens.size > 1) "${stringResource(R.string.sync_resolution_date_entry, index + 1)}: $date" else date
        if (reminder == null) "$label\n${stringResource(R.string.reminder_unset_status)}"
        else {
            val state = stringResource(if (reminder.enabled) R.string.reminder_enabled else R.string.reminder_disabled)
            val repeat = stringResource(if (reminder.repeat) R.string.reminder_repeat else R.string.reminder_once)
            val pattern = cardValueDisplay(field, reminder.pattern.encode(), value.options, multiline = true)
            val offset = if (reminder.offsetSeconds == 0L) stringResource(R.string.reminder_at_time)
                else stringResource(R.string.sync_resolution_offset_seconds, reminder.offsetSeconds)
            val onceAt = reminder.onceAt?.let { time ->
                val displayed = cardValueDisplay(field, PartialDate.now(time).encode(), value.options, multiline = true)
                stringResource(R.string.sync_resolution_once_at, displayed)
            }
            val mismatch = if (!reminder.matchesDate(PartialDate.decode(token))) stringResource(R.string.reminder_invalid_date) else null
            listOfNotNull(label, "${stringResource(R.string.reminder_configure)}: $state - $repeat",
                stringResource(R.string.sync_resolution_pattern, pattern), offset, onceAt, mismatch).joinToString("\n")
        }
    }.joinToString("\n\n")
}

private data class ConflictImagePreview(val title: String, val hashes: List<String>, val index: Int)

/** Each original is viewable, including zoom and supported animation in the
 * existing gallery. Thumbnails are outside the alternative's radio row so
 * inspecting an image never implicitly chooses that alternative. */
@Composable
private fun ReviewImages(value: SyncReviewDisplay, working: Boolean, tagPrefix: String, onOpen: (ConflictImagePreview) -> Unit) {
    val hashes = value.imageHashes
    if (hashes.isEmpty()) return
    val title = value.field?.name ?: stringResource(R.string.entry_image)
    LazyRow(Modifier.fillMaxWidth().height(126.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(hashes, key = { _, hash -> hash }) { index, hash ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RatingListCard(Modifier.size(96.dp).testTag("$tagPrefix-image-$index"), onClick = if (working) null else {
                    { onOpen(ConflictImagePreview(title, hashes, index)) }
                }) {
                    StoredImage(hash, Modifier.fillMaxSize(), maximum = 512,
                        description = stringResource(R.string.image_position, index + 1, hashes.size),
                        downloadEnabled = !working, onClick = if (working) null else ({ onOpen(ConflictImagePreview(title, hashes, index)) }))
                }
                Text(stringResource(R.string.image_position, index + 1, hashes.size), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun structureSummary(structure: SyncReviewStructure): String {
    val snapshot = structure.snapshot
    if (structure.cardOnly) return stringResource(R.string.sync_resolution_card_contents)
    structure.dependencyFieldId?.let { id ->
        val field = snapshot.fields.single { it.id == id }
        val option = snapshot.choiceOptions.singleOrNull { it.id == structure.dependencyOptionId }
        val affected = pluralStringResource(R.plurals.card_count, snapshot.cards.size, snapshot.cards.size)
        return if (option == null) "${structuralFieldLabel(field)}\n$affected"
        else "${structuralFieldLabel(field)}\n${stringResource(R.string.sync_resolution_option_label, option.label, option.position + 1)}\n$affected"
    }
    val count = pluralStringResource(R.plurals.card_count, snapshot.cards.size, snapshot.cards.size)
    val name = if (snapshot.collection.archived) stringResource(R.string.sync_resolution_archived_collection, snapshot.collection.name)
        else snapshot.collection.name
    return "$name\n$count"
}

@Composable
private fun structuralFieldLabel(field: FieldEntity): String = stringResource(
    if (field.archived) R.string.sync_resolution_archived_field else R.string.sync_resolution_field,
    field.name, field.position + 1)

@Composable
private fun ReviewCardContents(structure: SyncReviewStructure, card: CardEntity, working: Boolean, tagPrefix: String,
    onOpen: (ConflictImagePreview) -> Unit) {
    val added = card.addedAt?.let { AddedTimestamp.display(it, LocalResources.current.configuration.locales[0],
        LocalUse24HourClock.current, stringResource(R.string.date_component_day)) } ?: stringResource(R.string.sync_resolution_empty)
    Text("${stringResource(R.string.sort_added)}: $added", style = MaterialTheme.typography.bodySmall)
    structure.cardValues(card.id).forEachIndexed { index, value ->
        val field = requireNotNull(value.field)
        Text(structuralFieldLabel(field), style = MaterialTheme.typography.titleSmall)
        Text(reviewText(value), style = MaterialTheme.typography.bodySmall)
        ReviewImages(value, working, "$tagPrefix-$index", onOpen)
    }
}

/** Full retained collection inspection, including archived fields and
 * Choice scales. Lazy card rows avoid composing a whole large library in
 * the main confirmation dialog. Viewing is independent of selection. */
@Composable
private fun ReviewCollectionContents(structure: SyncReviewStructure, working: Boolean, onDismiss: () -> Unit,
    onOpen: (ConflictImagePreview) -> Unit) {
    val snapshot = structure.snapshot
    val fields = remember(structure) { snapshot.fields.filter { structure.dependencyFieldId == null || it.id == structure.dependencyFieldId }
        .sortedWith(compareBy({ it.archived }, { it.position }, { it.id })) }
    val cards = remember(structure) { snapshot.cards.sortedWith(compareByDescending<CardEntity> { it.addedAt }.thenBy { it.id }) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(if (structure.dependencyFieldId == null) R.string.sync_resolution_collection_contents
            else R.string.sync_resolution_dependency_contents)) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp).testTag("syncStructureContents"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(structureSummary(structure), style = MaterialTheme.typography.titleSmall)
                    if (structure.dependencyFieldId != null) Text(stringResource(R.string.sync_resolution_dependency_context))
                    Text(stringResource(R.string.sync_resolution_template), style = MaterialTheme.typography.titleSmall)
                }
                itemsIndexed(fields, key = { _, field -> "field-${field.id}" }) { _, field ->
                    Column {
                        Text(structuralFieldLabel(field), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(FieldType.valueOf(field.type).labelResource()))
                        if (field.isPrimary) Text(stringResource(R.string.primary_field))
                        if (snapshot.collection.secondaryFieldId == field.id) Text(stringResource(R.string.preview_secondary_field))
                        Text("${stringResource(R.string.field_sortable)}: ${stringResource(if (field.sortable) R.string.choice_yes else R.string.choice_no)}")
                        val options = snapshot.choiceOptions.filter { it.fieldId == field.id }.sortedBy { it.position }
                        if (options.isNotEmpty()) Text(options.joinToString("\n") { it.label })
                    }
                }
                itemsIndexed(cards, key = { _, card -> "card-${card.id}" }) { index, card ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Text(stringResource(R.string.sync_resolution_card_position, index + 1), style = MaterialTheme.typography.titleSmall)
                        ReviewCardContents(structure, card, working, "syncStructure-$index", onOpen)
                    }
                }
            }
        }, confirmButton = { RatingListDialogButton(onDismiss) { Text(stringResource(R.string.action_close)) } })
}

@Composable
private fun ReviewStructureContents(value: SyncReviewDisplay, working: Boolean, tagPrefix: String,
    onInspect: (SyncReviewStructure) -> Unit, onOpen: (ConflictImagePreview) -> Unit) {
    val structure = value.structure ?: return
    if (structure.cardOnly) {
        ReviewCardContents(structure, structure.snapshot.cards.single(), working, tagPrefix, onOpen)
    } else RatingListButton(stringResource(if (structure.dependencyFieldId == null) R.string.sync_resolution_inspect_collection
        else R.string.sync_resolution_inspect_dependency), { onInspect(structure) },
        Modifier.fillMaxWidth().testTag("$tagPrefix-inspect"), enabled = !working)
}

@Composable
private fun structuralChoiceText(target: SyncTarget, value: SyncReviewDisplay): String {
    if (value.structure == null) return stringResource(when (target) {
        SyncTarget.CARD -> R.string.sync_resolution_delete_card
        SyncTarget.FIELD -> R.string.sync_resolution_delete_field
        SyncTarget.OPTION -> R.string.sync_resolution_delete_option
        else -> R.string.sync_resolution_delete_collection
    })
    val label = stringResource(when (target) {
        SyncTarget.CARD -> R.string.sync_resolution_keep_card
        SyncTarget.FIELD -> R.string.sync_resolution_keep_field
        SyncTarget.OPTION -> R.string.sync_resolution_keep_option
        else -> R.string.sync_resolution_keep_collection
    })
    return if (target == SyncTarget.CARD) label else "$label\n${structureSummary(value.structure)}"
}

/** No default alternative, no branch selector. Every supported conflict must
 * be reviewed explicitly. The repository derives and validates the complete
 * merged profile, retaining all unrelated compatible edits. */
@Composable
internal fun SyncConflictReviewDialog(review: SyncResolutionReview, working: Boolean, error: Int?,
    onDismiss: () -> Unit, onConfirm: (SyncResolutionRequest) -> Unit,
    onCompleteReview: (() -> Unit)? = null) {
    var selections by remember(review) { mutableStateOf<Map<SyncConflict, Int>>(emptyMap()) }
    var inspected by remember(review) { mutableStateOf<Set<Pair<SyncConflict, Int>>>(emptySet()) }
    val complete = review.items.all { item -> item.conflict in selections && (!item.completeCollection ||
        item.alternatives.all { option -> option.display.structure == null || (item.conflict to option.inputIndex) in inspected }) }
    var imagePreview by remember(review) { mutableStateOf<ConflictImagePreview?>(null) }
    var structurePreview by remember(review) { mutableStateOf<SyncReviewStructure?>(null) }
    val colors = RatingListTokens.colors
    AlertDialog(onDismissRequest = { if (!working) onDismiss() },
        title = { Text(stringResource(R.string.sync_review_conflicts)) },
        text = {
            val scroll = rememberScrollState()
            Column(Modifier.scrollDirectionHints(scroll).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (review.general) R.string.sync_resolution_general_description else R.string.sync_resolution_description))
                if (!review.general && onCompleteReview != null && error == R.string.sync_resolution_invalid) {
                    RatingListButton(stringResource(R.string.sync_resolution_complete_review), onCompleteReview,
                        Modifier.fillMaxWidth(), enabled = !working)
                }
                review.items.forEachIndexed { itemIndex, item ->
                    HorizontalDivider()
                    if (item.collectionName.isNotEmpty()) Text(item.collectionName, style = MaterialTheme.typography.titleSmall)
                    item.cardContext.forEach { value ->
                        Text("${value.field?.name.orEmpty()}: ${reviewText(value)}", style = MaterialTheme.typography.bodySmall)
                    }
                    val field = item.before.field
                    val structural = item.before.structure != null
                    Text(if (item.completeCollection) stringResource(R.string.sync_resolution_complete_collection)
                        else if (item.before.orderedLabels != null) {
                        if (item.conflict.target == SyncTarget.ORDER) stringResource(R.string.sync_resolution_collection_order)
                        else stringResource(R.string.sync_resolution_choice_order, field?.let { structuralFieldLabel(it) }.orEmpty())
                    } else if (item.before.templateLayout != null) stringResource(R.string.sync_resolution_layout_conflict)
                        else if (structural) stringResource(when (item.conflict.target) {
                            SyncTarget.CARD -> R.string.sync_resolution_card_deleted_edited
                            SyncTarget.FIELD -> R.string.sync_resolution_field_deleted_edited
                            SyncTarget.OPTION -> R.string.sync_resolution_option_deleted_edited
                            else -> R.string.sync_resolution_collection_deleted_edited
                        })
                        else if (field == null) stringResource(R.string.sync_resolution_collection_name)
                        else stringResource(R.string.sync_resolution_field, field.name, field.position + 1),
                        style = MaterialTheme.typography.titleSmall)
                    if (item.completeCollection) Text(stringResource(R.string.sync_resolution_complete_warning),
                        color = colors.duplicateWarning, style = MaterialTheme.typography.bodySmall)
                    if (item.before.orderedLabels != null) Text(stringResource(if (review.general) R.string.sync_resolution_general_order else R.string.sync_resolution_order_description),
                        style = MaterialTheme.typography.bodySmall)
                    if (item.before.templateLayout != null) Text(stringResource(R.string.sync_resolution_layout_description),
                        style = MaterialTheme.typography.bodySmall)
                    if (item.conflict.target == SyncTarget.DATE_ENTRY) {
                        Text(item.originalEntryPosition?.let { stringResource(R.string.sync_resolution_date_position, it) }
                            ?: stringResource(R.string.sync_resolution_new_date), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(if (!item.baseKnown) stringResource(R.string.sync_resolution_unknown_base) else stringResource(R.string.sync_resolution_before,
                        item.before.structure?.let { structureSummary(it) } ?: reviewText(item.before)),
                        style = MaterialTheme.typography.bodySmall)
                    ReviewImages(item.before, working, "syncReview-$itemIndex-before") { imagePreview = it }
                    ReviewStructureContents(item.before, working, "syncReview-$itemIndex-before", { structurePreview = it }) { imagePreview = it }
                    Column(Modifier.selectableGroup()) {
                        item.alternatives.forEach { option ->
                            val selected = selections[item.conflict] == option.inputIndex
                            Column {
                                Row(Modifier.fillMaxWidth().selectable(selected, enabled = !working, role = Role.RadioButton,
                                    onClick = { selections = selections + (item.conflict to option.inputIndex) })
                                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = selected, onClick = null, enabled = !working,
                                        colors = RadioButtonDefaults.colors(selectedColor = colors.dialogAction))
                                    Text(if (item.completeCollection) {
                                        val contents = option.display.structure
                                        val label = stringResource(if (contents == null) R.string.sync_resolution_delete_collection
                                            else if (option.combined) R.string.sync_resolution_combined_version else R.string.sync_resolution_saved_version)
                                        val numbered = "${option.inputIndex + 1}. $label"
                                        if (contents == null) numbered else "$numbered\n${structureSummary(contents)}"
                                    } else if (structural) structuralChoiceText(item.conflict.target, option.display) else reviewText(option.display),
                                        Modifier.weight(1f).padding(vertical = 8.dp))
                                }
                                ReviewImages(option.display, working, "syncReview-$itemIndex-${option.inputIndex}") { imagePreview = it }
                                ReviewStructureContents(option.display, working, "syncReview-$itemIndex-${option.inputIndex}",
                                    {
                                        if (item.completeCollection) inspected = inspected + (item.conflict to option.inputIndex)
                                        structurePreview = it
                                    }) { imagePreview = it }
                            }
                        }
                    }
                }
                if (review.general && !complete) Text(stringResource(R.string.sync_resolution_inspect_versions),
                    style = MaterialTheme.typography.bodySmall)
                error?.let { Text(stringResource(it), color = colors.duplicateWarning) }
            }
        },
        confirmButton = { RatingListDialogButton({ onConfirm(SyncResolutionRequest(review, selections.toMap())) },
            enabled = complete && !working) { Text(stringResource(R.string.action_confirm)) } },
        dismissButton = { RatingListDialogButton(onDismiss, enabled = !working) { Text(stringResource(R.string.reminder_later)) } })
    structurePreview?.let { preview ->
        ReviewCollectionContents(preview, working, { structurePreview = null }) { imagePreview = it }
    }
    imagePreview?.let { preview ->
        ImageGallery(preview.title, preview.hashes, preview.index, onClose = { imagePreview = null })
    }
}
