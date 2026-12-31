package com.valenting.ratinglist.data.sync

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** One enrollment per database. The account ID is the stable permissionId,
 * not an OAuth token or an email. No sync information enters portable exports. */
@Entity(tableName = "sync_enrollment")
data class SyncEnrollmentRow(
    @PrimaryKey val singletonId: Int = 1,
    val accountId: String,
    val namespace: String,
    val profileId: String,
    val epochId: String,
    val replicaId: String,
    val appliedCommitId: String,
    val appliedStateId: String,
    val journalRevision: Long,
    val protocolVersion: Int,
)

@Entity(tableName = "sync_contents")
data class SyncContentRow(@PrimaryKey val contentHash: String, val byteCount: Int, val payloadHash: String)

/** Small chunks avoid Android CursorWindow failures for large Notepads or
 * collections. No individual row stores the full encoded profile. */
@Entity(tableName = "sync_chunks", primaryKeys = ["contentHash", "partIndex"], foreignKeys = [
    ForeignKey(entity = SyncContentRow::class, parentColumns = ["contentHash"], childColumns = ["contentHash"], onDelete = ForeignKey.CASCADE)])
data class SyncChunkRow(val contentHash: String, val partIndex: Int, val payload: ByteArray)

@Entity(tableName = "sync_commits", foreignKeys = [
    ForeignKey(entity = SyncContentRow::class, parentColumns = ["contentHash"], childColumns = ["contentHash"], onDelete = ForeignKey.NO_ACTION)],
    indices = [Index(value = ["contentHash"])])
data class SyncCommitRow(@PrimaryKey val id: String, val parentIds: String, val kind: String,
    val resolutionOf: String?, val contentHash: String, val remoteVerified: Boolean)

/** All retained history pins, including deleted rows and conflict alternatives.
 * Retained local pins protect pending and conflict content until checked compaction. */
@Entity(tableName = "sync_image_pins", primaryKeys = ["contentHash", "imageHash"], foreignKeys = [
    ForeignKey(entity = SyncContentRow::class, parentColumns = ["contentHash"], childColumns = ["contentHash"], onDelete = ForeignKey.CASCADE)])
data class SyncImagePinRow(val contentHash: String, val imageHash: String)

/** Local Room rows are the durable unpublished tail. The marker is written
 * atomically with the profile head, not a backup or a remote commit. Keep the
 * applied commit/state fixed until a checked materialization succeeds. */
@Entity(tableName = "sync_deferred_local", foreignKeys = [
    ForeignKey(entity = SyncEnrollmentRow::class, parentColumns = ["singletonId"],
        childColumns = ["singletonId"], onDelete = ForeignKey.NO_ACTION)])
data class SyncDeferredLocalRow(
    @PrimaryKey val singletonId: Int = 1,
    val epochId: String,
    val baseCommitId: String,
    val baseStateId: String,
    val liveStateId: String,
    val liveContentHash: String,
)

/** Separate bounded evidence rows for a verified multi-generation history.
 * Observed evidence is a barrier, not a successful data application. */
@Entity(tableName = "sync_chain_evidence", foreignKeys = [
    ForeignKey(entity = SyncEnrollmentRow::class, parentColumns = ["singletonId"],
        childColumns = ["singletonId"], onDelete = ForeignKey.NO_ACTION)],
    indices = [Index(value = ["singletonId"])])
data class SyncChainEvidenceRow(@PrimaryKey val slot: String, val singletonId: Int = 1,
    val accountId: String, val namespace: String, val replicaId: String, val evidence: String)
