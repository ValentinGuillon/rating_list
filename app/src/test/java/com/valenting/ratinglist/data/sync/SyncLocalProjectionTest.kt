package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.*
import org.junit.Assert.*
import org.junit.Test

class SyncLocalProjectionTest {
    private val base = syncCollection()
    private val title = base.fields[0]
    private val note = base.fields[1]
    private fun project(local: CollectionSnapshot, remote: CollectionSnapshot) =
        SyncLocalProjection.project(shared(remote), listOf(local)).single()

    @Test fun preservesValidLocalBrowseStateAndIgnoresRemoteBrowseState() {
        val criteria = SearchCodec.encode(mapOf(note.id to SearchCriterion.Text("notes")))
        val local = base.copy(collection = base.collection.copy(sortFieldId = note.id, descending = true, searchCriteria = criteria))
        val remote = base.rename("Other").copy(collection = base.rename("Other").collection.copy(sortFieldId = ADDED_SORT))
        val result = project(local, remote)
        assertEquals("Other", result.collection.name)
        assertEquals(note.id, result.collection.sortFieldId)
        assertTrue(result.collection.descending)
        assertEquals(criteria, result.collection.searchCriteria)
        assertEquals(shared(remote), shared(result))
    }

    @Test fun followsNewPrimaryAndKeepsReverseModeAcrossTypes() {
        val local = base.copy(collection = base.collection.copy(sortFieldId = title.id, descending = true))
        val number = note.copy(type = FieldType.NUMBER.name, isPrimary = true, position = 0)
        // Use a different stable field ID: existing field types cannot change.
        val new = number.copy(id = syncId(500))
        val remote = base.copy(fields = listOf(title.copy(isPrimary = false, position = 1), note.copy(position = 2), new))
        val result = project(local, remote)
        assertEquals(new.id, result.collection.sortFieldId)
        assertFalse(result.collection.descending)
        assertEquals("DEFAULT", result.collection.sortStrategy)
    }

    @Test fun retainsAddedDirectionEvenWhenPrimaryChangesAndPrunesArchivedSearch() {
        val criteria = SearchCodec.encode(mapOf(title.id to SearchCriterion.Text("Title"), note.id to SearchCriterion.Text("Notes")))
        val local = base.copy(collection = base.collection.copy(sortFieldId = ADDED_SORT, descending = true, searchCriteria = criteria))
        val remote = base.copy(fields = listOf(title.copy(isPrimary = false, archived = true, position = 1), note.copy(isPrimary = true, position = 0)))
        val result = project(local, remote)
        assertEquals(ADDED_SORT, result.collection.sortFieldId)
        assertTrue(result.collection.descending)
        assertEquals(mapOf(note.id to SearchCriterion.Text("Notes")), result.savedSearch())
    }

    @Test fun removedSortFieldFallsBackToPrimaryAndPreservesArchivedData() {
        val local = base.copy(collection = base.collection.copy(sortFieldId = note.id, descending = true))
        val remote = base.copy(fields = listOf(title, note.copy(archived = true)))
        val result = project(local, remote)
        assertEquals(title.id, result.collection.sortFieldId)
        assertTrue(result.collection.descending)
        assertEquals(base.values, result.values)
    }

    @Test fun choiceAndTagSearchArePrunedOnlyWhenReferencesDisappear() {
        val choice = FieldEntity(syncId(500), base.collection.id, "Rating", "rating", "CHOICE", 2, true)
        val a = ChoiceOptionEntity(syncId(501), choice.id, "A", "a", 0)
        val b = ChoiceOptionEntity(syncId(502), choice.id, "B", "b", 1)
        val tags = FieldEntity(syncId(503), base.collection.id, "Tags", "tags", "TAGS", 3, true)
        val stored = base.copy(fields = base.fields + listOf(choice, tags), choiceOptions = listOf(a,b),
            values = base.values + FieldValueEntity(base.cards.single().id, tags.id, base.collection.id, textValue = "One\nTwo"))
        val choiceLocal = stored.copy(collection = stored.collection.copy(sortFieldId = choice.id, searchCriteria = SearchCodec.encode(mapOf(choice.id to SearchCriterion.Choices(setOf(a.id))))))
        assertEquals(choiceLocal.savedSearch(), project(choiceLocal, stored.rename("Rename")).savedSearch())
        val removed = stored.copy(choiceOptions = listOf(b.copy(position = 0)))
        assertTrue(project(choiceLocal, removed).savedSearch().isEmpty())
        val filter = SearchCodec.encode(mapOf(tags.id to SearchCriterion.Tags(setOf("One", "Two"), true)))
        val tagLocal = stored.copy(collection = stored.collection.copy(sortFieldId = tags.id, searchCriteria = filter))
        assertEquals(filter, project(tagLocal, stored.rename("Rename")).collection.searchCriteria)
        val changed = stored.copy(values = stored.values.map { if (it.fieldId == tags.id) it.copy(textValue = "Two") else it })
        val actual = project(tagLocal, changed)
        assertEquals(mapOf(tags.id to SearchCriterion.Tags(setOf("Two"), true)), actual.savedSearch())
    }

