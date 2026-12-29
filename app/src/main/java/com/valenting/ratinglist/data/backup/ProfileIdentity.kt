package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.domain.AddedTimestamp
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import java.security.MessageDigest
import java.util.UUID

/** Revision alone is not an identity: two devices can edit the same restored revision. */
data class ProfileHead(val profileId: String, val revision: Long, val stateId: String, val parentStateId: String?) {
    init {
        requireUuid(profileId); requireUuid(stateId); parentStateId?.let(::requireUuid)
        require(revision >= 0 && revision < Long.MAX_VALUE)
        require(parentStateId != stateId)
        require((revision == 0L) == (parentStateId == null))
    }
    fun next(): ProfileHead = copy(revision = Math.addExact(revision, 1L), stateId = UUID.randomUUID().toString(), parentStateId = stateId)
    companion object {
        fun fresh() = ProfileHead(UUID.randomUUID().toString(), 0, UUID.randomUUID().toString(), null)
    }
}

/** Each successful export has its own identity, even when the data has not changed. */
data class ProfileBackupMetadata(val head: ProfileHead, val backupId: String, val previousBackupId: String?,
    val exportedAt: Long, val contentHash: String) {
    init {
        requireUuid(backupId); previousBackupId?.let(::requireUuid)
        require(backupId != previousBackupId)
        require(contentHash.matches(Regex("[0-9a-f]{64}")))
    }
}

private fun requireUuid(value: String) { require(UUID.fromString(value).toString() == value) { "Invalid profile identity" } }

/** A stable fingerprint of actual portable collection data. Browsing settings,
 * app preferences and device-only reminder activation are deliberately excluded.
 * Rows are sorted by ID, but the explicit order/position columns and ordered
 * multi-entry payloads are included. Length-prefixed UTF-8 avoids delimiter
 * collisions and dependence on JSON object ordering. This is not a signature. */
object ProfileContent {
    fun fingerprint(collections: List<CollectionSnapshot>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fun part(value: Any?) {
            val bytes = value?.toString()?.toByteArray(Charsets.UTF_8)
            val n = bytes?.size ?: -1
            for (shift in 24 downTo 0 step 8) digest.update((n ushr shift).toByte())
            if (bytes != null) digest.update(bytes)
        }
        fun parts(vararg values: Any?) { values.forEach(::part) }
        parts("rating-list-content-v1", collections.size)
        for (s in collections.sortedBy { it.collection.id }) {
            val c = s.collection
            parts(c.id, c.name, c.archived, c.creationOrder, c.secondaryFieldId, s.fields.size)
            for (f in s.fields.sortedBy { it.id }) parts(f.id, f.name, f.type, f.position, f.sortable, f.isPrimary, f.archived)
            part(s.cards.size)
            for (k in s.cards.sortedBy { it.id }) parts(k.id, k.addedAt?.let(AddedTimestamp::encode))
            part(s.choiceOptions.size)
            for (o in s.choiceOptions.sortedBy { it.id }) parts(o.id, o.fieldId, o.label, o.position)
            part(s.values.size)
            for (v in s.values.sortedWith(compareBy({ it.cardId }, { it.fieldId }))) {
                parts(v.cardId, v.fieldId, v.textValue, v.numberValue, v.firstYear, v.latestYear, v.choiceOptionId)
                val entries = v.dateEntryMetadata?.let(DateEntryMetadataCodec::decode)
                part(entries?.size)
                entries?.forEach { e ->
                    parts(e.id, e.reminder != null)
                    e.reminder?.let { r -> parts(r.pattern.encode(), r.repeat, r.offsetSeconds, r.enabled, r.onceAt?.toString()) }
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

class BackupProtectionRequired : IllegalStateException("Export the current profile before replacing it")
class BackupDestinationChanged : IllegalStateException("The required backup file type changed; choose a new destination")
data class BackupWriteResult(val metadata: ProfileBackupMetadata, val coversCurrent: Boolean)
