package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.*
import org.junit.Assert.*
import org.junit.Test

class SyncOrderReviewTest {
    private val films = syncCollection(100, 2)
    private val series = syncCollection(200, 8).rename("Series")
    private val anime = syncCollection(300, 11).rename("Anime")
    private val archive = syncCollection(400, 5).rename("Archived").let { it.copy(collection = it.collection.copy(archived = true)) }
    private val base = shared(films, series, anime, archive)
    private val a = films.collection.id; private val b = series.collection.id; private val c = anime.collection.id
    private val scope = SyncScope(syncId(1), syncId(2))
    private fun SyncContent.orderedIds() = collections.filterNot { it.collection.archived }.sortedBy { it.collection.creationOrder }.map { it.collection.id }
    private fun SyncContent.reorder(ids: List<String>): SyncContent {
        val slots = collections.filterNot { it.collection.archived }.map { it.collection.creationOrder }.sorted()
        val positions = ids.zip(slots).toMap()
        return SyncContent.capture(collections.map { s -> positions[s.collection.id]?.let { s.copy(collection = s.collection.copy(creationOrder = it)) } ?: s })
    }
    private fun SyncContent.edit(id: String, edit: (CollectionSnapshot) -> CollectionSnapshot) = SyncContent.capture(collections.map { if (it.collection.id == id) edit(it) else it })
    private fun conflict(before: SyncContent, vararg branches: SyncContent): SyncPlan.Conflicted {
        val root = SyncCommit.create(scope, emptyList(), before)
        val commits = branches.map { SyncCommit.create(scope, listOf(root.id), it) }
        return SyncHistory.plan(scope, listOf(root) + commits) as SyncPlan.Conflicted
    }
    private fun resolve(plan: SyncPlan.Conflicted, choice: SyncReviewAlternative): SyncContent =
        (SyncMerge.mergeReviewed(plan.base.content, plan.tips.map { it.content },
            mapOf(plan.reviewItems()!!.single().conflict to choice.inputIndex)) as SyncMergeResult.Merged).content

