package com.valenting.ratinglist.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.valenting.ratinglist.data.sync.*

@Database(
    entities = [CollectionEntity::class, FieldEntity::class, CardEntity::class, FieldValueEntity::class, ChoiceOptionEntity::class, ProfileStateEntity::class,
        SyncEnrollmentRow::class, SyncContentRow::class, SyncChunkRow::class, SyncCommitRow::class, SyncImagePinRow::class, SyncDeferredLocalRow::class, SyncChainEvidenceRow::class],
    version = 1,
    exportSchema = true,
)
abstract class RatingListDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao
    abstract fun syncJournalDao(): SyncJournalDao

    companion object {
        @Volatile private var instance: RatingListDatabase? = null
        fun get(context: Context): RatingListDatabase = instance ?: synchronized(this) {
            // Initial public schema. Unknown versions fail closed; future
            // supported upgrades must provide explicit migrations.
            instance ?: Room.databaseBuilder(context.applicationContext, RatingListDatabase::class.java, "rating_list.db")
                .build().also { instance = it }
        }
    }
}
