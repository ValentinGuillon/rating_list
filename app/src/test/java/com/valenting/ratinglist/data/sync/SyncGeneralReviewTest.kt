package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import org.junit.Assert.*
import org.junit.Test

class SyncGeneralReviewTest {
    private val films = syncCollection(100, 1)
    private val series = syncCollection(200, 2).rename("Series")
    private val title = films.fields[0].id
    private val notes = films.fields[1].id
    private val scope = SyncScope(syncId(1), syncId(2))
    private fun CollectionSnapshot.renameField(id: String, name: String) = copy(fields = fields.map {
        if (it.id == id) it.copy(name = name, nameKey = Rules.nameKey(name)) else it
    })
    private fun conflict(before: SyncContent, vararg branches: SyncContent): Pair<SyncPlan.Conflict,List<SyncCommit>> {
        val root = SyncCommit.create(scope, emptyList(), before)
        val commits = listOf(root) + branches.map { SyncCommit.create(scope, listOf(root.id), it) }
        return (SyncHistory.plan(scope, commits) as SyncPlan.Conflict) to commits
    }
    private fun SyncGeneralReview.select(choose: (SyncReviewItem) -> SyncReviewAlternative) =
        resolve(items.associate { it.conflict to choose(it).inputIndex })
    private fun verify(plan: SyncPlan.Conflict, commits: List<SyncCommit>, result: SyncContent) {
        val resolved = SyncHistory.resolveReviewedProfile(scope, commits, plan.conflictId, result) as SyncPlan.Ready
        assertEquals(result, resolved.commit.content)
        assertEquals(plan.tips.map { it.id }.sorted(), resolved.commit.parents)
        assertEquals(SyncCommitKind.RESOLUTION, resolved.commit.kind)
        assertEquals(resolved.commit, (SyncHistory.plan(scope, (commits + resolved.commit).reversed()) as SyncPlan.Ready).commit)
    }

    @Test fun overlappingFieldRenamesAndValueConflictsKeepCompatibleOtherFieldsAndCollections() {
        val left = films.renameField(notes,"Description A").text(title,"Title A").text(notes,"Independent note")
        val right = films.renameField(notes,"Description B").text(title,"Title B")
        val base = shared(films,series)
        val (plan,commits) = conflict(base,shared(left,series.rename("Shows")),shared(right,series.text(series.fields[0].id,"Independent show")))
        assertNull((plan as SyncPlan.Conflicted).reviewItems())
        val review = SyncGeneralReview.build(plan)!!
        assertEquals(1,review.items.size)
        assertTrue(review.items.single().completeCollection)
        assertEquals(2,review.items.single().alternatives.size)
        for (option in review.items.single().alternatives) {
            assertTrue(option.combined)
            val result = review.select { option }
            val f = result.collections.single { it.collection.id == films.collection.id }
            assertEquals(option.display.structure!!.snapshot, f.copy(collection = f.collection.copy(creationOrder = 1)))
            assertEquals("Independent note", f.values.single { it.fieldId == notes }.textValue)
            val s = result.collections.single { it.collection.id == series.collection.id }
            assertEquals("Shows",s.collection.name)
            assertEquals("Independent show",s.values.single { it.fieldId == series.fields[0].id }.textValue)
            verify(plan,commits,result)
        }
        val reversed = conflict(base,shared(right,series.text(series.fields[0].id,"Independent show")),shared(left,series.rename("Shows"))).first
        assertEquals(review.items,SyncGeneralReview.build(reversed)!!.items)
    }

    @Test fun competingOptionLabelsKeepIndependentSelectionAndCardChange() {
        val rating = FieldEntity(syncId(110),films.collection.id,"Rating","rating","CHOICE",2,true)
        val options = listOf("A","B").mapIndexed { i,label -> ChoiceOptionEntity(syncId(111L+i),rating.id,label,label.lowercase(),i) }
        val row = FieldValueEntity(films.cards.single().id,rating.id,films.collection.id,choiceOptionId = options[0].id)
        val base = films.copy(fields = films.fields+rating,choiceOptions = options,values = films.values+row)
        fun rename(name: String) = base.copy(choiceOptions = options.map { if(it.id==options[0].id) it.copy(label=name,labelKey=name.lowercase()) else it })
        val left = rename("Left").text(title,"Independent title")
        val right = rename("Right").copy(values=base.values.map { if(it.fieldId==rating.id) it.copy(choiceOptionId=options[1].id) else it })
        val (plan,commits) = conflict(shared(base),shared(left),shared(right))
        val review = SyncGeneralReview.build(plan)!!
        assertEquals(2,review.items.single().alternatives.size)
        for (option in review.items.single().alternatives) {
            assertTrue(option.combined)
            val result = review.select { option }; val s=result.collections.single()
            assertEquals("Independent title",s.values.single{it.fieldId==title}.textValue)
            assertEquals(options[1].id,s.values.single{it.fieldId==rating.id}.choiceOptionId)
            verify(plan,commits,result)
        }
    }

