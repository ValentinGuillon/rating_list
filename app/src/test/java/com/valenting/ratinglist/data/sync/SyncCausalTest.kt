package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncCausalTest {
    private val scope = SyncScope(syncId(1),syncId(2))
    private val base = syncCollection()
    private val title = base.fields[0].id
    private val notes = base.fields[1].id
    private val root = SyncCommit.create(scope,emptyList(),shared(base))
    private fun edit(parent: SyncCommit, content: SyncContent) = SyncCommit.create(scope,listOf(parent.id),content)
    private fun plan(vararg commits: SyncCommit) = SyncHistory.plan(scope,commits.toList())
    private fun merged(vararg commits: SyncCommit) = (plan(*commits) as SyncPlan.Ready).commit
    private fun blocked(reason: SyncBlock,vararg commits: SyncCommit) = assertEquals(SyncPlan.Blocked(reason),plan(*commits))

    @Test fun threeDevicesSharingPartOfHistoryKeepLaterEdits() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(notes,"B")))
        val ab = merged(root,a,b)
        val a2 = edit(ab,shared(base.text(notes,"B"))) // Revert title, AFTER seeing AB.
        val b2 = edit(ab,shared(base.text(title,"A").text(notes,"B2")))
        val c = edit(root,shared(base.rename("Series")))
        val history = listOf(root,a,b,ab,a2,b2,c)
        val expected = (SyncHistory.plan(scope,history) as SyncPlan.Ready).commit
        assertEquals(shared(base.rename("Series").text(notes,"B2")),expected.content)
        repeat(30) { seed -> assertEquals(SyncPlan.Ready(expected,true),SyncHistory.plan(scope,history.shuffled(kotlin.random.Random(seed)) + ab)) }
        assertEquals(SyncPlan.Ready(expected,false),SyncHistory.plan(scope,history + expected))
    }

    @Test fun sharedIdenticalEditIsNotResurrectedByFlatteningMergeParents() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(title,"A").text(notes,"B")))
        val ab = merged(root,a,b)
        val reverted = edit(a,root.content)
        val result = merged(root,a,b,ab,reverted)
        assertEquals(shared(base.text(notes,"B")),result.content)
    }

    @Test fun verifiedEquivalentJoinsProvideSafeMultiAncestorBase() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(notes,"B")))
        val c = edit(root,shared(base.rename("Series")))
        val ab = merged(root,a,b)
        val first = merged(root,a,b,c,ab)
        val second = merged(root,a,b,c)
        assertNotEquals(first.id,second.id)
        assertEquals(first.content,second.content)
        val x = edit(first,shared(base.rename("Series").text(notes,"B")))
        val y = edit(second,shared(base.rename("Series").text(title,"A").text(notes,"Y")))
        val history = listOf(root,a,b,c,ab,first,second,x,y)
        val result = SyncHistory.plan(scope,history) as SyncPlan.Ready
        assertEquals(shared(base.rename("Series").text(notes,"Y")),result.commit.content)
        repeat(20) { assertEquals(result,SyncHistory.plan(scope,history.shuffled(kotlin.random.Random(it)))) }
        assertEquals(SyncPlan.Ready(result.commit,false),SyncHistory.plan(scope,history + result.commit))
    }

    @Test fun mergeableCommonAncestorsWithoutEquivalentJoinWitnessDoNotAuthorizeVirtualBase() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(notes,"B")))
        val a2 = edit(a,shared(base.text(title,"A2")))
        val b2 = edit(b,shared(base.text(notes,"B2")))
        val x = merged(root,a,b,a2)
        val y = merged(root,a,b,b2)
        val result = plan(root,a,b,a2,b2,x,y) as SyncPlan.CausalConflict
        assertEquals(SyncCausalIssue.AMBIGUOUS_BASE,result.reason)
        assertEquals(setOf(a,b),result.baseCommits.toSet())
        assertEquals(setOf(x,y),result.tips.toSet())
    }

    @Test fun connectedOverlapWithoutSafePartitionRetainsAllTips() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(notes,"B")))
        val c = edit(root,shared(base.rename("C")))
        val ab = merged(root,a,b); val ac = merged(root,a,c); val bc = merged(root,b,c)
        val x = edit(ab,shared(base.text(notes,"B")))
        val y = edit(ac,shared(base.rename("C").text(title,"Y")))
        val z = edit(bc,shared(base.rename("C").text(notes,"Z")))
        val history = listOf(root,a,b,c,ab,ac,bc,x,y,z)
        val result = SyncHistory.plan(scope,history) as SyncPlan.CausalConflict
        assertEquals(SyncCausalIssue.OVERLAPPING_BRANCHES,result.reason)
        assertEquals(setOf(x,y,z),result.tips.toSet())
        assertEquals(listOf(root),result.baseCommits)
        assertEquals(result,SyncHistory.plan(scope,history.reversed()))
    }

    @Test fun nestedConflictRetainsSpecificBaseAndEntireObservedFrontier() {
        val a = edit(root,shared(base.text(title,"A")))
        val x = edit(a,shared(base.text(title,"X")))
        val y = edit(a,shared(base.text(title,"Y")))
        val z = edit(root,shared(base.rename("Other")))
        val history = listOf(root,a,x,y,z)
        val result = SyncHistory.plan(scope,history) as SyncPlan.Conflicted
        assertEquals(listOf(a),result.base.frontier)
        assertEquals(setOf(x,y),result.involvedTips.toSet())
        assertEquals(setOf(x,y,z),result.tips.toSet())
        assertEquals(title,result.conflicts.single().fieldId)
        assertEquals(result,SyncHistory.plan(scope,history.reversed() + x))
    }

    @Test fun fakeAutomaticMergeCannotDiscardCompatibleChangesEvenIfNotATip() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(notes,"B")))
        val bad = SyncCommit.create(scope,listOf(a.id,b.id),a.content)
        blocked(SyncBlock.INVALID_MERGE,root,a,b,bad)
        blocked(SyncBlock.INVALID_MERGE,root,a,b,bad,edit(bad,shared(base.rename("Hidden"))))
    }

    @Test fun automaticMergeCannotChooseAnUnresolvedAlternative() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(title,"B")))
        val bad = SyncCommit.create(scope,listOf(a.id,b.id),a.content)
        blocked(SyncBlock.INVALID_MERGE,root,a,b,bad)
    }

    @Test fun explicitResolutionMustReferToExactConflictingFrontier() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(title,"B")))
        val conflict = plan(root,a,b) as SyncPlan.Conflict
        val stale = SyncCommit.create(scope,listOf(a.id,b.id),a.content,SyncCommitKind.RESOLUTION,"0".repeat(64))
        blocked(SyncBlock.INVALID_RESOLUTION,root,a,b,stale)
        val c = edit(root,shared(base.text(notes,"C")))
        assertEquals(SyncPlan.Blocked(SyncBlock.STALE_CONFLICT),SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b,c),conflict.conflictId,a.content))
        assertEquals(SyncPlan.Blocked(SyncBlock.MISSING_HISTORY),SyncHistory.resolveReviewedProfile(scope,listOf(a,b),conflict.conflictId,a.content))
        val current = plan(root,a,b,c) as SyncPlan.Conflict
        assertNotEquals(conflict.conflictId,current.conflictId)
        val reviewed = shared(base.text(title,"A").text(notes,"C"))
        val done = SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b,c),current.conflictId,reviewed) as SyncPlan.Ready
        assertEquals(reviewed,done.commit.content)
        assertEquals(current.conflictId,done.commit.resolutionOf)
        assertEquals(SyncPlan.Ready(done.commit,false),plan(root,a,b,c,done.commit))
    }

    @Test fun resolutionCannotOverrideFrontierWhichAlreadyMerges() {
        val a = edit(root,shared(base.text(title,"A")))
        val b = edit(root,shared(base.text(notes,"B")))
        val id = conflictIdentity(scope,listOf(a.id,b.id))
        val fake = SyncCommit.create(scope,listOf(a.id,b.id),a.content,SyncCommitKind.RESOLUTION,id)
        blocked(SyncBlock.INVALID_RESOLUTION,root,a,b,fake)
        assertEquals(SyncPlan.Blocked(SyncBlock.STALE_CONFLICT),SyncHistory.resolveReviewedProfile(scope,listOf(root,a,b),id,a.content))
    }

    @Test fun redundantAncestorCannotServeAsParentToReintroduceDeletedEntity() {
        val deleted = edit(root,shared())
        val stale = SyncCommit.create(scope,listOf(root.id,deleted.id),root.content)
        blocked(SyncBlock.REDUNDANT_PARENT,root,deleted,stale)
    }

    @Test fun resolutionCannotReintroduceEntityAbsentFromAllCurrentTips() {
        val second = syncCollection(300,2)
        val initial = edit(root,shared(base,second))
        val deleted = edit(initial,shared(base))
        val a = edit(deleted,shared(base.text(title,"A")))
        val b = edit(deleted,shared(base.text(title,"B")))
        val history = listOf(root,initial,deleted,a,b)
        val conflict = SyncHistory.plan(scope,history) as SyncPlan.Conflict
        assertEquals(SyncPlan.Blocked(SyncBlock.REINTRODUCED_ID),SyncHistory.resolveReviewedProfile(scope,history,conflict.conflictId,shared(base,second)))
    }

    @Test fun deletionOfPreviouslySharedAdditionSurvivesStaleCopyAndOfflineEdit() {
        val added = syncCollection(300,2)
        val a = edit(root,shared(base,added))
        val deleted = edit(a,shared(base))
        val b = edit(a,shared(base.text(notes,"B"),added))
        val c = edit(root,shared(base.rename("Series")))
        val result = merged(root,a,deleted,b,c)
        assertEquals(shared(base.rename("Series").text(notes,"B")),result.content)
        assertEquals(SyncPlan.Ready(result,false),plan(root,a,deleted,b,c,result))
    }

    @Test fun unrelatedCreationsWithSameEntityIdCannotResurrectDeletedObject() {
        val added = syncCollection(300,2)
        val a = edit(root,shared(base,added))
        val b = edit(root,shared(base.rename("Other"),added))
        val deleted = edit(a,root.content)
        blocked(SyncBlock.AMBIGUOUS_ID_ORIGIN,root,a,b,deleted)
        blocked(SyncBlock.AMBIGUOUS_ID_ORIGIN,deleted,b,a,root)
        // Repeated upload of exactly the same creation is still idempotent.
        assertEquals(SyncPlan.Ready(a,false),plan(root,a,a))
    }

    @Test fun graphLimitsBlockWithoutSelectingAnyWinner() {
        val tips = (0..SyncGraph.MAX_FRONTIER).map { edit(root,shared(base.rename("Branch $it"))) }
        assertEquals(SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED),SyncHistory.plan(scope,listOf(root)+tips))
        assertEquals(SyncPlan.Blocked(SyncBlock.LIMIT_EXCEEDED),SyncHistory.plan(scope,List(SyncGraph.MAX_OBSERVATIONS+1) { root }))
    }
}
