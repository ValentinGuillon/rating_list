package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.sync.SyncEnrollmentRow
import java.util.UUID

/** Device-local account binding and discovery fence. Never exported. */
internal data class CloudLink(val account: DriveAccount, val generation: String = UUID.randomUUID().toString(),
    val expectedJoinProfileId: String? = null, val disconnecting: Boolean = false) {
    init {
        require(UUID.fromString(generation).toString() == generation)
        expectedJoinProfileId?.let { require(UUID.fromString(it).toString() == it) }
    }
}
internal class CloudBoundAccountMismatch : IllegalStateException("Reconnect the enrolled synchronization account")
internal fun requireBoundAccount(binding: SyncEnrollmentRow?, account: DriveAccount, namespace: String) {
    if (binding != null && (binding.accountId != account.permissionId || binding.namespace != namespace))
        throw CloudBoundAccountMismatch()
}

/** Both application variants use the same checked synchronization path. */
internal fun sharedSyncAvailable(namespace: String): Boolean = namespace in setOf("debug", "release")
