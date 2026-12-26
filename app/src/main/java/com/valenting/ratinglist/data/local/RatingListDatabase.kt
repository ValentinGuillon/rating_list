package com.valenting.ratinglist.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [CollectionEntity::class, FieldEntity::class, CardEntity::class, FieldValueEntity::class, RatingOptionEntity::class],
    version = 8,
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

        // Card identity is independent of the primary designation. Rebuild the child
        // table before dropping its parent: SQLite foreign-key cascades stay enabled.
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Reject contradictory legacy state instead of overwriting content.
                db.query("""SELECT c.id FROM collections c WHERE
                    (SELECT COUNT(*) FROM fields f WHERE f.collectionId = c.id AND f.isPrimary = 1) != 1
                    OR NOT EXISTS (SELECT 1 FROM fields f WHERE f.collectionId = c.id AND f.isPrimary = 1
                        AND f.archived = 0 AND f.sortable = 1 AND f.type = 'TEXT')""").use {
                    check(!it.moveToFirst()) { "Invalid legacy primary field" }
                }
                db.query("SELECT v.cardId FROM field_values v JOIN fields f ON v.fieldId = f.id WHERE f.isPrimary = 1").use {
                    check(!it.moveToFirst()) { "Conflicting legacy primary value" }
                }
                db.query("SELECT id, name FROM cards").use {
                    while (it.moveToNext()) {
                        val name = it.getString(1)
                        check(com.valenting.ratinglist.domain.CollectionRules.name(name) == name) { "Invalid legacy card name" }
                    }
                }
                db.execSQL("""INSERT INTO field_values (cardId, fieldId, collectionId, textValue)
                    SELECT k.id, f.id, k.collectionId, k.name FROM cards k
                    JOIN fields f ON f.collectionId = k.collectionId AND f.isPrimary = 1""")
                db.execSQL("CREATE TEMP TABLE saved_field_values AS SELECT * FROM field_values")
                db.execSQL("DROP TABLE field_values")
                db.execSQL("""CREATE TABLE cards_v8 (id TEXT NOT NULL, collectionId TEXT NOT NULL,
                    PRIMARY KEY(id), FOREIGN KEY(collectionId) REFERENCES collections(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("INSERT INTO cards_v8 (id, collectionId) SELECT id, collectionId FROM cards")
                db.execSQL("DROP TABLE cards")
                db.execSQL("ALTER TABLE cards_v8 RENAME TO cards")
                db.execSQL("CREATE UNIQUE INDEX index_cards_collectionId_id ON cards(collectionId, id)")
                db.execSQL("""CREATE TABLE field_values (cardId TEXT NOT NULL, fieldId TEXT NOT NULL, collectionId TEXT NOT NULL,
                    textValue TEXT, numberValue TEXT, firstYear INTEGER, latestYear INTEGER, ratingOptionId TEXT, statusValue TEXT,
                    PRIMARY KEY(cardId, fieldId),
                    FOREIGN KEY(collectionId, cardId) REFERENCES cards(collectionId, id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(collectionId, fieldId) REFERENCES fields(collectionId, id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(fieldId, ratingOptionId) REFERENCES rating_options(fieldId, id) ON UPDATE NO ACTION ON DELETE NO ACTION)""")
                db.execSQL("""INSERT INTO field_values (cardId, fieldId, collectionId, textValue, numberValue, firstYear, latestYear, ratingOptionId, statusValue)
                    SELECT cardId, fieldId, collectionId, textValue, numberValue, firstYear, latestYear, ratingOptionId, statusValue FROM saved_field_values""")
                db.execSQL("DROP TABLE saved_field_values")
                db.execSQL("CREATE INDEX index_field_values_collectionId_cardId ON field_values(collectionId, cardId)")
                db.execSQL("CREATE INDEX index_field_values_collectionId_fieldId ON field_values(collectionId, fieldId)")
                db.execSQL("CREATE INDEX index_field_values_fieldId_ratingOptionId ON field_values(fieldId, ratingOptionId)")
                // Old profiles could have a reordered primary. Preserve relative order of
                // all other fields. Use a materialized mapping (works on pre-window SQLite).
                db.execSQL("""CREATE TEMP TABLE primary_positions AS SELECT f.id,
                    CASE WHEN f.isPrimary = 1 THEN 0 ELSE 1 + (SELECT COUNT(*) FROM fields g
                        WHERE g.collectionId = f.collectionId AND g.isPrimary = 0
                        AND (g.position < f.position OR (g.position = f.position AND g.id < f.id))) END AS newPosition
                    FROM fields f WHERE EXISTS (SELECT 1 FROM fields x WHERE x.collectionId = f.collectionId
                        AND ((x.isPrimary = 1 AND x.position != 0) OR (x.isPrimary = 0 AND x.position = 0)))""")
                db.execSQL("UPDATE fields SET position = (SELECT newPosition FROM primary_positions WHERE id = fields.id) WHERE id IN (SELECT id FROM primary_positions)")
                db.execSQL("DROP TABLE primary_positions")
                db.query("PRAGMA foreign_key_check").use { check(!it.moveToFirst()) { "Migration foreign-key violation" } }
            }
        }

        @Volatile private var instance: RatingListDatabase? = null
        fun get(context: Context): RatingListDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, RatingListDatabase::class.java, "rating_list.db")
                // No destructive fallback: future schema changes require real migrations.
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
                .build().also { instance = it }
        }
    }
}
