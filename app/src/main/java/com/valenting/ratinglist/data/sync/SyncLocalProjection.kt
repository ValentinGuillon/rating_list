package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.ADDED_SORT
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.SearchCodec
import com.valenting.ratinglist.domain.SortOptions
import com.valenting.ratinglist.domain.TagValues
import com.valenting.ratinglist.domain.defaultSortDescending
import com.valenting.ratinglist.domain.sortDirectionForSelection

/** The candidate has already passed shared-content validation. Reattach only
 * device-local data from the actual current rows, never from a remote backup.
 * This function has no side effects; SQL application remains transactional. */
internal object SyncLocalProjection {
    fun project(target: SyncContent, local: List<CollectionSnapshot>): List<CollectionSnapshot> {
        val prior = local.associateBy { it.collection.id }
        val result = target.collections.map { next ->
            val old = prior[next.collection.id]
            if (old == null) next else {
                val oldValues = old.values.associateBy { it.cardId to it.fieldId }
                val values = next.values.map { row ->
                    val previous = oldValues[row.cardId to row.fieldId]
                    if (row.dateEntryMetadata == null || previous?.dateEntryMetadata == null) row
                    else preserveActivation(previous, row)
                }
                withBrowsing(old, next.copy(values = values))
            }
        }
        check(SyncContent.capture(result) == target) { "Local projection changed shared content" }
        // Validate the effective browse configuration too. The shared validator
        // deliberately strips activation and browsing before validating content.
        com.valenting.ratinglist.data.backup.ProfileBackupValidation.validate(
            com.valenting.ratinglist.data.backup.ProfileBackup(
                com.valenting.ratinglist.data.preferences.AppPreferences(), result.map { s ->
                    s.copy(values = s.values.map { it.copy(dateEntryMetadata = DateEntryMetadataCodec.portable(it.dateEntryMetadata)) })
                }))
        return result
    }

    private fun preserveActivation(old: FieldValueEntity, next: FieldValueEntity): FieldValueEntity {
        val oldDates = PartialDate.decodeList(requireNotNull(old.textValue))
        val oldEntries = DateEntryMetadataCodec.forDates(oldDates, old.dateEntryMetadata)
        val previous = oldEntries.zip(oldDates).associateBy { it.first.id }
        val dates = PartialDate.decodeList(requireNotNull(next.textValue))
        val entries = DateEntryMetadataCodec.forDates(dates, next.dateEntryMetadata)
        val retained = entries.zip(dates).map { (entry, date) ->
            val before = previous[entry.id]
            // Reordering a stable occurrence does not rearm it. New, changed
            // or removed reminder/date data never receives an activation from sync.
            if (before != null && before.second == date && before.first.reminder == entry.reminder)
                entry.copy(activation = before.first.activation) else entry
        }
        return next.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(retained))
    }

    private fun withBrowsing(old: CollectionSnapshot, next: CollectionSnapshot): CollectionSnapshot {
        val c = old.collection
        val primary = next.primaryField()
        val active = next.activeFields()
        val previousSort = old.sortField()
        val added = c.sortFieldId == ADDED_SORT
        val selected = if (c.sortFieldId == null || previousSort.isPrimary) primary
            else active.firstOrNull { it.id == c.sortFieldId && it.sortable } ?: primary
        val target = when {
            added -> ADDED_SORT
            c.sortFieldId == null -> null
            else -> selected.id
        }
        val type = if (added) FieldType.TEXT else FieldType.valueOf(selected.type)
        val sameSort = added || previousSort.id == selected.id
        val direction = when {
            added || sameSort -> c.descending
            c.sortFieldId == null -> type.defaultSortDescending()
            else -> sortDirectionForSelection(FieldType.valueOf(previousSort.type), old.sortDescending(previousSort), type)
        }
        val strategy = c.sortStrategy.takeIf { sameSort && SortOptions.token(type, SortOptions.decode(type, it)) == it } ?: "DEFAULT"
        val choice = c.sortChoiceId?.takeIf { target != null && !added && sameSort && type == FieldType.CHOICE &&
            next.choiceOptions.any { o -> o.id == it && o.fieldId == selected.id } }
        val tagFilter = c.sortTagKeys?.takeIf { target != null && !added && sameSort && type == FieldType.TAGS && TagValues.isCurrentFilterToken(it) }
            ?.let { TagValues.filterToken(TagValues.filterKeys(it).intersect(next.tagVocabulary(selected.id).map(TagValues::key).toSet()),
                TagValues.filterRequiresAll(it)) }
        val search = c.searchCriteria?.let { SearchCodec.encode(next.sanitizedSearch(SearchCodec.decode(it))) }
        return next.copy(collection = next.collection.copy(sortFieldId = target, descending = direction,
            sortStrategy = strategy, sortChoiceId = choice.takeIf { search == null },
            sortTagKeys = tagFilter.takeIf { search == null }, searchCriteria = search))
    }
}

/** A staged editor is based on actual shared rows, not sort/search or activation.
 * Initially conservative: any changed shared row of this collection requires
 * review. Other collections can still change. Never guess at a stale draft. */
internal class SyncDraftChanged : IllegalStateException("Shared collection changed while editing")
internal fun requireCurrentSyncDraft(expected: CollectionSnapshot, current: CollectionSnapshot?) {
    if (current == null || SyncContent.capture(listOf(expected)) != SyncContent.capture(listOf(current)))
        throw SyncDraftChanged()
}