    private val dateField = FieldEntity(syncId(510), base.collection.id, "Date", "date", "DATE", 2, true)
    private val date = PartialDate.decode("@1/12/25")
    private val reminder = DateReminder(PartialDate.decode("@1/12/25/10/0/0"), true, 0, true, null)
    private val active = DateEntryMetadata(syncId(511), reminder, "${syncId(512)}/${syncId(513)}")
    private val other = DateEntryMetadata(syncId(514), reminder, "${syncId(512)}/${syncId(515)}")
    private fun dates(entries: List<DateEntryMetadata>, values: List<PartialDate> = List(entries.size) { date }): CollectionSnapshot =
        base.copy(fields = base.fields + dateField, values = base.values + FieldValueEntity(base.cards.single().id,
            dateField.id, base.collection.id, textValue = PartialDate.encodeList(values), dateEntryMetadata = DateEntryMetadataCodec.encode(entries)))
    private fun entries(s: CollectionSnapshot) = DateEntryMetadataCodec.decode(requireNotNull(s.values.single { it.fieldId == dateField.id }.dateEntryMetadata))

    @Test fun unchangedDateOccurrenceKeepsExactLocalActivationThroughReordering() {
        val local = dates(listOf(active, other))
        val remote = dates(listOf(other.copy(activation = null), active.copy(activation = null)))
        val result = project(local, remote)
        assertEquals(listOf(other, active), entries(result))
        assertEquals(shared(remote), shared(result))
    }

    @Test fun changedAndNewReminderConfigurationsRemainInactiveWithoutUsingRemoteActivation() {
        val local = dates(listOf(active, other))
        val changed = active.copy(reminder = reminder.copy(offsetSeconds = 60), activation = null)
        val added = other.copy(id = syncId(516))
        val result = project(local, dates(listOf(changed, other, added)))
        assertEquals(listOf(changed, other, added.copy(activation = null)), entries(result))
    }

    @Test fun changedDateTokenDoesNotRearmEvenIfConfigurationIsUnchanged() {
        val local = dates(listOf(active))
        val changed = dates(listOf(active.copy(activation = null)), listOf(PartialDate.decode("@1/12/26")))
        assertNull(entries(project(local, changed)).single().activation)
    }

    @Test fun newCollectionsUseSharedDefaultsAndNoDeviceActivation() {
        val remote = dates(listOf(active)).copy(collection = base.collection.copy(sortFieldId = ADDED_SORT, descending = true))
        val result = SyncLocalProjection.project(shared(remote), emptyList()).single()
        assertNull(result.collection.sortFieldId)
        assertNull(entries(result).single().activation)
    }

    @Test fun editorLeasesAreNestedAndClosingTwiceDoesNotReleaseAnotherEditor() {
        val gate = SyncEditorGate()
        gate.requireApplicationAllowed()
        val first = gate.enter()
        val second = gate.enter()
        val other = SyncEditorGate()
        try {
            other.requireApplicationAllowed()
            assertTrue(runCatching { gate.requireApplicationAllowed() }.exceptionOrNull() is SyncEditorOpen)
            first.close(); first.close()
            assertTrue(runCatching { gate.requireApplicationAllowed() }.exceptionOrNull() is SyncEditorOpen)
        } finally { first.close(); second.close() }
        gate.requireApplicationAllowed()
        second.close()
        gate.requireApplicationAllowed()
    }

    @Test fun sharedEditorStampChangesOnlyForSharedRowsOrProfileIdentity() {
        val profile = syncId(1000)
        val original = dates(listOf(active))
        val stamp = SyncEditorRead.sharedStamp(profile, original)
        val local = dates(listOf(active.copy(activation = null))).copy(collection = original.collection.copy(sortFieldId = ADDED_SORT, descending = true))
        assertEquals(stamp, SyncEditorRead.sharedStamp(profile, local))
        assertNotEquals(stamp, SyncEditorRead.sharedStamp(profile, original.rename("Remote")))
        assertNotEquals(stamp, SyncEditorRead.sharedStamp(profile, null))
        assertNotEquals(stamp, SyncEditorRead.sharedStamp(syncId(1001), original))
        assertNotEquals(stamp, SyncEditorRead.LOCAL)
    }

    @Test fun staleDraftGuardIgnoresLocalSettingsAndActivationButRejectsAnySharedChangeOrDeletion() {
        val original = dates(listOf(active))
        val localOnly = dates(listOf(active.copy(activation = null))).copy(collection = base.collection.copy(sortFieldId = ADDED_SORT, descending = true))
        requireCurrentSyncDraft(original, localOnly)
        assertTrue(runCatching { requireCurrentSyncDraft(original, original.rename("Remote")) }.exceptionOrNull() is SyncDraftChanged)
        assertTrue(runCatching { requireCurrentSyncDraft(original, null) }.exceptionOrNull() is SyncDraftChanged)
        assertTrue(runCatching { requireCurrentSyncDraft(original, dates(listOf(active.copy(reminder = reminder.copy(offsetSeconds = 60))))) }.exceptionOrNull() is SyncDraftChanged)
    }
}
