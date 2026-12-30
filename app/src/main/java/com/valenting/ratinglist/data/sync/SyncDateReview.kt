package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.FieldValueEntity
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.PartialDate

/** Shared, aligned Date(s) occurrence. Activation is not shared content. */
internal data class SyncDateOccurrence(val token: String, val metadata: DateEntryMetadata)

internal fun syncDateOccurrences(value: FieldValueEntity?): List<SyncDateOccurrence> {
    if (value == null) return emptyList()
    val tokens = requireNotNull(value.textValue).split(',')
    val metadata = DateEntryMetadataCodec.decode(requireNotNull(value.dateEntryMetadata))
    require(tokens.size == metadata.size && metadata.none { it.activation != null })
    return tokens.zip(metadata, ::SyncDateOccurrence)
}

/** Derive exactly the alternatives shown by review and used by the merger.
 * When only one component conflicts, preserve the other compatible change.
 * When both conflict, show complete changed date/configuration pairs, never
 * independently mix a date with a reminder from an incompatible branch.
 * A newly incompatible combination can be resolved by explicitly choosing
 * one of its original pairs. Ordering/delete-edit cases are not covered here. */
internal fun dateResolutionAlternatives(kind: SyncConflictKind, base: SyncDateOccurrence?,
    tips: List<SyncDateOccurrence?>): List<Pair<Int, SyncDateOccurrence>>? {
    if (tips.filter { it != base }.distinct().size < 2) return null
    val present = tips.filterNotNull()
    if (base == null) {
        if (kind != SyncConflictKind.CONCURRENT_CHANGE) return null
        return tips.mapIndexedNotNull { index, value -> value?.let { index to it } }
            .distinctBy { it.second }.takeIf { it.size >= 2 }
    }
    if (present.size != tips.size) return null
    val tokens = present.map { it.token }.filter { it != base.token }.distinct()
    val reminders = present.map { it.metadata.reminder }.filter { it != base.metadata.reminder }.distinct()
    val tokenConflict = tokens.size > 1
    val reminderConflict = reminders.size > 1
    fun combined(token: String, reminder: com.valenting.ratinglist.domain.DateReminder?) =
        SyncDateOccurrence(token, base.metadata.copy(reminder = reminder))
    // singleOrNull cannot distinguish a unique explicit removal from no edit.
    val agreedReminder = if (reminders.size == 1) reminders.single() else base.metadata.reminder
    fun incompatible(value: SyncDateOccurrence): Boolean = value !in present &&
        value.metadata.reminder?.let { !it.matchesDate(PartialDate.decode(value.token)) } == true
    val alternatives = when (kind) {
        SyncConflictKind.INVALID_COMBINATION -> {
            if (tokenConflict || reminderConflict || !incompatible(combined(tokens.singleOrNull() ?: base.token, agreedReminder))) return null
            present.mapIndexedNotNull { index, value -> if (value == base) null else index to value }
        }
        SyncConflictKind.CONCURRENT_CHANGE -> {
            if (!tokenConflict && !reminderConflict) return null
            present.mapIndexedNotNull { index, value ->
                when {
                    tokenConflict && reminderConflict -> if (value == base) null else index to value
                    tokenConflict -> if (value.token == base.token) null else index to combined(value.token, agreedReminder)
                    else -> if (value.metadata.reminder == base.metadata.reminder) null else
                        index to combined(tokens.singleOrNull() ?: base.token, value.metadata.reminder)
                }
            }
        }
        else -> return null
    }
    // Never hide a competing choice because mixing its configuration with a
    // compatible edit would be unsafe. Leave that whole review blocked.
    if (alternatives.any { incompatible(it.second) }) return null
    return alternatives.distinctBy { it.second }.takeIf { it.size >= 2 }
}
