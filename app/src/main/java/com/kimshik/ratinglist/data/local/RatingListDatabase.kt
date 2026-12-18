package com.kimshik.ratinglist.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [CollectionEntity::class, FieldEntity::class, CardEntity::class, FieldValueEntity::class, RatingOptionEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class RatingListDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao

    companion object {
        @Volatile private var instance: RatingListDatabase? = null
        fun get(context: Context): RatingListDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, RatingListDatabase::class.java, "rating_list.db")
                // No destructive fallback: future schema changes require real migrations.
                .build().also { instance = it }
        }
    }
}