    @Test fun collectionOrdersRetainAllCompatibleEditsAndExactArchivedSlots() {
        val leftOrder = listOf(b,a,c); val rightOrder = listOf(a,c,b)
        val left = base.reorder(leftOrder).edit(a) { it.rename("Cinema") }
        val right = base.reorder(rightOrder).edit(b) { it.text(series.fields[0].id, "Independent title") }
            .edit(archive.collection.id) { it.rename("Archive renamed") }
        val plan = conflict(base,left,right)
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.ORDER,item.conflict.target)
        assertEquals(listOf("Films","Series","Anime"),item.before.orderedLabels)
        assertEquals(setOf(leftOrder,rightOrder),item.alternatives.map { resolve(plan,it).orderedIds() }.toSet())
        assertEquals(plan.reviewItems(),conflict(base,right,left).reviewItems())
        for (choice in item.alternatives) {
            val result = resolve(plan,choice)
            assertEquals(choice.display.orderedLabels,result.collections.filterNot { it.collection.archived }.sortedBy { it.collection.creationOrder }.map { it.collection.name })
            assertEquals("Cinema",result.collections.single { it.collection.id == a }.collection.name)
            assertEquals("Independent title",result.collections.single { it.collection.id == b }.values.single { it.fieldId == series.fields[0].id }.textValue)
            assertEquals(archive.rename("Archive renamed"),result.collections.single { it.collection.id == archive.collection.id })
            assertEquals(listOf(2L,8L,11L),result.collections.filterNot { it.collection.archived }.map { it.collection.creationOrder }.sorted())
        }
    }

    @Test fun threeDistinctOrdersAreAllOfferedAndUnchangedInputIsNotSelectable() {
        val left = base.reorder(listOf(b,a,c)); val right = base.reorder(listOf(a,c,b)); val third = base.reorder(listOf(c,b,a))
        val unchanged = base.edit(a) { it.rename("Cinema") }
        val plan = conflict(base,left,right,third,unchanged)
        val item = plan.reviewItems()!!.single()
        assertEquals(3,item.alternatives.size)
        val unselected = plan.tips.indexOfFirst { it.content.orderedIds() == base.orderedIds() }
        assertTrue(runCatching { SyncMerge.mergeReviewed(plan.base.content,plan.tips.map { it.content },mapOf(item.conflict to unselected)) }.exceptionOrNull() is SyncResolutionInvalid)
        for (choice in item.alternatives) assertEquals("Cinema",resolve(plan,choice).collections.single { it.collection.id == a }.collection.name)
    }

    @Test fun collectionOrderRefusesChangedMembershipArchiveGroupsAndDuplicateNames() {
        val left = base.reorder(listOf(b,a,c)); val right = base.reorder(listOf(a,c,b))
        assertNull(conflict(base,left,SyncContent.capture(right.collections + syncCollection(500,20).rename("New"))).reviewItems())
        assertNull(conflict(base,left,right.edit(c) { it.copy(collection = it.collection.copy(archived = true)) }).reviewItems())
        assertNull(conflict(base,left,right.edit(archive.collection.id) { it.copy(collection = it.collection.copy(creationOrder = 20)) }).reviewItems())
        assertNull(conflict(base,left,right.edit(c) { it.rename("Films") }).reviewItems())
        val duplicate = base.edit(c) { it.rename("Films") }
        assertNull(conflict(duplicate,duplicate.reorder(listOf(b,a,c)),duplicate.reorder(listOf(a,c,b))).reviewItems())
    }

    @Test fun disjointPositionCollisionsBecomeOneReviewAndForgedSecondaryKeyIsRejected() {
        val plan = conflict(base,base.reorder(listOf(b,a,c)),base.reorder(listOf(a,c,b)))
        val item = plan.reviewItems()!!.single()
        val fake = item.conflict.copy(collectionId = syncId(900))
        assertTrue(runCatching { SyncMerge.mergeReviewed(plan.base.content,plan.tips.map { it.content },mapOf(fake to item.alternatives.first().inputIndex)) }.exceptionOrNull() is SyncResolutionInvalid)
    }

    private val rating = FieldEntity(syncId(110),a,"Rating","rating","CHOICE",2,true)
    private val opts = listOf("A","B","C","D").mapIndexed { i,label -> ChoiceOptionEntity(syncId(111L+i),rating.id,label,label.lowercase(),i) }
    private val scaleBase = films.copy(fields = films.fields + rating, choiceOptions = opts,
        values = films.values + FieldValueEntity(films.cards.single().id,rating.id,a,choiceOptionId = opts[1].id))
    private fun CollectionSnapshot.scaleOrder() = choiceOptions.filter { it.fieldId == rating.id }.sortedBy { it.position }.map { it.id }
    private fun CollectionSnapshot.scale(indices: List<Int>): CollectionSnapshot {
        val positions = indices.mapIndexed { pos,i -> opts[i].id to pos }.toMap()
        return copy(choiceOptions = choiceOptions.map { o -> positions[o.id]?.let { o.copy(position = it) } ?: o })
    }

    @Test fun competingChoiceOrdersRetainIndependentRenameSelectionAndOtherCardEdits() {
        val left = scaleBase.scale(listOf(1,0,2,3)).let { s -> s.copy(choiceOptions = s.choiceOptions.map { if (it.id == opts[0].id) it.copy(label = "Top",labelKey = "top") else it }) }
        val right = scaleBase.scale(listOf(0,2,1,3)).text(films.fields[0].id,"Edited title").let { s ->
            s.copy(values = s.values.map { if (it.fieldId == rating.id) it.copy(choiceOptionId = opts[3].id) else it }) }
        val plan = conflict(shared(scaleBase),shared(left),shared(right))
        val item = plan.reviewItems()!!.single()
        assertEquals(SyncTarget.FIELD,item.conflict.target); assertEquals(rating.id,item.conflict.fieldId)
        assertEquals(listOf("A","B","C","D"),item.before.orderedLabels)
        assertEquals(setOf(left.scaleOrder(),right.scaleOrder()),item.alternatives.map { resolve(plan,it).collections.single().scaleOrder() }.toSet())
        for (choice in item.alternatives) {
            val result = resolve(plan,choice).collections.single()
            assertEquals(choice.display.orderedLabels,result.choiceOptions.sortedBy { it.position }.map { it.label })
            assertEquals("Top",result.choiceOptions.single { it.id == opts[0].id }.label)
            assertEquals(opts[3].id,result.values.single { it.fieldId == rating.id }.choiceOptionId)
            assertEquals("Edited title",result.values.single { it.fieldId == films.fields[0].id }.textValue)
            assertEquals(scaleBase.cards,result.cards)
        }
    }

    @Test fun choiceOrderPreservesCompatibleTemplateRoleAndIndependentOtherCollectionConflict() {
        val left = scaleBase.scale(listOf(1,0,2,3)).let { it.copy(collection = it.collection.copy(secondaryFieldId = rating.id)) }
        val right = scaleBase.scale(listOf(0,2,1,3))
        val plan = conflict(shared(scaleBase,series),shared(left,series.rename("Left")),shared(right,series.rename("Right")))
        val items = plan.reviewItems()!!
        assertEquals(2,items.size)
        val order = items.single { it.conflict.target == SyncTarget.FIELD }
        val name = items.single { it.conflict.target == SyncTarget.NAME }
        val result = (SyncMerge.mergeReviewed(plan.base.content,plan.tips.map { it.content },mapOf(order.conflict to order.alternatives.first().inputIndex,
            name.conflict to name.alternatives.single { it.display.raw == "Right" }.inputIndex)) as SyncMergeResult.Merged).content
        assertEquals(rating.id,result.collections.single { it.collection.id == a }.collection.secondaryFieldId)
        assertEquals("Right",result.collections.single { it.collection.id == b }.collection.name)
    }

    @Test fun choiceOrderRefusesChangedMembershipConflictingLabelsAndAmbiguousFieldContext() {
        val left = scaleBase.scale(listOf(1,0,2,3)); val right = scaleBase.scale(listOf(0,2,1,3))
        val added = right.copy(choiceOptions = right.choiceOptions + ChoiceOptionEntity(syncId(116),rating.id,"E","e",4))
        assertNull(conflict(shared(scaleBase),shared(left),shared(added)).reviewItems())
        fun CollectionSnapshot.renameOption(name: String) = copy(choiceOptions = choiceOptions.map { if (it.id == opts[0].id) it.copy(label = name,labelKey = name.lowercase()) else it })
        assertNull(conflict(shared(scaleBase),shared(left.renameOption("X")),shared(right.renameOption("Y"))).reviewItems())
        val duplicate = rating.copy(id = syncId(120),position = 3)
        fun CollectionSnapshot.duplicateField() = copy(fields = fields + duplicate,choiceOptions = choiceOptions + ChoiceOptionEntity(syncId(121),duplicate.id,"X","x",0))
        assertNull(conflict(shared(scaleBase.duplicateField()),shared(left.duplicateField()),shared(right.duplicateField())).reviewItems())
    }

    @Test fun compatibleSingleChoiceOrderStillMergesAutomatically() {
        val left = scaleBase.scale(listOf(1,0,2,3)); val right = scaleBase.text(films.fields[0].id,"Edited title")
        val result = (SyncMerge.merge(shared(scaleBase),listOf(shared(left),shared(right))) as SyncMergeResult.Merged).content.collections.single()
        assertEquals(left.scaleOrder(),result.scaleOrder())
        assertEquals("Edited title",result.values.single { it.fieldId == films.fields[0].id }.textValue)
    }
}
