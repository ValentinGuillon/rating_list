package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.DriveRestFiles

/** Future runtime entry point. The caller obtains a scoped token using the
 * existing DriveAuthorization flow and derives the real variant from the app
 * context. No token is stored, no broad scope is requested, and no existing
 * backup worker or UI invokes this function. */
internal suspend fun openDriveSyncArchive(token: String, enrollment: SyncEnrollmentRow,
    actualNamespace: String): SyncRemoteArchive {
    require(token.isNotBlank() && enrollment.protocolVersion == SyncCommit.VERSION)
    val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, SyncScope(enrollment.profileId, enrollment.epochId))
    val service = DriveRestFiles(token, target.prefix)
    return SyncRemoteArchive.open(target, actualNamespace, service) { service.account().permissionId }
}

/** Same verified authorization and namespace as the existing exchange.
 * No production caller until durable enrollment/epoch recovery is ready. */
internal suspend fun openDriveSyncEpochs(token: String, enrollment: SyncEnrollmentRow,
    actualNamespace: String): SyncRemoteEpochs {
    require(token.isNotBlank() && enrollment.protocolVersion == SyncCommit.VERSION)
    val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, SyncScope(enrollment.profileId, enrollment.epochId))
    val service = DriveRestFiles(token, target.prefix)
    return SyncRemoteEpochs.open(target, actualNamespace, service) { service.account().permissionId }
}

/** Recovery uses the source link even on a successor replica. Account and
 * actual variant remain bound to enrollment; no normal runtime caller yet. */
internal suspend fun openDriveSyncRecoveries(token: String, enrollment: SyncEnrollmentRow,
    link: SyncEpochLink, actualNamespace: String): SyncRemoteRecoveries {
    require(token.isNotBlank() && enrollment.protocolVersion == SyncCommit.VERSION)
    val enrolled = SyncScope(enrollment.profileId, enrollment.epochId)
    require(enrolled == link.source || enrolled == link.successor)
    val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, link.source)
    val service = DriveRestFiles(token, target.prefix)
    return SyncRemoteRecoveries.open(target, link, actualNamespace, service) { service.account().permissionId }
}

/** Open a fresh chain session from the durable origin, not
 * merely the latest epoch's root. The runtime must pass its stored evidence
 * and recheck account generation and enrollment before application. */
internal suspend fun openDriveSyncChain(token: String, enrollment: SyncEnrollmentRow,
    actualNamespace: String, known: SyncChainManifest? = null): SyncRemoteChain {
    require(token.isNotBlank() && enrollment.protocolVersion == SyncCommit.VERSION)
    val enrolled = SyncScope(enrollment.profileId, enrollment.epochId)
    require(known == null || enrolled in known.scopes)
    val target = SyncRemoteTarget(enrollment.accountId, enrollment.namespace, known?.origin ?: enrolled)
    val service = DriveRestFiles(token, target.prefix)
    return SyncRemoteChain.open(target, actualNamespace, service, known) { service.account().permissionId }
}
