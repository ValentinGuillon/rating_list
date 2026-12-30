package com.valenting.ratinglist.data.sync

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert

@Dao
interface SyncJournalDao {
    @Query("SELECT * FROM sync_enrollment WHERE singletonId = 1") suspend fun enrollment(): SyncEnrollmentRow?
    @Query("SELECT * FROM sync_enrollment WHERE singletonId = 1")
    fun observeEnrollment(): kotlinx.coroutines.flow.Flow<SyncEnrollmentRow?>
    @Query("DELETE FROM sync_chain_evidence") suspend fun deleteChainEvidence(): Int
    @Query("DELETE FROM sync_commits") suspend fun deleteCommits(): Int
    @Query("DELETE FROM sync_contents") suspend fun deleteContents(): Int
    @Query("DELETE FROM sync_enrollment WHERE singletonId = 1") suspend fun deleteEnrollment(): Int
    @Query("SELECT COUNT(*) FROM sync_enrollment") suspend fun enrollmentCount(): Int
    @Insert suspend fun insertEnrollment(row: SyncEnrollmentRow)
    @Update suspend fun updateEnrollment(row: SyncEnrollmentRow): Int
    @Query("SELECT * FROM sync_deferred_local WHERE singletonId = 1") suspend fun deferredLocal(): SyncDeferredLocalRow?
    @Query("SELECT COUNT(*) FROM sync_deferred_local") suspend fun deferredCount(): Int
    @Upsert suspend fun upsertDeferredLocal(row: SyncDeferredLocalRow)
    @Query("DELETE FROM sync_deferred_local WHERE singletonId = 1") suspend fun clearDeferredLocal(): Int
    @Query("SELECT * FROM sync_epoch_receipt WHERE singletonId = 1") suspend fun epochReceipt(): SyncEpochReceiptRow?
    @Query("SELECT COUNT(*) FROM sync_epoch_receipt") suspend fun epochReceiptCount(): Int
    @Insert suspend fun insertEpochReceipt(row: SyncEpochReceiptRow)
    @Query("SELECT * FROM sync_recovery_receipt WHERE singletonId = 1") suspend fun recoveryReceipt(): SyncRecoveryReceiptRow?
    @Query("SELECT COUNT(*) FROM sync_recovery_receipt") suspend fun recoveryReceiptCount(): Int
    @Upsert suspend fun upsertRecoveryReceipt(row: SyncRecoveryReceiptRow)
    @Query("SELECT * FROM sync_handoff_observation WHERE singletonId = 1") suspend fun handoffObservation(): SyncHandoffObservationRow?
    @Query("SELECT COUNT(*) FROM sync_handoff_observation") suspend fun handoffObservationCount(): Int
    @Upsert suspend fun upsertHandoffObservation(row: SyncHandoffObservationRow)
    @Query("DELETE FROM sync_handoff_observation WHERE singletonId = 1") suspend fun clearHandoffObservation(): Int
    @Query("SELECT * FROM sync_chain_evidence ORDER BY slot LIMIT 4") suspend fun chainEvidence(): List<SyncChainEvidenceRow>
    @Upsert suspend fun upsertChainEvidence(row: SyncChainEvidenceRow)
    @Query("SELECT * FROM sync_commits ORDER BY id LIMIT :limit") suspend fun commits(limit: Int): List<SyncCommitRow>
    @Insert suspend fun insertCommit(row: SyncCommitRow)
    @Query("UPDATE sync_commits SET remoteVerified = 1 WHERE id = :id AND remoteVerified = 0") suspend fun markVerified(id: String): Int
    @Query("SELECT * FROM sync_contents ORDER BY contentHash LIMIT :limit") suspend fun contents(limit: Int): List<SyncContentRow>
    @Insert suspend fun insertContent(row: SyncContentRow)
    @Query("UPDATE sync_contents SET byteCount = :size, payloadHash = :payloadHash WHERE contentHash = :hash AND byteCount = :oldSize AND payloadHash = :oldPayloadHash")
    suspend fun replaceContentEncoding(hash: String, oldSize: Int, oldPayloadHash: String, size: Int, payloadHash: String): Int
    @Query("DELETE FROM sync_chunks WHERE contentHash = :hash") suspend fun deleteChunks(hash: String): Int
    @Query("SELECT * FROM sync_chunks WHERE contentHash = :hash ORDER BY partIndex LIMIT :limit")
    suspend fun chunks(hash: String, limit: Int): List<SyncChunkRow>
    @Insert suspend fun insertChunk(row: SyncChunkRow)
    @Query("SELECT COUNT(*) FROM sync_chunks") suspend fun chunkCount(): Long
    @Query("SELECT imageHash FROM sync_image_pins WHERE contentHash = :hash ORDER BY imageHash LIMIT :limit")
    suspend fun pins(hash: String, limit: Int): List<String>
    @Query("SELECT COUNT(*) FROM sync_image_pins") suspend fun pinCount(): Long
    @Insert suspend fun insertPins(rows: List<SyncImagePinRow>)
    @Query("SELECT DISTINCT imageHash FROM sync_image_pins") suspend fun allPinnedImages(): List<String>
}
