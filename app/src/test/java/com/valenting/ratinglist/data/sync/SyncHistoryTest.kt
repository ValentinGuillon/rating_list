package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.local.FieldEntity
import com.valenting.ratinglist.data.local.FieldValueEntity
import org.junit.Assert.*
import org.junit.Test

class SyncHistoryTest {
    private val scope = SyncScope(syncId(1),syncId(2))
    private val base = syncCollection()
    private val root = SyncCommit.create(scope,emptyList(),shared(base))
    private val title = base.fields[0].id
    private val notes = base.fields[1].id
    private fun commit(content: SyncContent,vararg parents: SyncCommit) = SyncCommit.create(scope,parents.map { it.id },content)
    private fun plan(vararg commits: SyncCommit) = SyncHistory.plan(scope,commits.toList())
    private fun ready(plan: SyncPlan) = plan as SyncPlan.Ready
    private fun blocked(plan: SyncPlan,reason: SyncBlock) = assertEquals(SyncPlan.Blocked(reason),plan)

    @Test fun commitIdentityCanonicalAndIndependentOfOrderingOrDuplicateParents() {
        val a = commit(shared(base.text(title,"A")),root)
        val b = commit(shared(base.text(notes,"B")),root)
        val content = shared(base.text(title,"A").text(notes,"B"))
        val one = commit(content,a,b)
        val two = commit(content,b,a,b)
        assertEquals(one,two)
        assertEquals(one.id,two.id)
        assertNotEquals(a.id,b.id)
        assertNotEquals(root.id,commit(root.content,root).id)
        assertEquals(2,SyncCommit.VERSION)
        assertEquals(SyncCommitKind.MERGE,one.kind)
    }

    @Test fun independentMergeConvergesAcrossDeliveryOrderAndRetry() {
        val a = commit(shared(base.text(title,"A")),root)
        val b = commit(shared(base.text(notes,"B")),root)
        val c = commit(shared(base.rename("Series")),root)
        val history = listOf(root,a,b,c)
        val merge = ready(SyncHistory.plan(scope,history))
        assertTrue(merge.newCommit)
        assertEquals(shared(base.rename("Series").text(title,"A").text(notes,"B")),merge.commit.content)
        assertEquals(listOf(a.id,b.id,c.id).sorted(),merge.commit.parents)
        for (order in permutations(history)) {
            assertEquals(merge,SyncHistory.plan(scope,order + a + root))
            assertEquals(SyncPlan.Ready(merge.commit,false),SyncHistory.plan(scope,order + merge.commit + b))
        }
    }

    @Test fun knownDeletionIsNotResurrectedByStaleReplicaOrRepeatedListing() {
        val deleted = commit(shared(),root)
        assertEquals(SyncPlan.Ready(deleted,false),plan(deleted,root,root))
        assertEquals(SyncPlan.Ready(deleted,false),plan(root,deleted,deleted))
    }

    @Test fun deletionAndIndependentNewCardInOtherCollectionRetainBothChanges() {
        val another = syncCollection(300,2)
        val before = commit(shared(base,another),root)
        val a = commit(shared(another),before)
        val b = commit(shared(base,another.text(another.fields[0].id,"Edited")),before)
        assertEquals(shared(another.text(another.fields[0].id,"Edited")),ready(plan(a,b,root,before)).commit.content)
    }

