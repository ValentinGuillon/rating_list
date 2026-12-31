package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.ProfileContent
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.PartialDate
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

internal fun syncId(n: Long) = UUID(0, n).toString()
internal fun syncCollection(n: Long = 100, order: Long = 1): CollectionSnapshot {
    val id = syncId(n)
    val title = FieldEntity(syncId(n+1), id, "Title", "title", "TEXT", 0, true, true)
    val notes = FieldEntity(syncId(n+2), id, "Notes", "notes", "LONG_TEXT", 1, true)
    val card = CardEntity(syncId(n+3), id, null)
    return CollectionSnapshot(CollectionEntity(id, "Films", "films", creationOrder = order), listOf(title, notes),
        listOf(card), listOf(FieldValueEntity(card.id, title.id, id, textValue = "Title"),
            FieldValueEntity(card.id, notes.id, id, textValue = "Notes")), emptyList())
}
internal fun CollectionSnapshot.text(field: String, value: String?) = copy(values = values.mapNotNull {
    if (it.fieldId != field) it else value?.let { text -> it.copy(textValue = text) }
})
internal fun CollectionSnapshot.rename(name: String) = copy(collection = collection.copy(name = name, nameKey = Rules.nameKey(name)))
internal fun shared(vararg rows: CollectionSnapshot) = SyncContent.capture(rows.toList())

class SyncMergeTest {
    private val base = syncCollection()
    private val title = base.fields[0].id
    private val notes = base.fields[1].id
    private fun merge(a: CollectionSnapshot, b: CollectionSnapshot) = SyncMerge.merge(shared(base), listOf(shared(a), shared(b)))
    private fun merged(result: SyncMergeResult) = (result as SyncMergeResult.Merged).content
    private fun conflicts(result: SyncMergeResult) = (result as SyncMergeResult.Conflicted).conflicts

    @Test fun disjointValuesOnSameCardCombineWithoutChangingUnknownAddedTimestamp() {
        val a = base.text(title, "New title")
        val b = base.text(notes, "New\nnotes")
        val expected = shared(a.text(notes, "New\nnotes"))
        assertEquals(expected, merged(merge(a,b)))
        assertEquals(expected, merged(merge(b,a)))
        assertNull(expected.collections.single().cards.single().addedAt)
    }

    @Test fun sameValueEditCoalescesButDifferentExactValuesConflict() {
        val a = base.text(title, "New")
        assertEquals(shared(a), merged(merge(a,a)))
        val expected = SyncConflict(SyncConflictKind.CONCURRENT_CHANGE, SyncTarget.VALUE, base.collection.id, base.cards.single().id, title)
        assertEquals(listOf(expected), conflicts(merge(a,base.text(title,"Other"))))
        assertEquals(listOf(expected), conflicts(merge(base.text(title,"Other"),a)))
    }

    @Test fun unchangedBranchDoesNotResurrectClearedValue() {
        val a = base.text(notes,null)
        assertEquals(shared(a), merged(merge(a,base)))
        assertTrue(conflicts(merge(a,base.text(notes,"Edited"))).any { it.fieldId == notes })
    }

    @Test fun differentCardsWithSamePrimaryAreNotDeduplicated() {
        fun add(n: Long): CollectionSnapshot {
            val card = base.cards.single().copy(id = syncId(n), addedAt = 42)
            return base.copy(cards = base.cards + card, values = base.values + base.values.first().copy(cardId = card.id))
        }
        val a = add(300); val b = add(400)
        val result = merged(merge(a,b)).collections.single()
        assertEquals(3, result.cards.size)
        assertEquals(3, result.values.count { it.fieldId == title && it.textValue == "Title" })
        assertEquals(setOf(syncId(103),syncId(300),syncId(400)),result.cards.map { it.id }.toSet())
    }

    @Test fun independentExistingCardsCombine() {
        val extra = base.cards.single().copy(id = syncId(400))
        val two = base.copy(cards = base.cards + extra, values = base.values + base.values.first().copy(cardId = extra.id))
        val a = two.copy(values = two.values.map { if (it.cardId == base.cards.single().id && it.fieldId == title) it.copy(textValue = "A") else it })
        val b = two.copy(values = two.values.map { if (it.cardId == extra.id) it.copy(textValue = "B") else it })
        val out = merged(SyncMerge.merge(shared(two), listOf(shared(a),shared(b)))).collections.single()
        assertEquals(setOf("A","B"), out.values.filter { it.fieldId == title }.map { it.textValue }.toSet())
    }

