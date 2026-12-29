package com.valenting.ratinglist.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [CollectionEntity::class, FieldEntity::class, CardEntity::class, FieldValueEntity::class, ChoiceOptionEntity::class, ProfileStateEntity::class],
    version = 15,
    exportSchema = true,
)
abstract class RatingListDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao

    companion object {
        @Volatile private var instance: RatingListDatabase? = null
        fun get(context: Context): RatingListDatabase = instance ?: synchronized(this) {
            // Development builds use only the current schema. A schema change requires
            // an explicitly requested reset of the debug app, never silent data loss.
            instance ?: Room.databaseBuilder(context.applicationContext, RatingListDatabase::class.java, "rating_list.db")
                .build().also { instance = it }
        }
    }
}
