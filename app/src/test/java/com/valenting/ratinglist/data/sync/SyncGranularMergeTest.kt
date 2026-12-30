package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import org.junit.Assert.*
import org.junit.Test

class SyncGranularMergeTest {
    private val base = syncCollection()
    private val title = base.fields[0]
    private val notes = base.fields[1]
    private val card = base.cards.single()
    private fun field(n: Long, name: String, type: String = "TEXT", position: Int = 2) =
        FieldEntity(syncId(n), base.collection.id, name, CollectionRules.nameKey(name), type, position, true)
    private fun CollectionSnapshot.add(f: FieldEntity) = copy(fields = fields + f)
    private fun CollectionSnapshot.field(id: String, edit: (FieldEntity) -> FieldEntity) = copy(fields = fields.map { if (it.id == id) edit(it) else it })
    private fun CollectionSnapshot.renameField(id: String, name: String) = field(id) { it.copy(name = name, nameKey = CollectionRules.nameKey(name)) }
    private fun CollectionSnapshot.value(field: FieldEntity, text: String?, metadata: String? = null): CollectionSnapshot =
        copy(values = values.filterNot { it.fieldId == field.id } + listOfNotNull(text?.let {
            FieldValueEntity(card.id,field.id,collection.id,textValue = it,dateEntryMetadata = metadata)
        }))
    private fun result(before: CollectionSnapshot, vararg tips: CollectionSnapshot): SyncMergeResult {
        val a = SyncMerge.merge(shared(before),tips.map { shared(it) })
        assertEquals(a,SyncMerge.merge(shared(before),tips.reversed().map { shared(it) }))
        return a
    }
    private fun merged(before: CollectionSnapshot, vararg tips: CollectionSnapshot) =
        (result(before,*tips) as SyncMergeResult.Merged).content.collections.single()
    private fun conflicts(before: CollectionSnapshot, vararg tips: CollectionSnapshot) =
        (result(before,*tips) as SyncMergeResult.Conflicted).conflicts
    private fun CollectionSnapshot.active() = fields.filterNot { it.archived }.sortedBy { it.position }.map { it.id }
    private fun CollectionSnapshot.scale(f: FieldEntity) = choiceOptions.filter { it.fieldId == f.id }.sortedBy { it.position }
    private fun CollectionSnapshot.raw(f: FieldEntity) = values.single { it.fieldId == f.id }
    private fun CollectionSnapshot.reorder(vararg fs: FieldEntity) = copy(fields = fs.mapIndexed { i,f -> f.copy(position = i) })

    @Test fun independentFieldAdditionsKeepBothIdsAndTheirOwnRelativeOrderEvenWithDuplicateLabels() {
        val a = field(200,"Extra"); val b = field(300,"Extra"); val c = field(400,"Last",position = 3)
        val out = merged(base,base.add(a).add(c),base.add(b))
        assertEquals(listOf(title.id,notes.id,a.id,b.id,c.id),out.active())
        assertEquals(listOf(0,1,2,3,4),out.fields.map { it.position }.sorted())
        assertEquals(2,out.fields.count { it.name == "Extra" })
        assertEquals(base.values.toSet(),out.values.toSet())
    }

    @Test fun insertionsInDifferentGapsPreserveExistingOrderAndAnchors() {
        val extra = field(200,"Third"); val a = field(300,"A"); val b = field(400,"B")
        val before = base.add(extra)
        val out = merged(before,before.reorder(title,a,notes,extra),before.reorder(title,notes,b,extra))
        assertEquals(listOf(title.id,a.id,notes.id,b.id,extra.id),out.active())
    }

    @Test fun disjointFieldAttributesAndNamesMergeWithoutRenumberingUnchangedLayout() {
        val before = base.field(notes.id) { it.copy(position = 20) }
        val a = before.renameField(notes.id,"Story")
        val b = before.renameField(title.id,"Name").field(notes.id) { it.copy(sortable = false) }
        val out = merged(before,a,b)
        assertEquals(20,out.fields.single { it.id == notes.id }.position)
        assertEquals("Story",out.fields.single { it.id == notes.id }.name)
        assertFalse(out.fields.single { it.id == notes.id }.sortable)
        assertEquals("Name",out.fields.single { it.id == title.id }.name)
    }

