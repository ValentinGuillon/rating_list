package com.valenting.ratinglist.data.sync

import org.junit.Assert.*
import org.junit.Test

class SyncCheckpointTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val fixture = syncCollection()
    private val root = SyncCommit.create(scope, emptyList(), shared(fixture))
    private val head = SyncCommit.create(scope, listOf(root.id), shared(fixture.rename("Changed")))
    private val history = listOf(root, head)
    private val verified = history.map { it.id }.toSet()
    private fun prepare(commits: List<SyncCommit> = history, applied: String = head.id,
        receipts: Set<String> = verified, deferred: Boolean = false, epoch: String = syncId(3)) =
        SyncCheckpoint.prepare(scope, commits, applied, receipts, deferred, epoch)

    @Test fun exactVerifiedHeadProducesIdenticalContentInSeparateEpoch() {
        val result = requireNotNull(prepare())
        assertEquals(head, result.predecessor)
        assertEquals(head.content, result.successorRoot.content)
        assertEquals(head.content.imageHashes, result.successorRoot.content.imageHashes)
        assertEquals(scope.profileId, result.successorRoot.scope.profileId)
        assertNotEquals(scope.epochId, result.successorRoot.scope.epochId)
        assertEquals(SyncCommitKind.ROOT, result.successorRoot.kind)
        assertEquals(result.successorRoot, requireNotNull(prepare(history.reversed() + root)).successorRoot)
        assertEquals(SyncPlan.Blocked(SyncBlock.WRONG_SCOPE),
            SyncHistory.plan(result.successorRoot.scope, listOf(result.successorRoot, head)))
    }

    @Test fun noCheckpointWithPendingDeferredOrUnappliedContent() {
        assertNull(prepare(receipts = setOf(root.id)))
        assertNull(prepare(receipts = verified + "unknown"))
        assertNull(prepare(deferred = true))
        assertNull(prepare(applied = root.id))
        assertNull(prepare(epoch = scope.epochId))
    }

    @Test fun missingHistoryAndConflictingFrontiersNeverQualify() {
        assertNull(prepare(listOf(head), receipts = setOf(head.id)))
        val competing = SyncCommit.create(scope, listOf(root.id), shared(fixture.rename("Other")))
        assertNull(prepare(history + competing, receipts = verified + competing.id))
        val independent = SyncCommit.create(scope, listOf(root.id), shared(fixture.text(fixture.fields[0].id, "Independent")))
        val combined = history + independent
        val merged = SyncHistory.plan(scope, combined) as SyncPlan.Ready
        assertTrue(merged.newCommit)
        assertNull(prepare(combined, receipts = verified + independent.id))
        assertNull(prepare(combined + merged.commit, merged.commit.id, verified + independent.id))
        assertNotNull(prepare(combined + merged.commit, merged.commit.id, verified + independent.id + merged.commit.id))
    }

    @Test fun staleCoveredReplicaAndUnseenOldEpochChangesAreDistinguished() {
        val checkpoint = requireNotNull(prepare())
        val covered = SyncCheckpoint.ReplicaAssessment.COVERED_HISTORY
        val recovery = SyncCheckpoint.ReplicaAssessment.RECOVERY_REQUIRED
        assertEquals(covered, checkpoint.assessReplica(listOf(root), root.id, false))
        assertEquals(covered, checkpoint.assessReplica(history, head.id, false))
        assertEquals(recovery, checkpoint.assessReplica(history, head.id, true))
        assertEquals(recovery, checkpoint.assessReplica(emptyList(), head.id, false))
        assertEquals(recovery, checkpoint.assessReplica(listOf(head), head.id, false))
        val late = SyncCommit.create(scope, listOf(root.id), shared(fixture.rename("Offline work")))
        assertEquals(recovery, checkpoint.assessReplica(listOf(root, late), late.id, false))
        // Even a net identical profile has a distinct unpublished causal tip.
        val equal = SyncCommit.create(scope, listOf(head.id), head.content)
        assertEquals(recovery, checkpoint.assessReplica(history + equal, equal.id, false))
    }

    @Test fun checkpointDoesNotResurrectDeletedEntitiesOrAuthorizePruning() {
        val deleted = SyncCommit.create(scope, listOf(head.id), shared())
        val checkpoint = requireNotNull(prepare(history + deleted, deleted.id, verified + deleted.id))
        assertTrue(checkpoint.successorRoot.content.collections.isEmpty())
        assertEquals(SyncCheckpoint.ReplicaAssessment.COVERED_HISTORY, checkpoint.assessReplica(history, head.id, false))
        val lateEdit = SyncCommit.create(scope, listOf(head.id), shared(fixture.rename("Not deleted on this phone")))
        assertEquals(SyncCheckpoint.ReplicaAssessment.RECOVERY_REQUIRED,
            checkpoint.assessReplica(history + lateEdit, lateEdit.id, false))
    }
}