    @Test fun conflictKeepsAllTipsAndResolutionCanBecomeCausalSuccessor() {
        val a = commit(shared(base.text(title,"A")),root)
        val b = commit(shared(base.text(title,"B")),root)
        val result = plan(b,root,a) as SyncPlan.Conflicted
        assertEquals(listOf(root),result.base.frontier)
        assertEquals(root.content,result.base.content)
        assertEquals(setOf(a,b),result.tips.toSet())
        assertEquals(1,result.conflicts.size)
        // The supplied candidate represents an explicitly reviewed complete
        // profile, not an automatic winner or a live UI action.
        val resolution = ready(SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b),result.conflictId,a.content))
        assertTrue(resolution.newCommit)
        val resolved = resolution.commit
        assertEquals(SyncCommitKind.RESOLUTION,resolved.kind)
        assertEquals(result.conflictId,resolved.resolutionOf)
        assertEquals(SyncPlan.Ready(resolved,false),plan(a,root,resolved,b,b))
    }

    @Test fun independentlyDifferentResolutionsDoNotPickAWinner() {
        val a = commit(shared(base.text(title,"A")),root)
        val b = commit(shared(base.text(title,"B")),root)
        val conflict = plan(root,a,b) as SyncPlan.Conflict
        val x = ready(SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b),conflict.conflictId,a.content)).commit
        val y = ready(SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b),conflict.conflictId,b.content)).commit
        val competing = plan(root,a,b,x,y) as SyncPlan.CausalConflict
        assertEquals(SyncCausalIssue.AMBIGUOUS_BASE,competing.reason)
        assertEquals(setOf(a,b),competing.baseCommits.toSet())
        assertEquals(setOf(x,y),competing.tips.toSet())
        val settled = ready(SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b,x,y),competing.conflictId,a.content)).commit
        assertEquals(SyncPlan.Ready(settled,false),plan(root,a,b,x,y,settled))
    }

    @Test fun missingOrIncompleteHistoryFailsClosed() {
        val a = commit(shared(base.text(title,"A")),root)
        blocked(plan(),SyncBlock.NO_HISTORY)
        blocked(plan(a),SyncBlock.MISSING_HISTORY)
        blocked(SyncHistory.plan(scope,listOf(root),setOf(a.id)),SyncBlock.MISSING_HISTORY)
        blocked(SyncHistory.plan(scope,emptyList(),setOf(root.id)),SyncBlock.MISSING_HISTORY)
        assertEquals(SyncPlan.Ready(a,false),SyncHistory.plan(scope,listOf(root,a),setOf(root.id,a.id)))
    }

    @Test fun separateEpochsProfilesAndRootsNeverJoinBySimilarity() {
        val other = SyncCommit.create(scope.copy(epochId = syncId(9)),emptyList(),root.content)
        blocked(plan(root,other),SyncBlock.WRONG_SCOPE)
        val anotherProfile = SyncCommit.create(scope.copy(profileId = syncId(9)),emptyList(),root.content)
        blocked(plan(root,anotherProfile),SyncBlock.WRONG_SCOPE)
        val competingRoot = SyncCommit.create(scope,emptyList(),shared(base.rename("Other")))
        blocked(plan(root,competingRoot),SyncBlock.MULTIPLE_ROOTS)
    }

    @Test fun partialSharedAncestryPreservesReversionBeforeCombiningIndependentBranch() {
        val intermediate = commit(shared(base.text(title,"A")),root)
        val reverted = commit(root.content,intermediate)
        val extended = commit(shared(base.text(title,"A").text(notes,"B")),intermediate)
        val other = commit(shared(base.rename("Series")),root)
        val history = listOf(root,intermediate,reverted,extended,other)
        val merged = ready(SyncHistory.plan(scope,history))
        assertEquals(shared(base.text(notes,"B").rename("Series")),merged.commit.content)
        for (order in permutations(history)) assertEquals(merged,SyncHistory.plan(scope,order))
        assertEquals(SyncPlan.Ready(merged.commit,false),SyncHistory.plan(scope,history + merged.commit))
    }

    @Test fun existingFieldTypeCannotBeReinterpretedInSharedHistory() {
        val changed = base.copy(fields = base.fields.map { if (it.id == title) it.copy(type = "LONG_TEXT") else it })
        blocked(plan(root,commit(shared(changed),root)),SyncBlock.CHANGED_IDENTITY)
    }

    @Test fun ordinaryDescendantCannotRestorePermanentlyDeletedIds() {
        val deleted = commit(shared(),root)
        val restoredWithoutNewEpoch = commit(root.content,deleted)
        blocked(plan(root,deleted,restoredWithoutNewEpoch),SyncBlock.REINTRODUCED_ID)
        val edited = commit(shared(base.text(title,"A")),root)
        // A genuine conflict resolution can choose a still-existing alternative.
        val conflict = plan(root,deleted,edited) as SyncPlan.Conflict
        val resolution = ready(SyncHistory.resolveReviewedProfile(scope,listOf(root,deleted,edited),conflict.conflictId,edited.content)).commit
        assertEquals(SyncPlan.Ready(resolution,false),plan(root,deleted,edited,resolution))
    }

    @Test fun clearingAndRefillingAValueIsNotReusingAnEntityId() {
        val cleared = commit(shared(base.text(notes,null)),root)
        val refilled = commit(shared(base.text(notes,"Refilled")),cleared)
        assertEquals(SyncPlan.Ready(refilled,false),plan(root,cleared,refilled))
    }

    @Test fun equalContentFromDifferentMergeHistoriesAcknowledgesBothFrontiers() {
        val a = commit(shared(base.text(title,"A")),root)
        val b = commit(shared(base.text(notes,"B")),root)
        val c = commit(shared(base.rename("Series")),root)
        val ab = ready(plan(root,a,b)).commit
        val sequential = ready(plan(root,a,b,c,ab)).commit
        val simultaneous = ready(plan(root,a,b,c)).commit
        assertNotEquals(sequential.id,simultaneous.id)
        assertEquals(sequential.content,simultaneous.content)
        val history = listOf(root,a,b,c,ab,sequential,simultaneous)
        val joined = ready(SyncHistory.plan(scope,history))
        assertEquals(sequential.content,joined.commit.content)
        assertEquals(listOf(sequential.id,simultaneous.id).sorted(),joined.commit.parents)
        assertEquals(SyncPlan.Ready(joined.commit,false),SyncHistory.plan(scope,history + joined.commit))
    }

    @Test fun unresolvedImageConflictRetainsEveryAlternativeReference() {
        val image = FieldEntity(syncId(199),base.collection.id,"Images","images","IMAGES",2,true)
        val row = FieldValueEntity(base.cards.single().id,image.id,base.collection.id,textValue = "a".repeat(64))
        val before = base.copy(fields = base.fields + image,values = base.values + row)
        val first = commit(shared(before),root)
        fun replace(hash: String) = shared(before.copy(values = before.values.map { if (it == row) it.copy(textValue = hash) else it }))
        val a = commit(replace("b".repeat(64)),first)
        val b = commit(replace("c".repeat(64)),first)
        val result = plan(root,first,a,b) as SyncPlan.Conflicted
        assertEquals(setOf("a".repeat(64),"b".repeat(64),"c".repeat(64)),result.requiredImageHashes)
        assertEquals(setOf(a,b),result.tips.toSet())
    }

    private fun <T> permutations(values: List<T>): List<List<T>> = if (values.isEmpty()) listOf(emptyList()) else
        values.indices.flatMap { i -> permutations(values.filterIndexed { j,_ -> i != j }).map { listOf(values[i]) + it } }
}