    @Test fun cardDeleteVersusUntouchedAndBothDeleteApplyButAnyEditConflicts() {
        val deleted = base.copy(cards = emptyList(), values = emptyList())
        assertEquals(shared(deleted), merged(merge(deleted,base)))
        assertEquals(shared(deleted), merged(merge(deleted,deleted)))
        for (edited in listOf(base.text(title,"Edited"),base.text(notes,null))) {
            assertTrue(conflicts(merge(deleted,edited)).any { it.kind == SyncConflictKind.DELETE_EDIT && it.target == SyncTarget.CARD })
        }
    }

    @Test fun collectionDeletionDoesNotDiscardNewOrEditedChildren() {
        assertEquals(shared(),merged(SyncMerge.merge(shared(base),listOf(shared(),shared(base)))))
        val result = SyncMerge.merge(shared(base),listOf(shared(),shared(base.text(title,"Changed"))))
        assertTrue(conflicts(result).any { it.kind == SyncConflictKind.DELETE_EDIT && it.target == SyncTarget.COLLECTION })
    }

    @Test fun archivingCollectionOrFieldRetainsConcurrentValues() {
        val archived = base.copy(collection = base.collection.copy(archived = true))
        val edited = base.text(notes,"Edited")
        assertEquals(shared(archived.text(notes,"Edited")),merged(merge(archived,edited)))
        val fieldArchived = base.copy(fields = base.fields.map { if (it.id == notes) it.copy(archived = true) else it })
        val out = merged(merge(fieldArchived,edited)).collections.single()
        assertTrue(out.fields.single { it.id == notes }.archived)
        assertEquals("Edited",out.values.single { it.fieldId == notes }.textValue)
    }

    @Test fun permanentFieldDeletionVersusConcurrentUsageIsExplicitConflict() {
        val deleted = base.copy(fields = base.fields.filter { it.id != notes },values = base.values.filter { it.fieldId != notes })
        assertEquals(shared(deleted),merged(merge(deleted,base)))
        for (edited in listOf(base.text(notes,"New"),base.text(notes,null))) {
            assertTrue(conflicts(merge(deleted,edited)).any { it.target == SyncTarget.FIELD && it.kind == SyncConflictKind.DELETE_EDIT })
        }
        val added = CardEntity(syncId(800),base.collection.id,1)
        val withCard = base.copy(cards = base.cards + added,values = base.values + base.values.last().copy(cardId = added.id))
        assertTrue(conflicts(merge(deleted,withCard)).any { it.target == SyncTarget.FIELD })
    }

    @Test fun independentRemovalsCannotTogetherCreateEmptyCard() {
        val result = merge(base.text(title,null),base.text(notes,null))
        assertTrue(conflicts(result).any { it.target == SyncTarget.CARD && it.kind == SyncConflictKind.INVALID_COMBINATION })
    }

    @Test fun renameAndCardEditAndIndependentTemplatePropertiesCombine() {
        assertEquals(shared(base.rename("Series").text(title,"A")),merged(merge(base.rename("Series"),base.text(title,"A"))))
        val a = base.copy(fields = base.fields.map { if (it.id == notes) it.copy(name = "Text",nameKey = "text") else it })
        val b = base.copy(collection = base.collection.copy(secondaryFieldId = notes))
        assertEquals(shared(a.copy(collection = b.collection)), merged(merge(a,b)))
        val competing = base.copy(fields = base.fields.map { if (it.id == notes) it.copy(name = "Other",nameKey = "other") else it })
        assertTrue(conflicts(merge(a,competing)).any { it.target == SyncTarget.FIELD && it.fieldId == notes })
    }

    @Test fun competingPrimaryChangesAreNotMergedIntoInvalidRoles() {
        val other = FieldEntity(syncId(150),base.collection.id,"Extra","extra","TEXT",2,true)
        val before = base.copy(fields = base.fields + other)
        fun promote(id: String) = before.copy(fields = (before.fields.filter { it.id == id } + before.fields.filter { it.id != id })
            .mapIndexed { i,f -> f.copy(position = i,isPrimary = i == 0) })
        assertTrue(conflicts(SyncMerge.merge(shared(before),listOf(shared(promote(notes)),shared(promote(other.id)))))
            .any { it.target == SyncTarget.TEMPLATE })
    }

