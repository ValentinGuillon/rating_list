package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.sync.SyncEnrollmentRow
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class CloudLinkTest {
    private val account = DriveAccount("test@example.invalid", "account-a")
    private fun id() = UUID.randomUUID().toString()

    @Test fun reconnectChecksDurablePermissionIdAndVariantNotEmailOrLinkGeneration() {
        val binding = SyncEnrollmentRow(accountId = account.permissionId, namespace = "debug",
            profileId = id(), epochId = id(), replicaId = id(), appliedCommitId = "a".repeat(64),
            appliedStateId = id(), journalRevision = 0, protocolVersion = 1)
        requireBoundAccount(binding, account.copy(email = "changed@example.invalid"), "debug")
        assertTrue(runCatching { requireBoundAccount(binding, account.copy(permissionId = "other"), "debug") }
            .exceptionOrNull() is CloudBoundAccountMismatch)
        assertTrue(runCatching { requireBoundAccount(binding, account, "release") }
            .exceptionOrNull() is CloudBoundAccountMismatch)
        requireBoundAccount(null, account.copy(permissionId = "other"), "debug")
    }

    @Test fun discoveredProfileFenceSurvivesReauthorizationWithoutAuthorizingEnrollment() {
        val profile = id()
        val link = CloudLink(account, expectedJoinProfileId = profile)
        val reconnected = link.copy(generation = id())
        assertEquals(profile, reconnected.expectedJoinProfileId)
        assertNotEquals(link.generation, reconnected.generation)
        assertNull(syncAutoTarget(reconnected, null, "debug"))
        assertNull(syncAutoTarget(reconnected, null, "release"))
        assertTrue(runCatching { CloudLink(account, expectedJoinProfileId = "invalid") }.isFailure)
        assertTrue(runCatching { link.copy(generation = "invalid") }.isFailure)
    }
}
