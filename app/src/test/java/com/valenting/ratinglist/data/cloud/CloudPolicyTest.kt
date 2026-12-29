package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.backup.ProfileHead
import com.valenting.ratinglist.data.local.asState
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
        assertNull(cloudPlan(null, edited))
        assertNull(cloudPlan(CloudLink(account), fresh))
        assertNull(cloudPlan(CloudLink(account, choiceRequired = true), edited))
        assertFalse(CloudLink(account, choiceRequired = true).allowsUpload(edited, true))
        assertFalse(CloudLink(account).allowsUpload(fresh, true))
        assertNull(cloudPlan(CloudLink(account, automatic = false), edited))
        assertTrue(CloudLink(account, automatic = false).allowsUpload(edited, true))
    }

    @Test fun remoteCoverageIsIndependentOfManualCoverageAndRevisionNumber() {
        val head = ProfileHead.fresh().next()
        val manualCovered = head.asState(head.stateId, id(), 10)
        val link = CloudLink(account)
        assertEquals(CloudPlan(link.generation, head.stateId), cloudPlan(link, manualCovered))
        val receipt = CloudReceipt(head.profileId, head.stateId, id(), 20)
        assertNull(cloudPlan(link.copy(receipt = receipt), manualCovered))
        val divergent = head.copy(stateId = id()).asState()
        assertNotNull(cloudPlan(link.copy(receipt = receipt), divergent))
        assertNotNull(cloudPlan(link.copy(receipt = receipt), ProfileHead.fresh().next().asState()))
        assertTrue(link.copy(receipt = receipt).allowsUpload(manualCovered, true))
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

    private fun com.valenting.ratinglist.data.local.ProfileStateEntity.headForTest() =
        ProfileHead(profileId, revision, stateId, parentStateId)
}
