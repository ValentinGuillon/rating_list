package com.valenting.ratinglist.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.valenting.ratinglist.data.sync.*

@Database(
    entities = [CollectionEntity::class, FieldEntity::class, CardEntity::class, FieldValueEntity::class, ChoiceOptionEntity::class, ProfileStateEntity::class,
        SyncEnrollmentRow::class, SyncContentRow::class, SyncChunkRow::class, SyncCommitRow::class, SyncImagePinRow::class, SyncDeferredLocalRow::class, SyncEpochReceiptRow::class, SyncRecoveryReceiptRow::class, SyncHandoffObservationRow::class, SyncChainEvidenceRow::class],
    version = 21,
    exportSchema = true,
)
abstract class RatingListDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao
    abstract fun syncJournalDao(): SyncJournalDao

    companion object {
        @Volatile private var instance: RatingListDatabase? = null
        fun get(context: Context): RatingListDatabase = instance ?: synchronized(this) {
            // Preserve existing schema-15 profiles; older unsupported schemas
            // still fail closed, never use a destructive fallback.
            instance ?: Room.databaseBuilder(context.applicationContext, RatingListDatabase::class.java, "rating_list.db")
                .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21)
                .build().also { instance = it }
        }
    }
}
