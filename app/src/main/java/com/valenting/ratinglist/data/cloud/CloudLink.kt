package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.local.ProfileStateEntity
import java.util.UUID

/** Device-local settings and remote receipt. Never put these in a portable profile. */
internal data class CloudReceipt(val profileId: String, val stateId: String, val backupId: String, val at: Long) {
    fun covers(state: ProfileStateEntity) = profileId == state.profileId && stateId == state.stateId
    companion object {
        fun from(snapshot: CloudSnapshot) = CloudReceipt(snapshot.profileId, snapshot.stateId, snapshot.backupId, snapshot.exportedAt)
    }
}
internal data class CloudLink(val account: DriveAccount, val generation: String = UUID.randomUUID().toString(),
    val automatic: Boolean = true, val choiceRequired: Boolean = false, val receipt: CloudReceipt? = null) {
    fun allowsUpload(state: ProfileStateEntity, manual: Boolean): Boolean = !choiceRequired && state.revision > 0 &&
        (manual || (automatic && receipt?.covers(state) != true))
}
internal data class CloudPlan(val generation: String, val stateId: String)
internal fun cloudPlan(link: CloudLink?, state: ProfileStateEntity?): CloudPlan? =
    if (link != null && state != null && link.allowsUpload(state, false)) CloudPlan(link.generation, state.stateId) else null
