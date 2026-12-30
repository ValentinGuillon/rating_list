package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupMetadata
import com.valenting.ratinglist.data.backup.ProfileBackupValidation
import com.valenting.ratinglist.data.backup.ProfileHead
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.SearchCodec
import com.valenting.ratinglist.domain.SearchCriterion
import org.junit.Assert.*
import org.junit.Test

class SyncSharedImportTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val original = syncCollection()
    private val collection = original.collection.id
    private val card = original.cards.single().id
    private val rating = FieldEntity(syncId(110), collection, "Rating", "rating", "CHOICE", 2, true)
    private val options = listOf("A", "B").mapIndexed { i, label ->
        ChoiceOptionEntity(syncId(111L + i), rating.id, label, label.lowercase(), i)
    }
    private val dates = FieldEntity(syncId(115), collection, "Dates", "dates", "DATE", 3, true)
    private val entries = listOf(DateEntryMetadata(syncId(116)), DateEntryMetadata(syncId(117)))
    private val saved = original.copy(collection = original.collection.copy(secondaryFieldId = rating.id,
        sortFieldId = rating.id, searchCriteria = SearchCodec.encode(mapOf(rating.id to SearchCriterion.Choices(setOf(options[0].id))))),
        fields = original.fields + listOf(rating, dates), choiceOptions = options,
        values = original.values + listOf(FieldValueEntity(card, rating.id, collection, choiceOptionId = options[0].id),
            FieldValueEntity(card, dates.id, collection, textValue = "@1/12/25,@1/12/25", dateEntryMetadata = DateEntryMetadataCodec.encode(entries))))
    private fun backup(s: CollectionSnapshot, profile: String? = scope.profileId): ProfileBackup = ProfileBackup(AppPreferences(), listOf(s),
        profile?.let { ProfileBackupMetadata(ProfileHead(it, 0, syncId(3), null), syncId(4), null, 0, shared(s).fingerprint) })

    @Test fun unrelatedPortableIdentityIsNotReusedAndAllReferencesAreRemapped() {
        val root = SyncCommit.create(scope, emptyList(), shared(saved))
        val imported = remapSharedImport(backup(saved, syncId(99)), root.content, scope.profileId, listOf(root))
        ProfileBackupValidation.validate(imported)
        assertNull(imported.metadata)
        val s = imported.collections.single()
        assertTrue(syncEntityKeys(shared(saved)).intersect(syncEntityKeys(shared(s))).isEmpty())
        assertEquals(saved.collection.name, s.collection.name)
        val newRating = s.fields.single { it.name == "Rating" }
        val newA = s.choiceOptions.single { it.label == "A" }
        assertEquals(newRating.id, s.collection.secondaryFieldId)
        assertEquals(newRating.id, s.collection.sortFieldId)
        assertEquals(newA.id, s.values.single { it.fieldId == newRating.id }.choiceOptionId)
        assertEquals(mapOf(newRating.id to SearchCriterion.Choices(setOf(newA.id))), SearchCodec.decode(s.collection.searchCriteria!!))
        val dateRow = s.values.single { it.dateEntryMetadata != null }
        assertEquals("@1/12/25,@1/12/25", dateRow.textValue)
        assertEquals(2, DateEntryMetadataCodec.decode(dateRow.dateEntryMetadata!!).size)
        assertNull(s.cards.single().addedAt)
        val commit = SyncCommit.create(scope, listOf(root.id), shared(s))
        assertEquals(commit, (SyncHistory.plan(scope, listOf(root, commit)) as SyncPlan.Ready).commit)
    }

    @Test fun sameLineageKeepsLiveEntitiesButCannotResurrectDeletedDateOccurrence() {
        val root = SyncCommit.create(scope, emptyList(), shared(saved))
        val current = saved.copy(values = saved.values.map { v -> if (v.fieldId == dates.id)
            v.copy(textValue = "@1/12/25", dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(entries[0]))) else v })
        val head = SyncCommit.create(scope, listOf(root.id), shared(current))
        val result = remapSharedImport(backup(saved), head.content, scope.profileId, listOf(root, head)).collections.single()
        assertEquals(saved.collection, result.collection)
        assertEquals(saved.fields, result.fields)
        assertEquals(saved.cards, result.cards)
        assertEquals(saved.choiceOptions, result.choiceOptions)
        val restored = DateEntryMetadataCodec.decode(result.values.single { it.fieldId == dates.id }.dateEntryMetadata!!)
        assertEquals(entries[0], restored[0]); assertNotEquals(entries[1].id, restored[1].id)
        val commit = SyncCommit.create(scope, listOf(head.id), shared(result))
        assertEquals(commit, (SyncHistory.plan(scope, listOf(root, head, commit)) as SyncPlan.Ready).commit)
    }

    @Test fun changedFieldTypeInEditedPortableFileCopiesFieldAndItsDependentIdentity() {
        val root = SyncCommit.create(scope, emptyList(), shared(saved))
        val edited = saved.copy(fields = saved.fields.map { if(it.id == dates.id) it.copy(type = "TEXT") else it },
            values = saved.values.map { if(it.fieldId == dates.id) it.copy(textValue = "Text", dateEntryMetadata = null) else it })
        val result = remapSharedImport(backup(edited), root.content, scope.profileId, listOf(root)).collections.single()
        assertEquals(collection, result.collection.id); assertEquals(card, result.cards.single().id)
        val field = result.fields.single { it.name == "Dates" }
        assertNotEquals(dates.id, field.id); assertEquals("TEXT",field.type)
        assertEquals("Text",result.values.single { it.fieldId == field.id }.textValue)
        val commit = SyncCommit.create(scope,listOf(root.id),shared(result))
        assertEquals(commit,(SyncHistory.plan(scope,listOf(root,commit)) as SyncPlan.Ready).commit)
    }

    @Test fun identicalSameLineageImportRetainsAllCurrentSharedIdentities() {
        val root = SyncCommit.create(scope,emptyList(),shared(saved))
        val result = remapSharedImport(backup(saved),root.content,scope.profileId,listOf(root))
        assertEquals(saved,result.collections.single())
        assertEquals(root.content,SyncContent.capture(result.collections))
        assertNull(result.metadata)
    }
}
