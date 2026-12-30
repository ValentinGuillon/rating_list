package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.local.ProfileStateEntity
import com.valenting.ratinglist.data.sync.SyncAuthorityChanged
import com.valenting.ratinglist.data.sync.SyncEnrollmentRow
import com.valenting.ratinglist.data.sync.SyncManualReport
import com.valenting.ratinglist.data.sync.SyncManualResult

/** Persist only the identity needed to invalidate old scheduled work. The
 * worker reads the current journal, not a queued copy of profile content. */
internal data class SyncAutoTarget(val generation: String, val replicaId: String) {
    val immediateName get() = "rating-list-sync-now-$generation-$replicaId"
}

internal fun syncAutoTarget(link: CloudLink?, binding: SyncEnrollmentRow?, namespace: String): SyncAutoTarget? {
    // Never automatically enroll an old backup link. Room is authoritative
    // when an enrolled replica's link file still has the old backup mode.
    if (!sharedSyncAvailable(namespace) || link == null || link.disconnecting || binding == null ||
        binding.accountId != link.account.permissionId || binding.namespace != namespace) return null
    return SyncAutoTarget(link.generation, binding.replicaId)
}

internal data class SyncAutoChange(val target: SyncAutoTarget, val stateId: String)

internal fun syncAutoChange(link: CloudLink?, binding: SyncEnrollmentRow?, state: ProfileStateEntity?,
    namespace: String, editorOpen: Boolean): SyncAutoChange? {
    val target = syncAutoTarget(link, binding, namespace) ?: return null
    if (editorOpen || state == null || state.profileId != binding?.profileId) return null
    return SyncAutoChange(target, state.stateId)
}

/** A retryable outcome is not a request for user consent or a conflict
 * resolution. Those statuses remain visible; no automatic choice is made. */
internal fun retryAutomaticSync(result: SyncManualResult): Boolean = result == SyncManualResult.PENDING

internal fun displayedSyncResult(report: SyncManualReport?, state: ProfileStateEntity?): SyncManualResult? =
    if (report?.result == SyncManualResult.CURRENT && report.verifiedStateId != state?.stateId)
        SyncManualResult.PENDING else report?.result

/** Retain a known conflict during a check or an editor wait. Neither is
 * evidence of resolution. A completed substantive result replaces it; link
 * changes explicitly reset the report. This does not authorize a resolution. */
internal fun syncReportDuringCheck(previous: SyncManualReport?, next: SyncManualReport?): SyncManualReport? =
    if (previous?.result == SyncManualResult.CONFLICT &&
        (next == null || next.result == SyncManualResult.EDITOR_OPEN)) previous else next

/** A lost publication race is ordinary retryable work, not a successful
 * exchange. Explicit connection/replacement/resolution actions still need
 * their own checked result. A previously observed conflict remains visible. */
internal fun syncContentionReport(failure: Exception, explicitAction: Boolean,
    previous: SyncManualReport?): SyncManualReport? =
    if (failure is SyncAuthorityChanged && !explicitAction)
        syncReportDuringCheck(previous, null) ?: SyncManualReport(SyncManualResult.PENDING)
    else null

/** Same account/variant/replica eligibility as the existing review action.
 * This is a presentation hint, not a new local or remote source of truth. */
internal fun syncConflictNeedsAttention(report: SyncManualReport?, link: CloudLink?,
    binding: SyncEnrollmentRow?, namespace: String): Boolean =
    report?.result == SyncManualResult.CONFLICT && syncAutoTarget(link, binding, namespace) != null

/** Home only flags an actual reported issue on a connected account. Ordinary
 * polling, local edits, contention retries and editor deferrals are not errors.
 * A mismatched binding or unfinished online unlink needs attention as well. */
internal fun syncProblemNeedsAttention(report: SyncManualReport?, phase: CloudPhase, link: CloudLink?,
    binding: SyncEnrollmentRow?, namespace: String): Boolean {
    if (!sharedSyncAvailable(namespace) || link == null) return false
    if (binding != null && (binding.accountId != link.account.permissionId || binding.namespace != namespace)) return true
    if (link.disconnecting && phase != CloudPhase.BUSY) return true
    if (phase in setOf(CloudPhase.RETRY, CloudPhase.AUTH_REQUIRED, CloudPhase.SIZE_LIMIT)) return true
    return report?.result in setOf(SyncManualResult.CONFLICT, SyncManualResult.RECOVERY_REQUIRED,
        SyncManualResult.JOIN_MISMATCH, SyncManualResult.WRONG_ACCOUNT, SyncManualResult.NOT_ENROLLED,
        SyncManualResult.DEVICE_INACTIVE)
}

/** The runtime mutex owns this process-local throttle. No persistent work or
 * user setting is needed for best-effort maintenance. An interrupted attempt
 * can be tried again in a later window, or after restarting the application. */
internal class SyncMaintenanceSchedule {
    private var last: Pair<SyncAutoTarget, Long>? = null
    fun shouldAttempt(target: SyncAutoTarget, nowNanos: Long): Boolean {
        val previous = last
        if (previous != null && previous.first == target && nowNanos - previous.second < 900_000_000_000L) return false
        last = target to nowNanos
        return true
    }
}
