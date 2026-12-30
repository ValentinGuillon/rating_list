package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncEpochTransitionTest {
    private val source = SyncScope(syncId(1), syncId(2))
    private val fixture = syncCollection()
    private val title = fixture.fields.first().id
    private val notes = fixture.fields.last().id
    private val root = SyncCommit.create(source, emptyList(), shared(fixture))
    private val renamed = fixture.rename("Renamed")
    private val head = SyncCommit.create(source, listOf(root.id), shared(renamed))
    private val link = SyncEpochLink.from(head)
    private val nextRoot = SyncCommit.create(link.successor, emptyList(), head.content)
    private val old = listOf(root, head)
    private fun late(content: SyncContent, parent: SyncCommit = head) = SyncCommit.create(source, listOf(parent.id), content)
    private fun next(content: SyncContent, parent: SyncCommit = nextRoot) = SyncCommit.create(link.successor, listOf(parent.id), content)
    private fun verify(before: Collection<SyncCommit> = old, after: Collection<SyncCommit> = listOf(nextRoot)) =
        SyncEpochTransition.verify(link, before, after)

    @Test fun deterministicLinkStrictEncodingAndScope() {
        assertEquals(link, SyncEpochLink.from(head))
        assertEquals(link.id, syncBytesHash(link.encode()))
        assertEquals(link, SyncEpochLink.decode(link.encode()))
        assertEquals(link.successorRootId, nextRoot.id)
        assertEquals(source.profileId, link.successor.profileId)
        assertNotEquals(source.epochId, link.successor.epochId)
        assertNotEquals(link.successor, SyncEpochLink.from(root).successor)
        for (invalid in listOf(link.encode() + byteArrayOf(10), link.encode().copyOf(10),
            link.encode().toString(Charsets.US_ASCII).replace("RLS-EPOCH\n1", "RLS-EPOCH\n9").toByteArray(),
            link.encode().toString(Charsets.US_ASCII).replace(link.successor.epochId, syncId(8)).toByteArray(),
            ByteArray(SyncEpochLink.MAX_BYTES + 1))) {
            assertTrue(runCatching { SyncEpochLink.decode(invalid) }.isFailure)
        }
    }

    @Test fun coveredStaleReplicaReceivesExactSuccessorContentWithoutOldResurrection() {
        val newer = next(shared(renamed.text(title, "New title")))
        val transition = verify(old.reversed() + root, listOf(newer, nextRoot))
        val result = transition.preview(listOf(root), root.id) as SyncEpochRecovery.Candidate
        assertTrue(result.replicaWasCovered)
        assertEquals(newer.content, result.content)
        assertTrue(result.evidence.lateOldIds.isEmpty())
        assertEquals(setOf(head.id), result.evidence.oldFrontier)
        assertEquals(setOf(newer.id), result.evidence.successorFrontier)
        assertEquals(old.map { it.id }.toSet(), transition.coveredIds)
    }

    @Test fun lateOfflineBranchAndSuccessorEditMergeWithoutReplayingCheckpoint() {
        val offline = late(shared(fixture.text(notes, "Offline notes")), root)
        val newer = next(shared(renamed.text(title, "New title")))
        val transition = verify(after = listOf(nextRoot, newer))
        val result = transition.preview(listOf(offline, root), offline.id) as SyncEpochRecovery.Candidate
        assertFalse(result.replicaWasCovered)
        assertEquals(shared(renamed.text(notes, "Offline notes").text(title, "New title")), result.content)
        assertEquals(setOf(offline.id), result.evidence.lateOldIds)
        assertEquals(setOf(offline.id, head.id), result.evidence.oldFrontier)
        assertEquals(result.content, (verify(old + offline, listOf(newer, nextRoot))
            .preview(old.reversed(), head.id) as SyncEpochRecovery.Candidate).content)
    }

    @Test fun lateIntentionalReversionAndDeletionRemainChangesAgainstCheckpoint() {
        val revert = late(shared(fixture))
        val newer = next(shared(renamed.text(title, "New title")))
        val result = verify(old + revert, listOf(nextRoot, newer)).preview(old, head.id) as SyncEpochRecovery.Candidate
        assertEquals(shared(fixture.text(title, "New title")), result.content)
        val deleted = late(shared())
        assertEquals(shared(), (verify(old + deleted).preview(old, head.id) as SyncEpochRecovery.Candidate).content)
    }

    @Test fun crossEpochCompetingValuesAndDeleteEditRetainExactAlternatives() {
        val edited = late(shared(renamed.text(title, "Offline")))
        for (newer in listOf(next(shared(renamed.text(title, "Online"))), next(shared()))) {
            val result = verify(old + edited, listOf(nextRoot, newer)).preview(old, head.id) as SyncEpochRecovery.ReviewRequired
            assertEquals(SyncEpochReviewReason.CROSS_EPOCH_CONFLICT, result.reason)
            assertTrue(result.conflicts.isNotEmpty())
            assertEquals(setOf(edited.id), result.evidence.lateOldIds)
            assertTrue(edited in result.evidence.oldHistory)
            assertTrue(newer in result.evidence.successorHistory)
        }
    }

    @Test fun unresolvedConflictInEitherEpochDoesNotChooseAValue() {
        val other = late(shared(fixture.rename("Other")), root)
        val first = verify(old + other).preview(old, head.id) as SyncEpochRecovery.ReviewRequired
        assertEquals(SyncEpochReviewReason.OLD_CONFLICT, first.reason)
        assertEquals(setOf(head.id, other.id), first.evidence.oldFrontier)
        val a = next(shared(renamed.text(notes, "A")))
        val b = next(shared(renamed.text(notes, "B")))
        val second = verify(after = listOf(nextRoot, a, b)).preview(old, head.id) as SyncEpochRecovery.ReviewRequired
        assertEquals(SyncEpochReviewReason.SUCCESSOR_CONFLICT, second.reason)
        assertEquals(setOf(a.id, b.id), second.evidence.successorFrontier)
    }

    @Test fun unpublishedDeferredLiveContentRemainsExplicitAlternativeEvenIfEqual() {
        val transition = verify()
        for (deferred in listOf(shared(renamed.text(title, "Deferred")), head.content)) {
            val result = transition.preview(old, head.id, deferred) as SyncEpochRecovery.ReviewRequired
            assertEquals(SyncEpochReviewReason.DEFERRED_LOCAL, result.reason)
            assertEquals(deferred, result.evidence.deferredLocal)
            assertEquals(head.id, result.evidence.appliedId)
        }
    }

    @Test fun missingLocalParentsAppliedHeadOrWrongScopeBlockRecovery() {
        val transition = verify()
        assertEquals(SyncEpochRecovery.Blocked(SyncBlock.MISSING_HISTORY), transition.preview(listOf(head), head.id))
        assertEquals(SyncEpochRecovery.Blocked(SyncBlock.MISSING_HISTORY), transition.preview(listOf(root), head.id))
        assertEquals(SyncEpochRecovery.Blocked(SyncBlock.WRONG_SCOPE), transition.preview(listOf(nextRoot), nextRoot.id))
    }

    @Test fun missingPredecessorOrSuccessorRootAndForgedLinkAreRejected() {
        assertTrue(runCatching { verify(listOf(head)) }.isFailure)
        assertTrue(runCatching { verify(after = emptyList()) }.isFailure)
        val wrongRoot = SyncCommit.create(link.successor, emptyList(), root.content)
        assertTrue(runCatching { verify(after = listOf(wrongRoot)) }.isFailure)
        val forged = SyncEpochLink.decode(link.encode().toString(Charsets.US_ASCII)
            .replace(link.successorRootId, wrongRoot.id).toByteArray())
        assertTrue(runCatching { SyncEpochTransition.verify(forged, old, listOf(wrongRoot)) }.isFailure)
        val other = late(shared(renamed.text(notes, "other")), root)
        val invalidMerge = SyncCommit.create(source, listOf(head.id, other.id), head.content)
        assertTrue(runCatching { verify(old + other + invalidMerge) }.isFailure)
    }

    @Test fun successorCannotReuseRetiredIdEvenIfItsOwnGraphIsValid() {
        val deleted = late(shared())
        val deletionLink = SyncEpochLink.from(deleted)
        val emptyRoot = SyncCommit.create(deletionLink.successor, emptyList(), deleted.content)
        val resurrected = SyncCommit.create(deletionLink.successor, listOf(emptyRoot.id), root.content)
        assertTrue(SyncHistory.plan(deletionLink.successor, listOf(emptyRoot, resurrected)) is SyncPlan.Ready)
        assertTrue(runCatching { SyncEpochTransition.verify(deletionLink, old + deleted, listOf(emptyRoot, resurrected)) }.isFailure)
        val clean = SyncEpochTransition.verify(deletionLink, old + deleted, listOf(emptyRoot))
        assertEquals(shared(), (clean.preview(old, head.id) as SyncEpochRecovery.Candidate).content)
    }

    @Test fun independentlyIntroducedSameIdIsConflictEvenIfEqualOrLaterDeleted() {
        val added = shared(renamed, syncCollection(500, 2))
        val offline = late(added)
        val newer = next(added)
        val removedAgain = late(head.content, offline)
        for (history in listOf(old + offline, old + offline + removedAgain)) {
            val result = verify(history, listOf(nextRoot, newer)).preview(old, head.id) as SyncEpochRecovery.ReviewRequired
            assertEquals(SyncEpochReviewReason.IDENTITY_COLLISION, result.reason)
            assertTrue(offline in result.evidence.oldHistory)
        }
    }

    @Test fun oldEpochResolutionRetainingRetiredEntityNeedsExplicitCrossEpochReview() {
        val deleted = late(shared())
        val edited = late(shared(renamed.text(notes, "Offline work")))
        val conflict = SyncHistory.plan(source, old + deleted + edited) as SyncPlan.Conflict
        val resolution = (SyncHistory.resolveReviewedProfile(source, old + deleted + edited,
            conflict.conflictId, edited.content) as SyncPlan.Ready).commit
        val deletionLink = SyncEpochLink.from(deleted)
        val emptyRoot = SyncCommit.create(deletionLink.successor, emptyList(), deleted.content)
        val result = SyncEpochTransition.verify(deletionLink, old + deleted + edited + resolution, listOf(emptyRoot))
            .preview(old + edited, edited.id) as SyncEpochRecovery.ReviewRequired
        assertEquals(SyncEpochReviewReason.RETIRED_ID, result.reason)
        assertTrue(resolution in result.evidence.oldHistory)
    }
}