    @Test fun choiceRemovalVersusNewSelectionCannotSilentlyDropChoice() {
        val f = FieldEntity(syncId(151),base.collection.id,"Rating","rating","CHOICE",2,true)
        val x = ChoiceOptionEntity(syncId(152),f.id,"S","s",0)
        val y = ChoiceOptionEntity(syncId(153),f.id,"A","a",1)
        val before = base.copy(fields = base.fields + f,choiceOptions = listOf(x,y))
        val removed = before.copy(choiceOptions = listOf(y.copy(position = 0)))
        val selected = before.copy(values = before.values + FieldValueEntity(base.cards.single().id,f.id,base.collection.id,choiceOptionId = x.id))
        assertTrue(conflicts(SyncMerge.merge(shared(before),listOf(shared(removed),shared(selected))))
            .any { it.target == SyncTarget.OPTION && it.optionId == x.id })
    }

    @Test fun concurrentNewCollectionsPreserveDistinctIdsAndAppendOrder() {
        val a1 = syncCollection(200,2); val a2 = syncCollection(300,3); val b = syncCollection(400,2)
        val result = merged(SyncMerge.merge(shared(base),listOf(shared(base,a1,a2),shared(base,b))))
        val sorted = result.collections.sortedBy { it.collection.creationOrder }
        assertEquals(listOf(base.collection.id,a1.collection.id,b.collection.id,a2.collection.id),sorted.map { it.collection.id })
        assertEquals(listOf(1L,2L,3L,4L),sorted.map { it.collection.creationOrder })
        assertEquals(result,merged(SyncMerge.merge(shared(base),listOf(shared(b,base),shared(a2,base,a1)))))
    }

    @Test fun incompatibleCollectionReordersConflictButOneReorderAndValueEditCombine() {
        val second = syncCollection(200,2); val third = syncCollection(300,3)
        fun CollectionSnapshot.at(order: Long) = copy(collection = collection.copy(creationOrder = order))
        val before = shared(base,second,third)
        val a = shared(base.at(2),second.at(1),third)
        val b = shared(base,second.at(3),third.at(2))
        assertTrue(conflicts(SyncMerge.merge(before,listOf(a,b))).any { it.kind == SyncConflictKind.COLLECTION_ORDER })
        val edited = shared(base.text(notes,"Edited"),second,third)
        assertEquals(shared(base.at(2).text(notes,"Edited"),second.at(1),third),merged(SyncMerge.merge(before,listOf(a,edited))))
    }

    private fun allTypes(): CollectionSnapshot {
        val s = base
        val other = FieldType.selectable.filter { it != FieldType.TEXT && it != FieldType.LONG_TEXT }.mapIndexed { i,t ->
            FieldEntity(syncId(500L+i),s.collection.id,t.name,Rules.nameKey(t.name),t.name,i+2,true)
        }
        val choice = ChoiceOptionEntity(syncId(600),other.single { it.type == "CHOICE" }.id,"A","a",0)
        val extra = other.map { f ->
            val v = FieldValueEntity(s.cards.single().id,f.id,s.collection.id)
            when (f.type) {
                "NUMBER" -> v.copy(numberValue = "0.5,1/2,2/4,2/4")
                "DATE" -> v.copy(textValue = "@1/12/25,@1/12/25,@0/-64999999",dateEntryMetadata = DateEntryMetadataCodec.encode(listOf(
                    DateEntryMetadata(syncId(701),DateReminder(PartialDate.decode("@1/12/25/9/0/0"),true,0,true,null)),
                    DateEntryMetadata(syncId(702)),DateEntryMetadata(syncId(703)))))
                "PERIOD" -> v.copy(textValue = "2000:PRESENT,@1/2/1:@1/3")
                "DURATION" -> v.copy(textValue = "::::90:,:::1:30:,:::::0")
                "CHOICE" -> v.copy(choiceOptionId = choice.id)
                "TAGS" -> v.copy(textValue = "Com\ncom\nCafé")
                "IMAGES" -> v.copy(textValue = "${"a".repeat(64)},${"b".repeat(64)}")
                else -> error(f.type)
            }
        }
        return s.copy(fields = s.fields + other, values = s.values + extra,choiceOptions = listOf(choice))
    }

