package com.valenting.ratinglist.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [CollectionEntity::class, FieldEntity::class, CardEntity::class, FieldValueEntity::class, RatingOptionEntity::class],
    version = 7,
    exportSchema = true,
)
abstract class RatingListDatabase : RoomDatabase() {
    abstract fun collectionDao(): CollectionDao

    companion object {
        // Preserve existing IDs and every related row. V1 had no creation timestamp;
        // its surviving SQLite row IDs provide the original insertion sequence.
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE collections SET creationOrder = rowid")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE collections ADD COLUMN sortStatus TEXT")
            }
        }

        // Content-only migration; stable field IDs, archive flags and every other column survive.
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE field_values SET textValue = CAST(firstYear AS TEXT), firstYear = NULL WHERE fieldId IN (SELECT id FROM fields WHERE type = 'YEAR')")
                db.execSQL("UPDATE fields SET type = 'DATE' WHERE type IN ('YEAR', 'MONTH_YEAR')")
                db.execSQL("UPDATE fields SET type = 'DATES' WHERE type = 'YEARS'")
            }
        }

        // Preserve the original precision and stable IDs, including archived periods.
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE field_values SET textValue = CAST(firstYear AS TEXT) || ':' || CAST(latestYear AS TEXT), firstYear = NULL, latestYear = NULL WHERE fieldId IN (SELECT id FROM fields WHERE type = 'YEAR_PERIOD')")
                db.execSQL("UPDATE fields SET type = 'PERIOD' WHERE type = 'YEAR_PERIOD'")
            }
        }

        // Singleton encodings are already canonical one-item lists. Only the type tags change.
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE fields SET type = 'DATE' WHERE type = 'DATES'")
                db.execSQL("UPDATE fields SET type = 'PERIOD' WHERE type = 'PERIODS'")
            }
        }

        // Names are labels, not identities. Keep lookup indexes and all foreign keys.
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX index_collections_nameKey")
                db.execSQL("CREATE INDEX index_collections_nameKey ON collections (nameKey)")
                db.execSQL("DROP INDEX index_fields_collectionId_nameKey")
                db.execSQL("CREATE INDEX index_fields_collectionId_nameKey ON fields (collectionId, nameKey)")
                db.execSQL("DROP INDEX index_cards_collectionId_nameKey")
                db.execSQL("CREATE INDEX index_cards_collectionId_nameKey ON cards (collectionId, nameKey)")
            }
        }

        @Volatile private var instance: RatingListDatabase? = null
        fun get(context: Context): RatingListDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, RatingListDatabase::class.java, "rating_list.db")
                // No destructive fallback: future schema changes require real migrations.
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7)
                .build().also { instance = it }
        }
    }
}
