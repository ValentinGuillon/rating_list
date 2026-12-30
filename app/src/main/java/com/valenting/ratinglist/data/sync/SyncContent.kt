package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.BackupLimits
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupValidation
import com.valenting.ratinglist.data.backup.ProfileContent
import com.valenting.ratinglist.data.local.CollectionSnapshot
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import java.util.Collections

/** Shared content only. Never use a portable restore to apply this to a live
 * replica: browse settings, activation and backup receipts are device-local. */
internal class SyncContent private constructor(val collections: List<CollectionSnapshot>) {
    val fingerprint = ProfileContent.fingerprint(collections)
    val imageHashes: Set<String> = Collections.unmodifiableSet(ProfileBackup(AppPreferences(), collections).imageHashes)

    override fun equals(other: Any?): Boolean = other is SyncContent && collections == other.collections
    override fun hashCode(): Int = collections.hashCode()

    companion object {
        /** Projection of a coherent repository snapshot, not an import or a
         * receipt. Canonical row order is independent of database query order;
         * user order columns and ordered typed payloads are left untouched. */
        fun capture(rows: List<CollectionSnapshot>): SyncContent {
            val canonical = frozen(rows.sortedBy { it.collection.id }.map { s ->
                s.copy(collection = s.collection.copy(sortFieldId = null, descending = false,
                    sortChoiceId = null, sortTagKeys = null, sortStrategy = "DEFAULT", searchCriteria = null),
                    fields = frozen(s.fields.sortedBy { it.id }), cards = frozen(s.cards.sortedBy { it.id }),
                    choiceOptions = frozen(s.choiceOptions.sortedBy { it.id }),
                    values = frozen(s.values.sortedWith(compareBy({ it.cardId }, { it.fieldId })).map {
                        val portable = DateEntryMetadataCodec.portable(it.dateEntryMetadata)
                        if (portable == it.dateEntryMetadata) it else it.copy(dateEntryMetadata = portable)
                    }))
            })
            val profile = ProfileBackup(AppPreferences(), canonical)
            ProfileBackupValidation.validate(profile)
            BackupLimits.checkImageCount(profile.imageHashes.size)
            // Avoid lossy UTF-8 conversion when deriving a causal identity.
            fun validText(text: String) {
                require(text.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == text) { "Invalid Unicode in shared content" }
            }
            for (s in canonical) {
                validText(s.collection.name)
                s.fields.forEach { validText(it.name) }
                s.choiceOptions.forEach { validText(it.label) }
                s.values.forEach { it.textValue?.let(::validText) }
            }
            return SyncContent(canonical)
        }
    }
}

internal fun <T> frozen(items: Collection<T>): List<T> = Collections.unmodifiableList(ArrayList(items))