    @Test fun fieldRemovalAndIndependentInsertionDoNotConfusePositionShiftWithMove() {
        val extra = field(200,"Extra"); val before = base.add(extra)
        val removed = before.copy(fields = listOf(title,extra.copy(position = 1)),values = before.values.filter { it.fieldId != notes.id })
        val out = merged(before,removed,before.add(field(300,"Other",position = 3)))
        assertEquals(listOf(title.id,extra.id,syncId(300)),out.active())
        assertFalse(out.values.any { it.fieldId == notes.id })
        assertTrue(conflicts(before,removed,before.renameField(notes.id,"Changed")).any { it.kind == SyncConflictKind.DELETE_EDIT && it.fieldId == notes.id })
        assertTrue(conflicts(before,removed,before.reorder(title,extra,notes)).any { it.kind == SyncConflictKind.ENTRY_ORDER })
    }

    @Test fun archiveAndConcurrentRenameOrAdditionPreserveArchivedValues() {
        val extra = field(200,"Extra")
        val a = base.field(notes.id) { it.copy(archived = true) }
        val b = base.add(extra).renameField(notes.id,"Archived notes").text(notes.id,"Edited")
        val out = merged(base,a,b)
        assertEquals(listOf(title.id,extra.id),out.active())
        val archived = out.fields.single { it.id == notes.id }
        assertTrue(archived.archived)
        assertEquals("Archived notes",archived.name)
        assertEquals("Edited",out.raw(notes).textValue)
        assertEquals(2,archived.position)
    }

    @Test fun restoreAndOtherArchivedFieldRenameKeepBothArchivesAndValues() {
        val extra = field(200,"Old",position = 2).copy(archived = true)
        val before = base.field(notes.id) { it.copy(archived = true) }.add(extra)
        val out = merged(before,before.field(notes.id) { it.copy(archived = false) },before.renameField(extra.id,"Older"))
        assertEquals(listOf(title.id,notes.id),out.active())
        assertTrue(out.fields.single { it.id == extra.id }.archived)
        assertEquals("Older",out.fields.single { it.id == extra.id }.name)
        assertEquals("Notes",out.raw(notes).textValue)
    }

    @Test fun primaryChangeAndIndependentRenameMergeButConflictingRolesDoNot() {
        val extra = field(200,"Extra"); val before = base.add(extra)
        val promoted = before.copy(fields = listOf(notes.copy(isPrimary = true,position = 0),title.copy(isPrimary = false,position = 1),extra))
        val out = merged(before,promoted,before.renameField(extra.id,"Other"))
        assertEquals(notes.id,out.fields.single { it.isPrimary }.id)
        assertEquals(listOf(notes.id,title.id,extra.id),out.active())
        assertEquals("Other",out.fields.single { it.id == extra.id }.name)
        val secondary = before.copy(collection = before.collection.copy(secondaryFieldId = notes.id))
        assertTrue(conflicts(before,promoted,secondary).any { it.target == SyncTarget.TEMPLATE && it.kind == SyncConflictKind.INVALID_COMBINATION })
        assertTrue(conflicts(before,promoted,before.field(notes.id) { it.copy(sortable = false) }).any { it.kind == SyncConflictKind.INVALID_COMBINATION })
    }

    @Test fun differentFieldReordersAndAdditionAnchoredToOldOrderRemainConflicts() {
        val x = field(200,"X"); val y = field(300,"Y",position = 3); val before = base.add(x).add(y)
        val a = before.reorder(title,x,notes,y); val b = before.reorder(title,notes,y,x)
        assertTrue(conflicts(before,a,b).any { it.kind == SyncConflictKind.ENTRY_ORDER })
        assertTrue(conflicts(before,a,before.add(field(400,"New",position = 4))).any { it.kind == SyncConflictKind.ENTRY_ORDER })
    }

