package com.valenting.ratinglist.data.backup

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import org.junit.Assert.*
import org.junit.Test

class ProfileIdentityTest {
    private fun metadata(head: ProfileHead, content: List<CollectionSnapshot> = emptyList()) =
        ProfileBackupMetadata(head, CollectionRules.newId(), null, 123L, ProfileContent.fingerprint(content))

    private fun content(): CollectionSnapshot {
        val id = CollectionRules.newId()
        val field = FieldEntity(CollectionRules.newId(), id, "Date", "date", "DATE", 0, true, true)
        val card = CardEntity(CollectionRules.newId(), id, 42L)
        val date = PartialDate.decode("@1/12/25")
        val entry = DateEntryMetadata(reminder = DateReminder(PartialDate.decode("@1/12/25/9/0/0"), true, 0, true, null))
        return CollectionSnapshot(CollectionEntity(id, "Noël", "noël", creationOrder = 1), listOf(field), listOf(card),
            listOf(FieldValueEntity(card.id, field.id, id, textValue = date.encode(),
                dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(entry)))), emptyList())
    }

    @Test fun revisionAndBackupIdentityAreIndependentAndOldReceiptCannotCoverNewHead() {
        val fresh = ProfileHead.fresh().asState()
        assertFalse(fresh.needsBackup)
        val changed = fresh.changed()
        assertEquals(1L, changed.revision)
        assertEquals(fresh.profileId, changed.profileId)
        assertEquals(fresh.stateId, changed.parentStateId)
        assertTrue(changed.needsBackup)
        val one = metadata(changed.head)
        val two = metadata(changed.head)
        assertNotEquals(one.backupId, two.backupId)
        val covered = requireNotNull(changed.withSuccessfulBackup(one))
        assertFalse(covered.needsBackup)
        assertTrue(covered.covers(one))
        assertFalse(covered.covers(two))
        val newer = covered.changed()
        assertTrue(newer.needsBackup)
        assertNull(newer.withSuccessfulBackup(one))
        assertFalse(newer.covers(one))
        assertEquals(one.exportedAt, newer.lastBackupAt)
        assertEquals(one.backupId, newer.lastBackupId)
    }

    @Test fun independentlyEditedCopiesHaveDistinctHeadsEvenWithSameRevision() {
        val head = ProfileHead.fresh().next()
        val a = head.next(); val b = head.next()
        assertEquals(a.profileId, b.profileId)
        assertEquals(a.revision, b.revision)
        assertEquals(head.stateId, a.parentStateId)
        assertEquals(a.parentStateId, b.parentStateId)
        assertNotEquals(a.stateId, b.stateId)
    }

    @Test fun fingerprintIgnoresBrowsingPreferencesAndLocalActivationButIncludesPortableData() {
        val s = content()
        val original = ProfileContent.fingerprint(listOf(s))
        val browsed = s.copy(collection = s.collection.copy(sortFieldId = "@added", descending = true, searchCriteria = ""))
        assertEquals(original, ProfileContent.fingerprint(listOf(browsed)))
        val v = s.values.single()
        val e = DateEntryMetadataCodec.decode(requireNotNull(v.dateEntryMetadata)).single()
        val active = v.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(e.copy(
            activation = "${CollectionRules.newId()}/${CollectionRules.newId()}"))))
        assertEquals(original, ProfileContent.fingerprint(listOf(s.copy(values = listOf(active)))))
        val disabled = v.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(e.copy(reminder = e.reminder!!.copy(enabled = false)))))
        assertNotEquals(original, ProfileContent.fingerprint(listOf(s.copy(values = listOf(disabled)))))
        assertNotEquals(original, ProfileContent.fingerprint(listOf(s.copy(collection = s.collection.copy(creationOrder = 2)))))
        assertNotEquals(original, ProfileContent.fingerprint(listOf(s.copy(collection = s.collection.copy(archived = true)))))
        assertNotEquals(original, ProfileContent.fingerprint(listOf(s.copy(collection = s.collection.copy(hidden = true)))))
        assertNotEquals(original, ProfileContent.fingerprint(listOf(s.copy(cards = listOf(s.cards.single().copy(addedAt = null))))))
        assertNotEquals(original, ProfileContent.fingerprint(listOf(s.copy(fields = listOf(s.fields.single().copy(name = "Autre"))))))
        val other = content()
        assertEquals(ProfileContent.fingerprint(listOf(s, other)), ProfileContent.fingerprint(listOf(other, s)))
    }

    @Test fun intactImportIsCoveredButHandEditedContentCreatesDirtyDistinctState() {
        val s = content()
        val head = ProfileHead.fresh().next()
        val meta = metadata(head, listOf(s))
        val original = ProfileBackup(AppPreferences(), listOf(s), meta)
        assertFalse(original.hasEditedContent)
        val imported = importedProfileState(original)
        assertEquals(head, imported.head)
        assertTrue(imported.covers(meta))
        assertFalse(imported.needsBackup)
        val edited = original.copy(collections = listOf(s.copy(collection = s.collection.copy(name = "Changed", nameKey = "changed"))))
        assertTrue(edited.hasEditedContent)
        val changed = importedProfileState(edited)
        assertEquals(head.profileId, changed.profileId)
        assertEquals(head.revision + 1, changed.revision)
        assertEquals(head.stateId, changed.parentStateId)
        assertNotEquals(head.stateId, changed.stateId)
        assertTrue(changed.needsBackup)
        assertFalse(changed.covers(meta))
    }

    @Test fun malformedIdentityIsRejected() {
        val head = ProfileHead.fresh()
        assertTrue(runCatching { head.copy(profileId = "bad") }.isFailure)
        assertTrue(runCatching { head.copy(revision = -1) }.isFailure)
        assertTrue(runCatching { head.copy(revision = 1) }.isFailure)
        assertTrue(runCatching { head.copy(revision = 1, parentStateId = head.stateId) }.isFailure)
        val meta = metadata(head)
        assertTrue(runCatching { meta.copy(contentHash = "bad") }.isFailure)
        assertTrue(runCatching { meta.copy(previousBackupId = meta.backupId) }.isFailure)
    }
}
