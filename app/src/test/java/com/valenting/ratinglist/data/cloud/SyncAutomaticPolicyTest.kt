package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.backup.ProfileHead
import com.valenting.ratinglist.data.local.asState
import com.valenting.ratinglist.data.sync.SyncAuthorityChanged
import com.valenting.ratinglist.data.sync.SyncEditorGate
import com.valenting.ratinglist.data.sync.SyncEnrollmentRow
import com.valenting.ratinglist.data.sync.SyncManualReport
import com.valenting.ratinglist.data.sync.SyncManualResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class SyncAutomaticPolicyTest {
    private val account = DriveAccount("test@example.invalid", "account-a")
    private val head = ProfileHead.fresh().next()
    private val link = CloudLink(account).sharedMode()
    private fun id() = UUID.randomUUID().toString()
    private val binding = SyncEnrollmentRow(accountId = account.permissionId, namespace = "debug",
        profileId = head.profileId, epochId = id(), replicaId = id(), appliedCommitId = "a".repeat(64),
        appliedStateId = head.stateId, journalRevision = 0, protocolVersion = 2)

    @Test fun noAutomaticEnrollmentAndBothVariantsRemainIsolated() {
        assertNull(syncAutoTarget(link, null, "debug"))
        assertNull(syncAutoTarget(null, binding, "debug"))
        assertNull(syncAutoTarget(link, binding, "release"))
        val release = binding.copy(namespace = "release")
        assertEquals(SyncAutoTarget(link.generation, binding.replicaId), syncAutoTarget(link, release, "release"))
        assertNull(syncAutoTarget(CloudLink(account), null, "release"))
        assertNull(syncAutoTarget(link, release, "unknown"))
        assertNull(syncAutoTarget(link.copy(account = account.copy(permissionId = "other")), release, "release"))
        assertNull(syncAutoTarget(link, binding.copy(namespace = "release"), "debug"))
        assertNull(syncAutoTarget(link.copy(account = account.copy(permissionId = "other")), binding, "debug"))
    }

    @Test fun durableBindingOverridesOldModeButCannotAuthorizeLegacyBackup() {
        val old = CloudLink(account, generation = link.generation, automatic = true, choiceRequired = true)
        val target = SyncAutoTarget(link.generation, binding.replicaId)
        assertEquals(target, syncAutoTarget(old, binding, "debug"))
        assertEquals(target, syncAutoTarget(link, binding, "debug"))
        assertFalse(old.allowsUpload(head.asState(), true, true))
    }

    @Test fun staleWorkerIdentityChangesOnReconnectAndDetachRejoin() {
        val old = syncAutoTarget(link, binding, "debug")!!
        val reconnected = syncAutoTarget(link.copy(generation = id()), binding, "debug")!!
        val reenrolled = syncAutoTarget(link, binding.copy(replicaId = id()), "debug")!!
        assertNotEquals(old, reconnected); assertNotEquals(old, reenrolled)
        assertNotEquals(old.immediateName, reconnected.immediateName)
        assertNotEquals(old.immediateName, reenrolled.immediateName)
        assertEquals(old, syncAutoTarget(link.copy(account = account.copy(email = "new@example.invalid")),
            binding.copy(journalRevision = 99), "debug"))
    }

    @Test fun onlySharedContentIdentityNotReceiptsOrJournalObservationsTriggersWork() {
        val state = head.asState()
        val change = syncAutoChange(link, binding, state, "debug", false)!!
        assertEquals(change, syncAutoChange(link.copy(receipt = CloudReceipt(head.profileId, head.stateId, id(), 123)),
            binding.copy(journalRevision = 2), head.asState(head.stateId, id(), 123), "debug", false))
        val newHead = head.next()
        val edited = syncAutoChange(link, binding.copy(appliedStateId = newHead.stateId, journalRevision = 3), newHead.asState(), "debug", false)!!
        assertEquals(change.target, edited.target)
        assertNotEquals(change, edited)
        assertEquals(change.target.immediateName, edited.target.immediateName)
        assertNull(syncAutoChange(link, binding, null, "debug", false))
        assertNull(syncAutoChange(link, binding, ProfileHead.fresh().asState(), "debug", false))
        assertNull(syncAutoChange(link, binding, state, "debug", true))
    }

    @Test fun editorFlowOnlyReleasesAutomaticWorkAfterLastLeaseCloses() = runBlocking<Unit> {
        val gate = SyncEditorGate()
        val links = MutableStateFlow<CloudLink?>(link)
        val states = MutableStateFlow(head.asState())
        val bindings = MutableStateFlow<SyncEnrollmentRow?>(binding)
        val events = Channel<SyncAutoChange?>(Channel.UNLIMITED)
        val job = launch {
            combine(links, bindings, states, gate.open) { l, b, s, open ->
                syncAutoChange(l, b, s, "debug", open)
            }.distinctUntilChanged().collect { events.send(it) }
        }
        try {
            suspend fun next() = withTimeout(5_000) { events.receive() }
            val initial = next()!!
            val a = gate.enter(); val b = gate.enter()
            try {
                assertNull(next()); assertTrue(gate.open.value)
                a.close(); a.close(); assertTrue(gate.open.value)
                val changed = head.next()
                states.value = changed.asState()
                bindings.value = binding.copy(appliedStateId = changed.stateId)
                b.close(); assertFalse(gate.open.value)
                val resumed = next()!!
                assertEquals(initial.target, resumed.target)
                assertEquals(changed.stateId, resumed.stateId)
                links.value = null
                assertNull(next())
            } finally { a.close(); b.close() }
        } finally { job.cancel(); events.close() }
    }

    @Test fun currentStatusUsesExactVerifiedStateNotLaterReceiptOrEdit() {
        val report = SyncManualReport(SyncManualResult.CURRENT, head.stateId)
        assertEquals(SyncManualResult.CURRENT, displayedSyncResult(report, head.asState(head.stateId, id(), 123)))
        assertEquals(SyncManualResult.PENDING, displayedSyncResult(report, head.next().asState()))
        assertEquals(SyncManualResult.PENDING, displayedSyncResult(report, null))
        assertNull(displayedSyncResult(null, head.asState()))
        assertTrue(runCatching { SyncManualReport(SyncManualResult.CURRENT) }.isFailure)
        assertTrue(runCatching { SyncManualReport(SyncManualResult.CONFLICT, head.stateId) }.isFailure)
    }

    @Test fun userActionAndEditorWaitAreNotTreatedAsRetryableNetworkFailures() {
        for (result in SyncManualResult.entries) {
            assertEquals(result == SyncManualResult.PENDING, retryAutomaticSync(result))
            if (result != SyncManualResult.CURRENT)
                assertEquals(result, displayedSyncResult(SyncManualReport(result), head.next().asState()))
        }
    }

    @Test fun knownConflictSurvivesChecksAndEditorWaitButNotCompletedResolution() {
        val conflict = SyncManualReport(SyncManualResult.CONFLICT)
        assertSame(conflict, syncReportDuringCheck(conflict, null))
        assertSame(conflict, syncReportDuringCheck(conflict, SyncManualReport(SyncManualResult.EDITOR_OPEN)))
        val current = SyncManualReport(SyncManualResult.CURRENT, head.stateId)
        assertSame(current, syncReportDuringCheck(conflict, current))
        for (result in SyncManualResult.entries.filter { it != SyncManualResult.CURRENT && it != SyncManualResult.EDITOR_OPEN }) {
            val next = SyncManualReport(result)
            assertSame(next, syncReportDuringCheck(conflict, next))
        }
        assertNull(syncReportDuringCheck(current, null))
        val editor = SyncManualReport(SyncManualResult.EDITOR_OPEN)
        assertSame(editor, syncReportDuringCheck(current, editor))
        assertSame(conflict, syncReportDuringCheck(null, conflict))
    }

    @Test fun ordinaryAuthorityContentionIsPendingAndPreservesKnownConflicts() {
        val race = SyncAuthorityChanged()
        val pending = syncContentionReport(race, false, null)!!
        assertEquals(SyncManualResult.PENDING, pending.result)
        assertNull(pending.verifiedStateId)
        assertTrue(retryAutomaticSync(pending.result))
        val conflict = SyncManualReport(SyncManualResult.CONFLICT)
        assertSame(conflict, syncContentionReport(race, false, conflict))
        val current = SyncManualReport(SyncManualResult.CURRENT, head.stateId)
        assertEquals(pending, syncContentionReport(race, false, current))
        assertNull(syncContentionReport(race, true, conflict))
        assertNull(syncContentionReport(java.io.IOException("Network failure"), false, conflict))
        assertNull(syncContentionReport(IllegalStateException("Blocked evidence"), false, null))
    }

    @Test fun homeConflictAttentionRequiresCurrentEligibleSharedLink() {
        val conflict = SyncManualReport(SyncManualResult.CONFLICT)
        assertTrue(syncConflictNeedsAttention(conflict, link, binding, "debug"))
        assertTrue(syncConflictNeedsAttention(conflict, link, binding.copy(journalRevision = 42), "debug"))
        assertFalse(syncConflictNeedsAttention(conflict, null, binding, "debug"))
        assertFalse(syncConflictNeedsAttention(conflict, link, null, "debug"))
        assertFalse(syncConflictNeedsAttention(conflict, link.copy(disconnecting = true), binding, "debug"))
        assertFalse(syncConflictNeedsAttention(conflict, link.copy(account = account.copy(permissionId = "other")), binding, "debug"))
        assertFalse(syncConflictNeedsAttention(conflict, link, binding, "release"))
        assertTrue(syncConflictNeedsAttention(conflict, link, binding.copy(namespace = "release"), "release"))
        assertFalse(syncConflictNeedsAttention(conflict, link, binding.copy(namespace = "release"), "debug"))
        assertFalse(syncConflictNeedsAttention(null, link, binding, "debug"))
        for (result in SyncManualResult.entries.filter { it != SyncManualResult.CONFLICT }) {
            val report = SyncManualReport(result, if (result == SyncManualResult.CURRENT) head.stateId else null)
            assertFalse(syncConflictNeedsAttention(report, link, binding, "debug"))
        }
    }

    @Test fun homeSyncProblemsRequireConnectedAccountAndExcludeNormalWork() {
        val problemResults = setOf(SyncManualResult.CONFLICT, SyncManualResult.RECOVERY_REQUIRED,
            SyncManualResult.JOIN_MISMATCH, SyncManualResult.WRONG_ACCOUNT, SyncManualResult.NOT_ENROLLED,
            SyncManualResult.DEVICE_INACTIVE)
        val problemPhases = setOf(CloudPhase.RETRY, CloudPhase.AUTH_REQUIRED, CloudPhase.SIZE_LIMIT)
        for (result in listOf(null) + SyncManualResult.entries) {
            val report = result?.let { SyncManualReport(it, if (it == SyncManualResult.CURRENT) head.stateId else null) }
            for (phase in CloudPhase.entries) {
                val expected = result in problemResults || phase in problemPhases
                assertEquals(expected, syncProblemNeedsAttention(report, phase, link, binding, "debug"))
                assertFalse(syncProblemNeedsAttention(report, phase, null, binding, "debug"))
                assertFalse(syncProblemNeedsAttention(report, phase, link, binding, "unknown"))
                assertEquals(expected, syncProblemNeedsAttention(report, phase, link, binding.copy(namespace = "release"), "release"))
            }
        }
        assertTrue(syncProblemNeedsAttention(null, CloudPhase.IDLE, link, binding.copy(accountId = "different"), "debug"))
        assertTrue(syncProblemNeedsAttention(null, CloudPhase.IDLE, link, binding.copy(namespace = "release"), "debug"))
        assertTrue(syncProblemNeedsAttention(null, CloudPhase.IDLE, link.copy(disconnecting = true), binding, "debug"))
        assertFalse(syncProblemNeedsAttention(null, CloudPhase.BUSY, link.copy(disconnecting = true), binding, "debug"))
        assertFalse(syncProblemNeedsAttention(null, CloudPhase.IDLE, link, null, "debug"))
        assertTrue(syncProblemNeedsAttention(null, CloudPhase.RETRY, link, null, "debug"))
    }

    @Test fun storageMaintenanceIsThrottledForTheSameReplicaButNotANewConnection() {
        val schedule = SyncMaintenanceSchedule()
        val target = SyncAutoTarget(link.generation, binding.replicaId)
        val start = 123456L
        assertTrue(schedule.shouldAttempt(target, start))
        assertFalse(schedule.shouldAttempt(target, start + 899_999_999_999L))
        assertTrue(schedule.shouldAttempt(target, start + 900_000_000_000L))
        assertFalse(schedule.shouldAttempt(target, start + 900_000_000_001L))
        assertTrue(schedule.shouldAttempt(target.copy(generation = id()), start + 900_000_000_001L))
    }

    @Test fun pendingOnlineDisconnectionInvalidatesAllAutomaticTargets() {
        val pending = link.copy(disconnecting = true)
        assertNull(syncAutoTarget(pending, binding, "debug"))
        assertNull(syncAutoChange(pending, binding, head.asState(), "debug", false))
        assertNotNull(syncAutoTarget(link, binding, "debug"))
    }

}
