package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.backup.ProfileHead
import com.valenting.ratinglist.data.local.asState
import com.valenting.ratinglist.data.sync.SyncEnrollmentRow
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CloudPolicyTest {
    private val account = DriveAccount("test@example.invalid", "account-a")
    private fun id() = UUID.randomUUID().toString()
    private fun snapshot(profile: String, revision: Long, previous: CloudSnapshot? = null, at: Long = revision,
        state: String = id()): CloudSnapshot {
        val backup = id()
        return CloudSnapshot(CloudFile(id(), backup, 1, null), profile, backup, state, revision, previous?.backupId,
            at, "a".repeat(64), "b".repeat(64), 1, 1, 0, 0)
    }

    @Test fun noAutomaticUploadBeforeExplicitChoiceOrForFreshEmptyProfile() {
        val fresh = ProfileHead.fresh().asState()
        val edited = fresh.headForTest().next().asState()
        assertNull(cloudPlan(null, edited, false))
        assertNull(cloudPlan(CloudLink(account), fresh, false))
        assertNull(cloudPlan(CloudLink(account, choiceRequired = true), edited, false))
        assertFalse(CloudLink(account, choiceRequired = true).allowsUpload(edited, true, false))
        assertFalse(CloudLink(account).allowsUpload(fresh, true, false))
        assertNull(cloudPlan(CloudLink(account, automatic = false), edited, false))
        assertTrue(CloudLink(account, automatic = false).allowsUpload(edited, true, false))
    }

    @Test fun remoteCoverageIsIndependentOfManualCoverageAndRevisionNumber() {
        val head = ProfileHead.fresh().next()
        val manualCovered = head.asState(head.stateId, id(), 10)
        val link = CloudLink(account)
        assertEquals(CloudPlan(link.generation, head.stateId), cloudPlan(link, manualCovered, false))
        val receipt = CloudReceipt(head.profileId, head.stateId, id(), 20)
        assertNull(cloudPlan(link.copy(receipt = receipt), manualCovered, false))
        val divergent = head.copy(stateId = id()).asState()
        assertNotNull(cloudPlan(link.copy(receipt = receipt), divergent, false))
        assertNotNull(cloudPlan(link.copy(receipt = receipt), ProfileHead.fresh().next().asState(), false))
        assertTrue(link.copy(receipt = receipt).allowsUpload(manualCovered, true, false))
    }

    @Test fun linearHistoryRetainsFiveNewestAndNeverTouchesOtherProfiles() {
        val profile = id()
        val chain = mutableListOf<CloudSnapshot>()
        repeat(8) { i -> chain += snapshot(profile, i.toLong() + 1, chain.lastOrNull()) }
        val other = snapshot(id(), 1)
        assertEquals(chain.take(3).toSet(), retentionCandidates(chain.shuffled() + other).toSet())
    }

    @Test fun olderDivergentTipsAndMissingAncestryAreProtected() {
        val profile = id()
        val base = snapshot(profile, 1)
        val fork = snapshot(profile, 2, base, 2)
        val unknown = snapshot(profile, 3, at = 3)
        val chain = mutableListOf(base)
        repeat(8) { i -> chain += snapshot(profile, i.toLong() + 2, chain.last(), i.toLong() + 10) }
        val removed = retentionCandidates(chain + listOf(fork, unknown))
        assertFalse(fork in removed); assertFalse(unknown in removed)
        assertFalse(chain.last() in removed)
        assertEquals(chain.take(4).toSet(), removed.toSet())
    }

    @Test fun duplicateIdentityAndAmbiguousSameTimeEdgesDoNotPermitDestruction() {
        val p = id()
        val first = snapshot(p, 1, at = 1)
        val duplicate = first.copy(file = first.file.copy(id = id()))
        val second = snapshot(p, 2, first, 2)
        val newer = (3L..8L).map { snapshot(p, it) }
        assertTrue(retentionCandidates(listOf(first, duplicate, second) + newer).isEmpty())
        val same = snapshot(p, 1, first, 1, first.stateId)
        assertTrue(retentionCandidates(listOf(first, same) + newer).isEmpty())
        val later = same.copy(exportedAt = 2)
        assertEquals(listOf(first), retentionCandidates(listOf(first, later) + newer))
    }

    @Test fun durableEnrollmentDisablesEveryLegacyUploadEvenWithOldLinkSettings() {
        val state = ProfileHead.fresh().next().asState()
        val old = CloudLink(account, automatic = true)
        assertNotNull(cloudPlan(old, state, false))
        assertNull(cloudPlan(old, state, true))
        assertFalse(old.allowsUpload(state, true, true))
        assertFalse(old.allowsUpload(state, false, true))
        // A paused or missing link is not permission to publish.
        assertNull(cloudPlan(null, state, true))
    }

    @Test fun explicitSharedModeStopsLegacyWorkBeforeEnrollmentAndPreservesGeneration() {
        val state = ProfileHead.fresh().next().asState()
        val receipt = CloudReceipt(state.profileId, id(), id(), 10)
        val old = CloudLink(account, choiceRequired = true, receipt = receipt)
        val shared = old.sharedMode()
        assertEquals(old.generation, shared.generation)
        assertEquals(receipt, shared.receipt)
        assertTrue(shared.syncOnly)
        assertFalse(shared.automatic)
        assertFalse(shared.choiceRequired)
        assertFalse(shared.legacyAllowed(false))
        assertNull(cloudPlan(shared.copy(automatic = true), state, false))
        assertFalse(shared.allowsUpload(state, true, false))
    }

    @Test fun reconnectChecksDurablePermissionIdAndVariantNotEmailOrLinkGeneration() {
        val binding = SyncEnrollmentRow(accountId = account.permissionId, namespace = "debug",
            profileId = id(), epochId = id(), replicaId = id(), appliedCommitId = "a".repeat(64),
            appliedStateId = id(), journalRevision = 0, protocolVersion = 2)
        requireBoundAccount(binding, account.copy(email = "changed@example.invalid"), "debug")
        assertTrue(runCatching { requireBoundAccount(binding, account.copy(permissionId = "other"), "debug") }
            .exceptionOrNull() is CloudBoundAccountMismatch)
        assertTrue(runCatching { requireBoundAccount(binding, account, "release") }
            .exceptionOrNull() is CloudBoundAccountMismatch)
        requireBoundAccount(null, account.copy(permissionId = "other"), "debug")
    }

    @Test fun ordinaryConnectSharesUnlessOnlyLegacyHistoryRequiresReview() {
        for (enrolled in listOf(false, true)) for (previous in listOf(false, true))
            for (shared in listOf(null, id())) for (legacy in listOf(false, true)) {
                assertEquals(enrolled || previous || shared != null || !legacy,
                    connectUsesSync("debug", enrolled, previous, shared, legacy))
                assertEquals(enrolled || previous || shared != null || !legacy,
                    connectUsesSync("release", enrolled, previous, shared, legacy))
                assertFalse(connectUsesSync("unknown", enrolled, previous, shared, legacy))
            }
        assertTrue(connectUsesSync("debug", false, false, null, false))
        assertFalse(connectUsesSync("debug", false, false, null, true))
    }

    @Test fun discoveredProfileFenceSurvivesModeAndGenerationChangesWithoutAuthorizingLegacyWork() {
        val profile = id()
        val state = ProfileHead.fresh().next().asState()
        val link = CloudLink(account).sharedMode(profile)
        assertEquals(profile, link.expectedJoinProfileId)
        assertEquals(profile, link.sharedMode().copy(generation = id()).expectedJoinProfileId)
        assertNull(cloudPlan(link, state, false))
        assertFalse(link.allowsUpload(state, true, false))
        assertTrue(runCatching { CloudLink(account, expectedJoinProfileId = profile) }.isFailure)
        assertTrue(runCatching { link.sharedMode("invalid") }.isFailure)
    }

    @Test fun legacyWritesAreDisabledInBothVariantsEvenForOldUnenrolledAutomaticLink() {
        val state = ProfileHead.fresh().next().asState()
        val old = CloudLink(account, automatic = true, choiceRequired = false)
        assertNotNull(cloudPlan(old, state, false)) // old persisted settings alone allowed it
        assertFalse(legacyCloudWritesEnabled("debug"))
        assertNull(legacyCloudPlan("debug", old, state, false))
        assertNull(legacyCloudPlan("debug", old, state, true))
        assertFalse(legacyCloudWritesEnabled("release"))
        assertNull(legacyCloudPlan("release", old, state, false))
        assertNull(legacyCloudPlan("release", old, state, true))
        assertFalse(old.syncOnly)
        assertTrue(old.legacyAllowed(false)) // existing snapshots remain readable
        assertFalse(old.sharedMode().legacyAllowed(false))
        assertFalse(legacyCloudWritesEnabled("unknown"))
    }

    private fun com.valenting.ratinglist.data.local.ProfileStateEntity.headForTest() =
        ProfileHead(profileId, revision, stateId, parentStateId)
}
