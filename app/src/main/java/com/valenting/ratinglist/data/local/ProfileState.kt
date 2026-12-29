package com.valenting.ratinglist.data.local

import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupMetadata
import com.valenting.ratinglist.data.backup.ProfileContent
import com.valenting.ratinglist.data.backup.ProfileHead

val ProfileStateEntity.head: ProfileHead get() = ProfileHead(profileId, revision, stateId, parentStateId)
val ProfileStateEntity.needsBackup: Boolean get() = revision != 0L && coveredStateId != stateId

fun ProfileStateEntity.covers(metadata: ProfileBackupMetadata): Boolean =
    head == metadata.head && coveredStateId == stateId && lastBackupId == metadata.backupId

internal fun ProfileHead.asState(coveredStateId: String? = null, lastBackupId: String? = null, lastBackupAt: Long? = null) =
    ProfileStateEntity(profileId = profileId, revision = revision, stateId = stateId, parentStateId = parentStateId,
        coveredStateId = coveredStateId, lastBackupId = lastBackupId, lastBackupAt = lastBackupAt)

internal fun ProfileStateEntity.changed(): ProfileStateEntity =
    head.next().asState(coveredStateId, lastBackupId, lastBackupAt)

internal fun ProfileStateEntity.withSuccessfulBackup(metadata: ProfileBackupMetadata): ProfileStateEntity? =
    if (head != metadata.head) null else copy(coveredStateId = stateId, lastBackupId = metadata.backupId, lastBackupAt = metadata.exportedAt)

/** An intact restore already has a source backup. A valid but hand-edited file
 * is a distinct, dirty state in the same lineage; never claim it was backed up. */
internal fun importedProfileState(profile: ProfileBackup): ProfileStateEntity {
    val metadata = profile.metadata
    if (metadata == null) {
        val fresh = ProfileHead.fresh().asState()
        return if (profile.collections.isEmpty()) fresh else fresh.changed()
    }
    val intact = metadata.contentHash == ProfileContent.fingerprint(profile.collections)
    return if (intact) metadata.head.asState(metadata.head.stateId, metadata.backupId, metadata.exportedAt)
    else metadata.head.next().asState(lastBackupId = metadata.backupId, lastBackupAt = metadata.exportedAt)
}