    @Test fun independentLastValueRemovalsOfferValidCardsAndKeepOtherEdits() {
        val extra = CardEntity(syncId(120),films.collection.id,42)
        val base = films.copy(cards=films.cards+extra,values=films.values+FieldValueEntity(extra.id,title,films.collection.id,textValue="Extra"))
        val left=base.copy(values=base.values.filterNot { it.cardId==films.cards.single().id && it.fieldId==title })
        val right=base.copy(values=base.values.filterNot { it.cardId==films.cards.single().id && it.fieldId==notes }.map { if(it.cardId==extra.id)it.copy(textValue="Edited extra")else it })
        val (plan,commits)=conflict(shared(base),shared(left),shared(right))
        val review=SyncGeneralReview.build(plan)!!
        for (option in review.items.single().alternatives) {
            val result=review.select{option};val s=result.collections.single()
            assertTrue(option.combined)
            assertEquals("Edited extra",s.values.single{it.cardId==extra.id}.textValue)
            assertEquals(1,s.values.count{it.cardId==films.cards.single().id})
            verify(plan,commits,result)
        }
    }

    @Test fun threeDeviceDeleteEditKeepCombinesSurvivingIndependentCardChanges() {
        val deleted=films.copy(cards=emptyList(),values=emptyList())
        val (plan,commits)=conflict(shared(films),shared(deleted),shared(films.text(title,"A")),shared(films.text(notes,"B")))
        val review=SyncGeneralReview.build(plan)!!
        assertEquals(2,review.items.single().alternatives.size)
        val retained=review.select { item -> item.alternatives.single { it.display.structure!!.snapshot.cards.isNotEmpty() } }
        assertEquals(setOf("A","B"),retained.collections.single().values.map{it.textValue}.toSet())
        verify(plan,commits,retained)
        val removed=review.select { item -> item.alternatives.single { it.display.structure!!.snapshot.cards.isEmpty() } }
        assertTrue(removed.collections.single().cards.isEmpty())
        verify(plan,commits,removed)
    }

    @Test fun templateDependencyFallbackWarnsAndPreservesProvenIndependentCollections() {
        val deleted=films.copy(fields=films.fields.filter{it.id!=notes},values=films.values.filter{it.fieldId!=notes})
        val right=films.text(notes,"Edited note").renameField(notes,"New notes")
        val (plan,commits)=conflict(shared(films,series),shared(deleted,series.rename("Shows")),shared(right,series.text(series.fields[0].id,"Other edit")))
        val review=SyncGeneralReview.build(plan)!!
        assertTrue(review.items.single().alternatives.any{!it.combined})
        for (option in review.items.single().alternatives) {
            val result=review.select{option}
            assertEquals("Shows",result.collections.single{it.collection.id==series.collection.id}.collection.name)
            assertEquals("Other edit",result.collections.single{it.collection.id==series.collection.id}.values.single{it.fieldId==series.fields[0].id}.textValue)
            verify(plan,commits,result)
        }
    }

    @Test fun dateOccurrenceOrderCanBeReviewedWithoutDroppingIndependentNotes() {
        val date=FieldEntity(syncId(110),films.collection.id,"Dates","dates","DATE",2,true)
        val entries=listOf(DateEntryMetadata(syncId(111)),DateEntryMetadata(syncId(112)),DateEntryMetadata(syncId(113)))
        val tokens=listOf("2001","2002","2003")
        fun row(indices:List<Int>)=FieldValueEntity(films.cards.single().id,date.id,films.collection.id,
            textValue=indices.joinToString(","){tokens[it]},dateEntryMetadata=DateEntryMetadataCodec.encode(indices.map{entries[it]}))
        val base=films.copy(fields=films.fields+date,values=films.values+row(listOf(0,1,2)))
        val left=base.copy(values=films.values+row(listOf(1,0,2))).text(notes,"Independent note")
        val right=base.copy(values=films.values+row(listOf(0,2,1)))
        val (plan,commits)=conflict(shared(base),shared(left),shared(right))
        val review=SyncGeneralReview.build(plan)!!
        assertEquals(2,review.items.single().alternatives.size)
        for(option in review.items.single().alternatives){
            assertTrue(option.combined)
            val result=review.select{option};val s=result.collections.single()
            assertEquals("Independent note",s.values.single{it.fieldId==notes}.textValue)
            assertEquals(entries.map{it.id}.toSet(),syncDateOccurrences(s.values.single{it.fieldId==date.id}).map{it.metadata.id}.toSet())
            verify(plan,commits,result)
        }
    }