    @Test fun allNineTypesAndOriginalImageReferencesSurviveDisjointEdits() {
        val s = allTypes()
        val a = s.text(title,"Changed")
        val b = s.copy(fields = s.fields.map { if (it.id == notes) it.copy(archived = true) else it })
        val expected = b.text(title,"Changed")
        val out = merged(SyncMerge.merge(shared(s),listOf(shared(a),shared(b))))
        assertEquals(shared(expected),out)
        assertEquals(ProfileContent.fingerprint(listOf(expected)),out.fingerprint)
        assertEquals(setOf("a".repeat(64),"b".repeat(64)),out.imageHashes)
        assertEquals(9,out.collections.single().fields.size)
    }

    @Test fun orderedRepresentationsAreNotMergedByMathematicalOrSetEquality() {
        val s = allTypes()
        val num = s.values.single { it.numberValue != null }
        fun numbers(raw: String) = s.copy(values = s.values.map { if (it.fieldId == num.fieldId) it.copy(numberValue = raw) else it })
        assertTrue(conflicts(SyncMerge.merge(shared(s),listOf(shared(numbers("1/2")),shared(numbers("2/4")))))
            .any { it.fieldId == num.fieldId })
        val images = s.values.single { it.fieldId == s.fields.single { f -> f.type == "IMAGES" }.id }
        val reversed = s.copy(values = s.values.map { if (it == images) it.copy(textValue = images.textValue!!.split(',').reversed().joinToString(",")) else it })
        assertNotEquals(shared(s),shared(reversed))
    }

    @Test fun sharedProjectionIgnoresLocalSettingsAndActivationButRetainsReminderConfig() {
        val s = allTypes()
        val raw = s.values.single { it.dateEntryMetadata != null }
        val entries = DateEntryMetadataCodec.decode(raw.dateEntryMetadata!!)
        val active = raw.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(entries.mapIndexed { i,e ->
            if (i == 0) e.copy(activation = "${syncId(900)}/${syncId(901)}") else e }))
        val local = s.copy(collection = s.collection.copy(sortFieldId = "@added",descending = true,searchCriteria = ""),
            values = s.values.map { if (it == raw) active else it }.reversed(),fields = s.fields.reversed())
        assertEquals(shared(s),shared(local))
        assertEquals(ProfileContent.fingerprint(listOf(local)),shared(local).fingerprint)
        val disabled = raw.copy(dateEntryMetadata = DateEntryMetadataCodec.encode(entries.map { e -> e.copy(reminder = e.reminder?.copy(enabled = false)) }))
        assertNotEquals(shared(s),shared(s.copy(values = s.values.map { if (it == raw) disabled else it })))
    }

    @Test fun projectionRejectsInvalidContentAndDefensivelyCopiesLists() {
        assertTrue(runCatching { shared(base.copy(values = emptyList())) }.isFailure)
        assertTrue(runCatching { shared(base.copy(values = base.values + base.values.first())) }.isFailure)
        val fields = base.fields.toMutableList()
        val rows = mutableListOf(base.copy(fields = fields))
        val content = SyncContent.capture(rows)
        fields.clear(); rows.clear()
        assertEquals(shared(base),content)
        assertTrue(runCatching { (content.collections as MutableList).clear() }.isFailure)
        assertTrue(runCatching { (content.collections.single().fields as MutableList).clear() }.isFailure)
    }
    @Test fun hiddenCollectionSurvivesIndependentCreationArchiveAndContentChanges() {
        val secret = base.copy(collection = base.collection.copy(hidden = true))
        val normal = syncCollection(500, 2)
        val independent = merged(SyncMerge.merge(shared(), listOf(shared(secret), shared(normal))))
        assertEquals(setOf(secret.collection.id, normal.collection.id), independent.collections.map { it.collection.id }.toSet())
        assertTrue(independent.collections.single { it.collection.id == secret.collection.id }.collection.hidden)
        assertFalse(independent.collections.single { it.collection.id == normal.collection.id }.collection.hidden)
        val archived = secret.copy(collection = secret.collection.copy(archived = true))
        val edited = secret.text(notes, "Edited offline")
        assertEquals(shared(archived.text(notes, "Edited offline")),
            merged(SyncMerge.merge(shared(secret), listOf(shared(archived), shared(edited)))))
        val changedVisibility = base.copy(collection = base.collection.copy(hidden = true))
        assertEquals(shared(changedVisibility.rename("Renamed")), merged(merge(changedVisibility, base.rename("Renamed"))))
    }

}