    private val rating = field(500,"Rating","CHOICE")
    private val s = ChoiceOptionEntity(syncId(501),rating.id,"S","s",0)
    private val a = ChoiceOptionEntity(syncId(502),rating.id,"A","a",1)
    private fun choices() = base.add(rating).copy(choiceOptions = listOf(s,a),
        values = base.values + FieldValueEntity(card.id,rating.id,base.collection.id,choiceOptionId = a.id))
    private fun option(n: Long,label: String,position: Int) = ChoiceOptionEntity(syncId(n),rating.id,label,CollectionRules.nameKey(label),position)

    @Test fun choiceIndependentAdditionsAndRenamePreserveScaleIdentityAndExistingSelection() {
        val before = choices(); val x = option(503,"B",2); val y = option(504,"C",2)
        val left = before.copy(choiceOptions = listOf(s.copy(label = "Top",labelKey = "top"),a,x))
        val right = before.copy(choiceOptions = listOf(s,a,y))
        val out = merged(before,left,right)
        assertEquals(listOf(s.id,a.id,x.id,y.id),out.scale(rating).map { it.id })
        assertEquals(listOf("Top","A","B","C"),out.scale(rating).map { it.label })
        assertEquals(a.id,out.raw(rating).choiceOptionId)
    }

    @Test fun independentlyCreatedChoiceFieldsRetainTheirOwnOptionsAndValues() {
        val left = choices(); val other = field(600,"Status","CHOICE")
        val option = ChoiceOptionEntity(syncId(601),other.id,"Done","done",0)
        val right = base.add(other).copy(choiceOptions = listOf(option),values = base.values + FieldValueEntity(card.id,other.id,base.collection.id,choiceOptionId = option.id))
        val out = merged(base,left,right)
        assertEquals(setOf(s.id,a.id,option.id),out.choiceOptions.map { it.id }.toSet())
        assertEquals(a.id,out.raw(rating).choiceOptionId)
        assertEquals(option.id,out.raw(other).choiceOptionId)
    }

    @Test fun concurrentChoiceLabelCollisionAndLastChoiceRemovalCannotProduceInvalidScale() {
        val before = choices()
        val left = before.copy(choiceOptions = before.choiceOptions + option(503,"B",2))
        val right = before.copy(choiceOptions = before.choiceOptions + option(504,"b",2))
        assertTrue(conflicts(before,left,right).any { it.kind == SyncConflictKind.INVALID_COMBINATION && it.fieldId == rating.id })
        val removeS = before.copy(choiceOptions = listOf(a.copy(position = 0)))
        val removeA = before.copy(choiceOptions = listOf(s),values = before.values.filter { it.fieldId != rating.id })
        assertTrue(conflicts(before,removeS,removeA).any { it.kind == SyncConflictKind.INVALID_COMBINATION && it.fieldId == rating.id })
    }

    @Test fun choiceDeleteVersusRenameOrNewOptionUnderDeletedFieldConflicts() {
        val before = choices()
        val removed = before.copy(choiceOptions = listOf(a.copy(position = 0)))
        val renamed = before.copy(choiceOptions = listOf(s.copy(label = "Top",labelKey = "top"),a))
        assertTrue(conflicts(before,removed,renamed).any { it.kind == SyncConflictKind.DELETE_EDIT && it.optionId == s.id })
        val added = before.copy(choiceOptions = before.choiceOptions + option(503,"B",2))
        assertTrue(conflicts(before,base,added).any { it.kind == SyncConflictKind.INVALID_COMBINATION })
    }