    @Test fun generalOrderRequiresExplicitChoiceAndKeepsMembership() {
        val anime=syncCollection(300,3).rename("Anime")
        val extra=syncCollection(400,4).rename("New")
        fun CollectionSnapshot.at(slot:Long)=copy(collection=collection.copy(creationOrder=slot))
        val base=shared(films,series,anime)
        val left=shared(films.at(2),series.at(1),anime)
        val right=shared(films,series.at(3),anime.at(2),extra)
        val(plan,commits)=conflict(base,left,right)
        val review=SyncGeneralReview.build(plan)!!
        val order=review.items.single()
        assertEquals(SyncTarget.ORDER,order.conflict.target)
        assertTrue(order.alternatives.size>=2)
        for(option in order.alternatives){
            val result=review.select{option}
            assertEquals(setOf(films.collection.id,series.collection.id,anime.collection.id,extra.collection.id),result.collections.map{it.collection.id}.toSet())
            assertEquals(4,result.collections.map{it.collection.creationOrder}.distinct().size)
            verify(plan,commits,result)
        }
        assertTrue(runCatching{review.resolve(emptyMap())}.exceptionOrNull() is SyncResolutionInvalid)
        assertTrue(runCatching{review.resolve(mapOf(order.conflict to 999))}.exceptionOrNull() is SyncResolutionInvalid)
    }

    @Test fun conflictingResolutionsCanBeReviewedWithoutInventingACommonBase() {
        val (original,history)=conflict(shared(films,series),shared(films.text(title,"A"),series),shared(films.text(title,"B"),series))
        val x=(SyncHistory.resolveReviewedProfile(scope,history,original.conflictId,shared(films.text(title,"A"),series)) as SyncPlan.Ready).commit
        val y=(SyncHistory.resolveReviewedProfile(scope,history,original.conflictId,shared(films.text(title,"B"),series)) as SyncPlan.Ready).commit
        val all=history+listOf(x,y)
        val plan=SyncHistory.plan(scope,all) as SyncPlan.CausalConflict
        val review=SyncGeneralReview.build(plan)!!
        val item=review.items.single()
        assertFalse(item.baseKnown)
        assertNull(item.before.structure)
        assertTrue(item.alternatives.all{!it.combined})
        assertEquals(2,item.alternatives.size)
        for(option in item.alternatives){
            val result=review.select{option}
            assertEquals(series,result.collections.single{it.collection.id==series.collection.id})
            verify(plan,all,result)
        }
    }

    @Test fun nestedConflictReviewIncludesEntireFrontierAndRequiresExplicitOtherVersionChoice() {
        val root=SyncCommit.create(scope,emptyList(),shared(films,series))
        fun edit(parent:SyncCommit,content:SyncContent)=SyncCommit.create(scope,listOf(parent.id),content)
        val a=edit(root,shared(films.text(title,"A"),series))
        val x=edit(a,shared(films.text(title,"X"),series))
        val y=edit(a,shared(films.text(title,"Y"),series))
        val z=edit(root,shared(films,series.rename("Other")))
        val history=listOf(root,a,x,y,z)
        val plan=SyncHistory.plan(scope,history) as SyncPlan.Conflicted
        assertFalse(plan.directInputs)
        val review=SyncGeneralReview.build(plan)!!
        assertEquals(2,review.items.size)
        assertTrue(review.items.all{!it.baseKnown})
        val result=review.select { item ->
            if(item.conflict.collectionId==series.collection.id) item.alternatives.single{it.display.raw=="Other"}
            else item.alternatives.single{it.display.structure!!.snapshot.values.any{v->v.textValue=="Y"}}
        }
        assertEquals("Other",result.collections.single{it.collection.id==series.collection.id}.collection.name)
        assertEquals("Y",result.collections.single{it.collection.id==films.collection.id}.values.single{it.fieldId==title}.textValue)
        verify(plan,history,result)
    }

    @Test fun distinctOrderSlotsWithSameRelativeOrderStillRequireExplicitResolution() {
        val base=shared(films,series)
        fun CollectionSnapshot.at(slot:Long)=copy(collection=collection.copy(creationOrder=slot))
        val (plan,commits)=conflict(base,shared(films.at(3),series.at(4)),shared(films.at(5),series.at(6)))
        val review=SyncGeneralReview.build(plan)!!
        val order=review.items.single()
        assertEquals(SyncTarget.ORDER,order.conflict.target)
        assertEquals(1,order.alternatives.size)
        val result=review.select{it.alternatives.single()}
        assertEquals(listOf(films.collection.id,series.collection.id),result.collections.sortedBy{it.collection.creationOrder}.map{it.collection.id})
        verify(plan,commits,result)
    }

}
