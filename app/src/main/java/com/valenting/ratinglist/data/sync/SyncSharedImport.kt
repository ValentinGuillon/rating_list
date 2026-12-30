package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupValidation
import com.valenting.ratinglist.domain.ADDED_SORT
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.SearchCodec
import com.valenting.ratinglist.domain.SearchCriterion
import java.util.UUID

/** An explicit replacement of the currently verified shared content, not a
 * portable restore of another lineage. Metadata-only journal advances do
 * not invalidate the offer, but any different applied commit or local state does. */
internal data class SyncImportOffer(val accountId: String, val namespace: String, val replicaId: String,
    val profileId: String, val epochId: String, val appliedCommitId: String, val appliedStateId: String,
    val sourceFingerprint: String, val sourceProfileId: String?) {
    companion object {
        fun of(binding: SyncEnrollmentRow, source: ProfileBackup): SyncImportOffer {
            ProfileBackupValidation.validate(source)
            return SyncImportOffer(binding.accountId, binding.namespace, binding.replicaId, binding.profileId,
                binding.epochId, binding.appliedCommitId, binding.appliedStateId,
                SyncContent.capture(source.collections).fingerprint, source.metadata?.head?.profileId)
        }
    }
}
internal class SyncImportNotCurrent : IllegalStateException("Synchronize successfully before replacing shared content")

/** A portable file can contain identities deleted long ago, or belong to an
 * unrelated profile. Reintroducing those IDs would invalidate causal history.
 * Retain only live same-lineage entities with the same ownership/type; copy all
 * others to new IDs. Remap every reference, including device-local search and
 * date occurrence metadata. Never copy a receipt or a reminder activation. */
internal fun remapSharedImport(source: ProfileBackup, current: SyncContent, profileId: String,
    retained: Collection<SyncCommit>): ProfileBackup {
    ProfileBackupValidation.validate(source)
    val prior = if (source.metadata?.head?.profileId == profileId) current.collections.associateBy { it.collection.id }
        else emptyMap()
    val reserved = retained.flatMap { syncEntityKeys(it.content) }.mapTo(mutableSetOf()) { it.id }
    reserved += syncEntityKeys(current).map { it.id }
    reserved += syncEntityKeys(SyncContent.capture(source.collections)).map { it.id }
    fun fresh(): String {
        while (true) {
            val id = UUID.randomUUID().toString()
            if (reserved.add(id)) return id
        }
    }
    val rows = source.collections.map { s ->
        val old = prior[s.collection.id]
        val collectionId = old?.collection?.id ?: fresh()
        val oldFields = old?.fields.orEmpty().associateBy { it.id }
        val oldCards = old?.cards.orEmpty().associateBy { it.id }
        val oldOptions = old?.choiceOptions.orEmpty().associateBy { it.id }
        val oldValues = old?.values.orEmpty().associateBy { it.cardId to it.fieldId }
        val fields = s.fields.associate { f -> f.id to (f.id.takeIf { oldFields[it]?.type == f.type } ?: fresh()) }
        val cards = s.cards.associate { c -> c.id to (c.id.takeIf { it in oldCards } ?: fresh()) }
        val options = s.choiceOptions.associate { o -> o.id to (o.id.takeIf {
            oldOptions[it]?.fieldId == fields.getValue(o.fieldId)
        } ?: fresh()) }
        val c = s.collection
        val search = c.searchCriteria?.let { token -> SearchCodec.encode(SearchCodec.decode(token).map { (id, criterion) ->
            fields.getValue(id) to if (criterion is SearchCriterion.Choices)
                criterion.copy(ids = criterion.ids.map(options::getValue).toSet()) else criterion
        }.toMap()) }
        s.copy(collection = c.copy(id = collectionId, secondaryFieldId = c.secondaryFieldId?.let(fields::getValue),
            sortFieldId = c.sortFieldId?.let { if (it == ADDED_SORT) it else fields.getValue(it) },
            sortChoiceId = c.sortChoiceId?.let(options::getValue), searchCriteria = search),
            fields = s.fields.map { it.copy(id = fields.getValue(it.id), collectionId = collectionId) },
            cards = s.cards.map { it.copy(id = cards.getValue(it.id), collectionId = collectionId) },
            choiceOptions = s.choiceOptions.map { it.copy(id = options.getValue(it.id), fieldId = fields.getValue(it.fieldId)) },
            values = s.values.map { v ->
                val cardId = cards.getValue(v.cardId); val fieldId = fields.getValue(v.fieldId)
                val before = oldValues[cardId to fieldId]?.dateEntryMetadata?.let(DateEntryMetadataCodec::decode).orEmpty()
                    .mapTo(mutableSetOf()) { it.id }
                v.copy(cardId = cardId, fieldId = fieldId, collectionId = collectionId,
                    choiceOptionId = v.choiceOptionId?.let(options::getValue),
                    dateEntryMetadata = v.dateEntryMetadata?.let { DateEntryMetadataCodec.encode(DateEntryMetadataCodec.decode(it).map { e ->
                        e.copy(id = e.id.takeIf { it in before } ?: fresh(), activation = null)
                    }) })
            })
    }
    return source.copy(collections = rows, metadata = null).also { ProfileBackupValidation.validate(it) }
}