    @Test fun choiceReorderAndIndependentLabelChangeKeepTheNewOrder() {
        val before = choices()
        val reordered = before.copy(choiceOptions = listOf(a.copy(position = 0),s.copy(position = 1)))
        val renamed = before.copy(choiceOptions = listOf(s,a.copy(label = "Great",labelKey = "great")))
        val out = merged(before,reordered,renamed)
        assertEquals(listOf(a.id,s.id),out.scale(rating).map { it.id })
        assertEquals("Great",out.scale(rating).first().label)
    }

    private val date = field(700,"Dates","DATE")
    private val d1 = DateEntryMetadata(syncId(701)); private val d2 = DateEntryMetadata(syncId(702))
    private val reminder = DateReminder(PartialDate.decode("@1/12/25/9/0/0"),true,0,true,null)
    private fun CollectionSnapshot.dates(vararg entries: Pair<String,DateEntryMetadata>) = value(date,
        entries.joinToString(",") { it.first }.takeIf { entries.isNotEmpty() },DateEntryMetadataCodec.encode(entries.map { it.second }))
    private fun CollectionSnapshot.dateEntries(): List<Pair<String,DateEntryMetadata>> = raw(date).let {
        it.textValue!!.split(',').zip(DateEntryMetadataCodec.decode(it.dateEntryMetadata!!))
    }

    @Test fun equalDateTokensRemainDifferentOccurrencesAndIndependentEditsMerge() {
        val before = base.add(date).dates("@1/12/25" to d1,"@1/12/25" to d2)
        val left = before.dates("@1/12/26" to d1,"@1/12/25" to d2)
        val right = before.dates("@1/12/25" to d1,"@1/12/25" to d2.copy(reminder = reminder))
        assertEquals(listOf("@1/12/26" to d1,"@1/12/25" to d2.copy(reminder = reminder)),merged(before,left,right).dateEntries())
    }

    @Test fun independentNewDateOccurrencesWithIdenticalTextKeepBothEvenInEmptySlot() {
        val before = base.add(date)
        assertEquals(listOf("2000" to d1,"2000" to d2),merged(before,before.dates("2000" to d1),before.dates("2000" to d2)).dateEntries())
    }

    @Test fun dateReorderAndOccurrenceEditPreserveSidecarAlignment() {
        val before = base.add(date).dates("@1/12/25" to d1,"@1/12/25" to d2)
        val left = before.dates("@1/12/25" to d2,"@1/12/25" to d1)
        val right = before.dates("@1/12/25" to d1.copy(reminder = reminder),"@1/12/25" to d2)
        assertEquals(listOf("@1/12/25" to d2,"@1/12/25" to d1.copy(reminder = reminder)),merged(before,left,right).dateEntries())
    }

    @Test fun dateDeletionAndIndependentOccurrenceEditMergeButDeleteEditSameOccurrenceConflicts() {
        val before = base.add(date).dates("@1/12/25" to d1,"@1/12/25" to d2)
        val left = before.dates("@1/12/25" to d2)
        val right = before.dates("@1/12/25" to d1,"@1/12/25" to d2.copy(reminder = reminder))
        assertEquals(listOf("@1/12/25" to d2.copy(reminder = reminder)),merged(before,left,right).dateEntries())
        val edited = before.dates("@1/12/25" to d1.copy(reminder = reminder),"@1/12/25" to d2)
        assertTrue(conflicts(before,left,edited).any { it.kind == SyncConflictKind.DELETE_EDIT && it.dateEntryId == d1.id })
        assertTrue(conflicts(before,left,before.dates("@1/12/25" to d2,"@1/12/25" to d1)).any { it.kind == SyncConflictKind.ENTRY_ORDER })
    }

    @Test fun simultaneousDateAndReminderChangeMayNotCreateMismatchedReminder() {
        val before = base.add(date).dates("@1/12/25" to d1)
        val right = before.dates("@1/12/25" to d1.copy(reminder = reminder))
        assertTrue(conflicts(before,before.dates("@1/12/26" to d1),right).any { it.kind == SyncConflictKind.INVALID_COMBINATION && it.dateEntryId == d1.id })
        val compatible = before.dates("@1/12/25/9" to d1)
        assertEquals(listOf("@1/12/25/9" to d1.copy(reminder = reminder)),merged(before,compatible,right).dateEntries())
    }

