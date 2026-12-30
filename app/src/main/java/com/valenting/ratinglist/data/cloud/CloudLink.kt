package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.data.sync.SyncEnrollmentRow
import java.util.UUID

/** Device-local settings and remote receipt. Never put these in a portable profile. */
internal data class CloudReceipt(val profileId: String, val stateId: String, val backupId: String, val at: Long) {
    fun covers(state: ProfileStateEntity) = profileId == state.profileId && stateId == state.stateId
    companion object {
        fun from(snapshot: CloudSnapshot) = CloudReceipt(snapshot.profileId, snapshot.stateId, snapshot.backupId, snapshot.exportedAt)
    }
}
internal data class CloudLink(val account: DriveAccount, val generation: String = UUID.randomUUID().toString(),
    val automatic: Boolean = true, val choiceRequired: Boolean = false, val receipt: CloudReceipt? = null,
    val syncOnly: Boolean = false, val expectedJoinProfileId: String? = null,
    val disconnecting: Boolean = false) {
    init {
        expectedJoinProfileId?.let { require(UUID.fromString(it).toString() == it && syncOnly) }
        require(!disconnecting || syncOnly)
    }
    fun legacyAllowed(enrolled: Boolean): Boolean = !syncOnly && !enrolled
    fun allowsUpload(state: ProfileStateEntity, manual: Boolean, enrolled: Boolean): Boolean =
        legacyAllowed(enrolled) && !choiceRequired && state.revision > 0 &&
            (manual || (automatic && receipt?.covers(state) != true))
    fun sharedMode(expectedProfileId: String? = expectedJoinProfileId) = copy(syncOnly = true, automatic = false,
        choiceRequired = false, expectedJoinProfileId = expectedProfileId)
}
internal class CloudBoundAccountMismatch : IllegalStateException("Reconnect the enrolled synchronization account")
internal fun requireBoundAccount(binding: SyncEnrollmentRow?, account: DriveAccount, namespace: String) {
    if (binding != null && (binding.accountId != account.permissionId || binding.namespace != namespace))
        throw CloudBoundAccountMismatch()
}
internal data class CloudPlan(val generation: String, val stateId: String)
internal fun cloudPlan(link: CloudLink?, state: ProfileStateEntity?, enrolled: Boolean): CloudPlan? =
    if (link != null && state != null && link.allowsUpload(state, false, enrolled)) CloudPlan(link.generation, state.stateId) else null

/** Both supported application namespaces use the same synchronization path.
 * Account, namespace and replica checks still isolate their data. */
internal fun sharedSyncAvailable(namespace: String): Boolean = namespace in setOf("debug", "release")

/** A legacy-only account needs an explicit choice; do not overwrite or
 * silently retire its backups. Existing shared accounts use checked joining. */
internal fun connectUsesSync(namespace: String, enrolled: Boolean, previousShared: Boolean,
    sharedProfileId: String?, legacyHistory: Boolean): Boolean = sharedSyncAvailable(namespace) &&
    (enrolled || previousShared || sharedProfileId != null || !legacyHistory)

/** Legacy archives are read-only in both variants. Retain the old worker
 * entry points until cleanup so queued jobs from older APKs can exit safely. */
@Suppress("UNUSED_PARAMETER")
internal fun legacyCloudWritesEnabled(namespace: String): Boolean = false
internal fun legacyCloudPlan(namespace: String, link: CloudLink?, state: ProfileStateEntity?, enrolled: Boolean): CloudPlan? =
    if (legacyCloudWritesEnabled(namespace)) cloudPlan(link, state, enrolled) else null