    @Test fun wholeDateSlotClearVersusNewEntryConflictsAndUnchangedInactiveConfigIsNotRemoved() {
        val before = base.add(date).dates("@1/12/25" to d1.copy(reminder = reminder))
        assertTrue(conflicts(before,before.dates(),before.dates("@1/12/25" to d1.copy(reminder = reminder),"2000" to d2)).any { it.fieldId == date.id })
        val inactive = before.dates("@1/12/26" to d1.copy(reminder = reminder))
        assertEquals(inactive.dateEntries(),merged(before,inactive,before.text(title.id,"New")).dateEntries())
    }

    @Test fun imageAndTagAdditionsRetainAllReferencesAndExactSpellingInDeterministicOrder() {
        val images = field(800,"Images","IMAGES"); val tags = field(900,"Tags","TAGS",3)
        val h1 = "a".repeat(64); val h2 = "b".repeat(64); val h3 = "c".repeat(64); val h4 = "d".repeat(64)
        val before = base.add(images).add(tags).value(images,h1).value(tags,"Com")
        val left = before.value(images,"$h1,$h2,$h4").value(tags,"Com\ncom")
        val right = before.value(images,"$h1,$h3,$h4").value(tags,"Com\nCaf\u00e9")
        val out = merged(before,left,right)
        assertEquals("$h1,$h2,$h3,$h4",out.raw(images).textValue)
        assertEquals(setOf(h1,h2,h3,h4),shared(out).imageHashes)
        assertEquals("Com\nCaf\u00e9\ncom",out.raw(tags).textValue)
    }

    @Test fun imageRemovalReplacementOrIncompatibleOrderingIsNotGuessed() {
        val images = field(800,"Images","IMAGES")
        val a = "a".repeat(64); val b = "b".repeat(64); val c = "c".repeat(64); val d = "d".repeat(64)
        val before = base.add(images).value(images,"$a,$b")
        assertTrue(conflicts(before,before.value(images,a),before.value(images,"$a,$b,$c")).any { it.fieldId == images.id })
        assertTrue(conflicts(before,before.value(images,"$b,$a"),before.value(images,"$a,$b,$c")).any { it.fieldId == images.id })
        assertTrue(conflicts(before,before.value(images,"$a,$b,$c,$d"),before.value(images,"$a,$b,$d,$c")).any { it.kind == SyncConflictKind.ENTRY_ORDER })
    }

    @Test fun repeatedUnidentifiedNumberPeriodAndDurationListsRemainAtomic() {
        val numbers = field(810,"Numbers","NUMBER"); val periods = field(820,"Periods","PERIOD",3); val durations = field(830,"Durations","DURATION",4)
        val before = base.add(numbers).add(periods).add(durations).copy(values = base.values + listOf(
            FieldValueEntity(card.id,numbers.id,base.collection.id,numberValue = "2/4,2/4"),FieldValueEntity(card.id,periods.id,base.collection.id,textValue = "2000:PRESENT"),FieldValueEntity(card.id,durations.id,base.collection.id,textValue = ":::::0")))
        fun numbers(raw: String) = before.copy(values = before.values.map { if (it.fieldId == numbers.id) it.copy(numberValue = raw) else it })
        assertTrue(conflicts(before,numbers("2/4,2/4,1/2"),numbers("2/4,2/4,0.5")).any { it.fieldId == numbers.id })
        assertTrue(conflicts(before,before.value(periods,"2000:PRESENT,2000:PRESENT"),before.value(periods,"2000:PRESENT,2001:PRESENT")).any { it.fieldId == periods.id })
        assertTrue(conflicts(before,before.value(durations,":::::0,:::::0"),before.value(durations,":::::0,::::60:")).any { it.fieldId == durations.id })
    }
}
