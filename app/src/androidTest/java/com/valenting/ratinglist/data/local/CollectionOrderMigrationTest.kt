package com.valenting.ratinglist.data.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.valenting.ratinglist.domain.FieldDraft
import com.valenting.ratinglist.domain.FieldType
import java.util.UUID

/** An isolated legacy database, never the application's rating_list.db. */
@RunWith(AndroidJUnit4::class)
class CollectionOrderMigrationTest {
    @Test fun migrationPreservesLegacyRowsAndTheirInsertionOrder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-test-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                // The version-1 schema, matching the original five Room entities.
                legacySchema.forEach { old.execSQL(it) }
                old.execSQL("INSERT INTO collections VALUES ('first', 'Zulu', 'zulu', 1, 'title', 0, 'rating')")
                old.execSQL("INSERT INTO collections VALUES ('second', 'Alpha', 'alpha', 0, NULL, 0, NULL)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('rating', 'first', 'Rating', 'rating', 'RATING', 1, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('review', 'first', 'Review', 'review', 'LONG_TEXT', 2, 0, 0, 1)")
                old.execSQL("INSERT INTO fields VALUES ('title2', 'second', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO cards VALUES ('card', 'first', 'A film', 'a film')")
                old.execSQL("INSERT INTO rating_options VALUES ('a', 'rating', 'A', 'a', 0)")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, ratingOptionId) VALUES ('card', 'rating', 'first', 'a')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'review', 'first', 'Original review')")
                old.version = 1
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
                .addMigrations(RatingListDatabase.MIGRATION_1_2, RatingListDatabase.MIGRATION_2_3, RatingListDatabase.MIGRATION_3_4, RatingListDatabase.MIGRATION_4_5, RatingListDatabase.MIGRATION_5_6, RatingListDatabase.MIGRATION_6_7, RatingListDatabase.MIGRATION_7_8).build()
            try {
                val repo = CollectionRepository(db)
                assertEquals(listOf("first", "second"), repo.collections.first().map { it.id })
                val saved = repo.snapshot("first")!!
                assertTrue(saved.collection.archived)
                assertEquals(1L, saved.collection.creationOrder)
                assertNull(saved.collection.sortStatus)
                assertEquals("card", saved.cards.single().id)
                assertEquals("a", saved.values.single { it.fieldId == "rating" }.ratingOptionId)
                assertEquals("Original review", saved.values.single { it.fieldId == "review" }.textValue)
                assertTrue(saved.fields.single { it.id == "review" }.archived)
                repo.setCollectionArchived("first", false)
                val third = repo.createCollection("Beta", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true)))
                assertEquals(listOf("first", "second", third), repo.collections.first().map { it.id })
                assertEquals(3L, repo.snapshot(third)!!.collection.creationOrder)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun versionTwoMigrationPreservesSortAndAllowsPersistingStatusFilter() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "status-migration-test-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                legacySchema.forEach { old.execSQL(it) }
                old.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
                old.execSQL("INSERT INTO collections VALUES ('first', 'Shows', 'shows', 0, 'status', 1, NULL, 42)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('status', 'first', 'Status', 'status', 'STATUS', 1, 1, 0, 0)")
                old.execSQL("INSERT INTO cards VALUES ('card', 'first', 'A show', 'a show')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, statusValue) VALUES ('card', 'status', 'first', 'ONGOING')")
                old.version = 2
            }
            fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
                .addMigrations(RatingListDatabase.MIGRATION_1_2, RatingListDatabase.MIGRATION_2_3, RatingListDatabase.MIGRATION_3_4, RatingListDatabase.MIGRATION_4_5, RatingListDatabase.MIGRATION_5_6, RatingListDatabase.MIGRATION_6_7, RatingListDatabase.MIGRATION_7_8).build()
            val db = open()
            try {
                val repo = CollectionRepository(db)
                val before = repo.snapshot("first")!!
                assertEquals(42L, before.collection.creationOrder)
                assertEquals("status", before.collection.sortFieldId)
                assertTrue(before.collection.descending)
                assertNull(before.collection.sortStatus)
                assertEquals("ONGOING", before.values.single { it.fieldId == "status" }.statusValue)
                repo.updateSorting("first", "status", false, com.valenting.ratinglist.domain.ItemStatus.ONGOING)
            } finally { db.close() }
            val reopened = open()
            try {
                val saved = CollectionRepository(reopened).snapshot("first")!!
                assertEquals("ONGOING", saved.collection.sortStatus)
                assertEquals(listOf("card"), saved.browseCards("").map { it.id })
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun versionThreeDateMigrationPreservesPrecisionAndArchivedFields() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "dates-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                legacySchema.forEach { old.execSQL(it) }
                old.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
                old.execSQL("ALTER TABLE collections ADD COLUMN sortStatus TEXT")
                old.execSQL("INSERT INTO collections VALUES ('first', 'Films', 'films', 0, 'y', 0, 'my', 42, NULL)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('y', 'first', 'Year', 'year', 'YEAR', 1, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('my', 'first', 'Month', 'month', 'MONTH_YEAR', 2, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('ys', 'first', 'Years', 'years', 'YEARS', 3, 1, 0, 1)")
                old.execSQL("INSERT INTO fields VALUES ('p', 'first', 'Period', 'period', 'YEAR_PERIOD', 4, 1, 0, 0)")
                old.execSQL("INSERT INTO cards VALUES ('card', 'first', 'Film', 'film')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, firstYear) VALUES ('card', 'y', 'first', 2024)")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'my', 'first', '2024-04')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'ys', 'first', '1,2001,2024')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, firstYear, latestYear) VALUES ('card', 'p', 'first', 2001, 2024)")
                old.version = 3
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(RatingListDatabase.MIGRATION_3_4, RatingListDatabase.MIGRATION_4_5, RatingListDatabase.MIGRATION_5_6, RatingListDatabase.MIGRATION_6_7, RatingListDatabase.MIGRATION_7_8).build()
            try {
                val repo = CollectionRepository(db)
                val s = repo.snapshot("first")!!
                val fields = s.fields.associateBy { it.id }; val values = s.values.associateBy { it.fieldId }
                assertEquals("DATE", fields.getValue("y").type)
                assertEquals("2024", values.getValue("y").textValue)
                assertNull(values.getValue("y").firstYear)
                assertEquals("DATE", fields.getValue("my").type)
                assertEquals("2024-04", values.getValue("my").textValue)
                assertEquals("DATE", fields.getValue("ys").type)
                assertEquals("1,2001,2024", values.getValue("ys").textValue)
                assertTrue(fields.getValue("ys").archived)
                assertEquals("PERIOD", fields.getValue("p").type)
                assertEquals("2001:2024", values.getValue("p").textValue)
                assertNull(values.getValue("p").firstYear)
                assertNull(values.getValue("p").latestYear)
                assertEquals("y", s.collection.sortFieldId)
                assertEquals("my", s.collection.secondaryFieldId)
                assertEquals(42L, s.collection.creationOrder)
                repo.updateNamedCard("card", "Film", mapOf("y" to com.valenting.ratinglist.domain.FieldValue.Date(com.valenting.ratinglist.domain.PartialDate(2024, 2, 29))))
                assertEquals("2024-02-29", repo.snapshot("first")!!.values.single { it.fieldId == "y" }.textValue)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun versionFourPeriodMigrationPreservesArchivedValuesAndSort() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "period-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                legacySchema.forEach { old.execSQL(it) }
                old.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
                old.execSQL("ALTER TABLE collections ADD COLUMN sortStatus TEXT")
                old.execSQL("INSERT INTO collections VALUES ('first', 'Shows', 'shows', 0, 'p', 1, 'p', 42, NULL)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('p', 'first', 'Period', 'period', 'YEAR_PERIOD', 1, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('oldp', 'first', 'Old period', 'old period', 'YEAR_PERIOD', 2, 1, 0, 1)")
                old.execSQL("INSERT INTO fields VALUES ('d', 'first', 'Date', 'date', 'DATE', 3, 1, 0, 0)")
                old.execSQL("INSERT INTO cards VALUES ('card', 'first', 'Show', 'show')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, firstYear, latestYear) VALUES ('card', 'p', 'first', 2001, 2024)")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, firstYear, latestYear) VALUES ('card', 'oldp', 'first', 1, 9999)")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'd', 'first', '2024-02-29')")
                old.version = 4
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(RatingListDatabase.MIGRATION_4_5, RatingListDatabase.MIGRATION_5_6, RatingListDatabase.MIGRATION_6_7, RatingListDatabase.MIGRATION_7_8).build()
            try {
                val repo = CollectionRepository(db)
                val saved = repo.snapshot("first")!!
                assertEquals("PERIOD", saved.fields.single { it.id == "p" }.type)
                assertEquals("PERIOD", saved.fields.single { it.id == "oldp" }.type)
                assertTrue(saved.fields.single { it.id == "oldp" }.archived)
                assertEquals("2001:2024", saved.values.single { it.fieldId == "p" }.textValue)
                assertEquals("1:9999", saved.values.single { it.fieldId == "oldp" }.textValue)
                assertNull(saved.values.single { it.fieldId == "p" }.firstYear)
                assertNull(saved.values.single { it.fieldId == "oldp" }.latestYear)
                assertEquals("2024-02-29", saved.values.single { it.fieldId == "d" }.textValue)
                assertEquals("p", saved.collection.sortFieldId)
                assertEquals("p", saved.collection.secondaryFieldId)
                assertTrue(saved.collection.descending)
                assertEquals(42L, saved.collection.creationOrder)
                assertEquals(listOf("card"), saved.browseCards("").map { it.id })
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun versionFiveMergesDateAndPeriodTypesWithoutChangingValues() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "unified-list-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                legacySchema.forEach { old.execSQL(it) }
                old.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
                old.execSQL("ALTER TABLE collections ADD COLUMN sortStatus TEXT")
                old.execSQL("INSERT INTO collections VALUES ('first', 'Shows', 'shows', 0, 'ds', 1, 'p', 42, NULL)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('d', 'first', 'Date', 'date', 'DATE', 1, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('ds', 'first', 'Dates', 'dates', 'DATES', 2, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('p', 'first', 'Period', 'period', 'PERIOD', 3, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('ps', 'first', 'Periods', 'periods', 'PERIODS', 4, 1, 0, 1)")
                old.execSQL("INSERT INTO cards VALUES ('card', 'first', 'Show', 'show')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'd', 'first', '2024-02-29')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'ds', 'first', '2001,2024-04')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'p', 'first', '2024-02-29:2025-03')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'ps', 'first', '2001:2004,2024-02-29:2025-03')")
                old.version = 5
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(RatingListDatabase.MIGRATION_5_6, RatingListDatabase.MIGRATION_6_7, RatingListDatabase.MIGRATION_7_8).build()
            try {
                val repo = CollectionRepository(db)
                val saved = repo.snapshot("first")!!
                assertEquals(listOf("DATE", "DATE", "PERIOD", "PERIOD"), listOf("d", "ds", "p", "ps").map { id -> saved.fields.single { it.id == id }.type })
                assertEquals(mapOf("title" to "Show", "d" to "2024-02-29", "ds" to "2001,2024-04", "p" to "2024-02-29:2025-03", "ps" to "2001:2004,2024-02-29:2025-03"), saved.values.associate { it.fieldId to it.textValue })
                assertTrue(saved.fields.single { it.id == "ps" }.archived)
                assertEquals("ds", saved.collection.sortFieldId)
                assertEquals("p", saved.collection.secondaryFieldId)
                assertTrue(saved.collection.descending)
                assertEquals(42L, saved.collection.creationOrder)
                repo.setFieldArchived("first", "ps", false)
                assertEquals("2001:2004,2024-02-29:2025-03", repo.snapshot("first")!!.cardDraft("card")["ps"])
                assertEquals(listOf("card"), saved.browseCards("").map { it.id })
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun versionSixMigrationAllowsDuplicateNamesWithoutMergingOrLosingRows() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "duplicate-name-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                legacySchema.forEach { old.execSQL(it) }
                old.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
                old.execSQL("ALTER TABLE collections ADD COLUMN sortStatus TEXT")
                old.execSQL("INSERT INTO collections VALUES ('first', 'Shows', 'shows', 1, 'title', 0, 'rating', 42, NULL)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('rating', 'first', 'Rating', 'rating', 'RATING', 1, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('note', 'first', 'Note', 'note', 'LONG_TEXT', 2, 0, 0, 1)")
                old.execSQL("INSERT INTO cards VALUES ('card', 'first', 'Show', 'show')")
                old.execSQL("INSERT INTO rating_options VALUES ('a', 'rating', 'A', 'a', 0)")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, ratingOptionId) VALUES ('card', 'rating', 'first', 'a')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('card', 'note', 'first', 'original')")
                old.version = 6
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
                .addMigrations(RatingListDatabase.MIGRATION_6_7, RatingListDatabase.MIGRATION_7_8).build()
            try {
                val repo = CollectionRepository(db)
                val before = repo.snapshot("first")!!
                assertEquals(42L, before.collection.creationOrder)
                assertTrue(before.collection.archived)
                assertEquals("a", before.values.single { it.fieldId == "rating" }.ratingOptionId)
                assertEquals("original", before.values.single { it.fieldId == "note" }.textValue)
                val second = repo.createCollection("Shows", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Title", FieldType.TEXT)))
                assertEquals(2, repo.snapshot(second)!!.fields.size)
                repo.restoreArchivedCollection("first")
                val duplicate = repo.createNamedCard("first", "Show")
                assertNotEquals("card", duplicate)
                val after = repo.snapshot("first")!!
                assertEquals(before.values.toSet(), after.values.filterNot { it.cardId == duplicate }.toSet())
                assertEquals("Show", after.primaryRaw(duplicate))
                assertEquals(before.fields, after.fields)
                assertEquals(before.ratingOptions, after.ratingOptions)
                assertEquals(listOf("first", second), repo.collections.first().map { it.id })
                assertEquals(2, after.cards.size)
                repo.deleteCard(duplicate)
                assertEquals(before.values.toSet(), repo.snapshot("first")!!.values.toSet())
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    /** Exact v7 layout: v1 tables plus the two added columns and v7 nonunique indexes. */
    private fun createVersionSeven(db: SQLiteDatabase) {
        legacySchema.forEach { db.execSQL(it) }
        db.execSQL("ALTER TABLE collections ADD COLUMN creationOrder INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE collections ADD COLUMN sortStatus TEXT")
        for ((table, columns) in listOf("collections" to "nameKey", "fields" to "collectionId, nameKey", "cards" to "collectionId, nameKey")) {
            val index = "index_${table}_${columns.replace(", ", "_")}"
            db.execSQL("DROP INDEX $index")
            db.execSQL("CREATE INDEX $index ON $table($columns)")
        }
        db.version = 7
    }

    @Test fun versionSevenMigrationPreservesDuplicateCardsArchivedContentAndRatingForeignKeys() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "typed-primary-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                old.setForeignKeyConstraintsEnabled(true)
                createVersionSeven(old)
                old.execSQL("INSERT INTO collections VALUES ('first', 'Shows', 'shows', 1, 'rating', 1, 'note', 42, NULL)")
                old.execSQL("INSERT INTO collections VALUES ('second', 'Shows', 'shows', 0, 'title2', 0, NULL, 43, NULL)")
                // A historically reordered primary and a duplicate name in an archived collection.
                old.execSQL("INSERT INTO fields VALUES ('rating', 'first', 'Rating', 'rating', 'RATING', 0, 1, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'first', 'Title', 'title', 'TEXT', 1, 1, 1, 0)")
                old.execSQL("INSERT INTO fields VALUES ('note', 'first', 'Notes', 'notes', 'LONG_TEXT', 2, 0, 0, 0)")
                old.execSQL("INSERT INTO fields VALUES ('archive', 'first', 'Old', 'old', 'NUMBER', 3, 0, 0, 1)")
                old.execSQL("INSERT INTO fields VALUES ('title2', 'second', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO cards VALUES ('a', 'first', 'Été', 'été')")
                old.execSQL("INSERT INTO cards VALUES ('b', 'first', 'Été', 'été')")
                old.execSQL("INSERT INTO cards VALUES ('c', 'second', 'Another', 'another')")
                old.execSQL("INSERT INTO rating_options VALUES ('s', 'rating', 'S', 's', 0)")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, ratingOptionId) VALUES ('a', 'rating', 'first', 's')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, numberValue) VALUES ('a', 'archive', 'first', '123.45')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('b', 'note', 'first', 'Original')")
            }
            fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(RatingListDatabase.MIGRATION_7_8).build()
            val db = open()
            try {
                val repo = CollectionRepository(db)
                val first = repo.snapshot("first")!!
                assertEquals(listOf("a", "b"), first.cards.map { it.id })
                assertEquals(listOf("Été", "Été"), first.cards.map { first.primaryRaw(it.id) })
                assertEquals(listOf("title", "rating", "note", "archive"), first.fields.map { it.id })
                assertEquals(listOf(0, 1, 2, 3), first.fields.map { it.position })
                assertTrue(first.collection.archived)
                assertTrue(first.fields.single { it.id == "archive" }.archived)
                assertEquals("123.45", first.values.single { it.fieldId == "archive" }.numberValue)
                assertEquals("Original", first.values.single { it.fieldId == "note" }.textValue)
                assertEquals("s", first.values.single { it.fieldId == "rating" }.ratingOptionId)
                assertEquals("s", first.ratingOptions.single().id)
                assertEquals("rating", first.collection.sortFieldId)
                assertTrue(first.collection.descending)
                assertEquals("note", first.collection.secondaryFieldId)
                assertEquals(42L, first.collection.creationOrder)
                assertEquals("Another", repo.snapshot("second")!!.primaryRaw("c"))
                db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                repo.restoreArchivedCollection("first")
                repo.deleteCard("a")
                assertEquals(setOf("b"), repo.snapshot("first")!!.values.map { it.cardId }.toSet())
                repo.deleteCollection("first")
                assertNotNull(repo.snapshot("second"))
            } finally { db.close() }
            val reopened = open()
            try { assertEquals("Another", CollectionRepository(reopened).snapshot("second")!!.primaryRaw("c")) }
            finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun conflictingVersionSevenPrimaryValueRollsBackMigration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "typed-primary-conflict-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                createVersionSeven(old)
                old.execSQL("INSERT INTO collections VALUES ('c', 'Shows', 'shows', 0, 'title', 0, NULL, 1, NULL)")
                old.execSQL("INSERT INTO fields VALUES ('title', 'c', 'Title', 'title', 'TEXT', 0, 1, 1, 0)")
                old.execSQL("INSERT INTO cards VALUES ('a', 'c', 'Original', 'original')")
                old.execSQL("INSERT INTO field_values (cardId, fieldId, collectionId, textValue) VALUES ('a', 'title', 'c', 'Conflict')")
            }
            val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(RatingListDatabase.MIGRATION_7_8).build()
            try { assertTrue(runCatching { db.openHelper.writableDatabase }.isFailure) }
            finally { db.close() }
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                assertEquals(7, old.version)
                old.rawQuery("SELECT name FROM cards WHERE id = 'a'", null).use { assertTrue(it.moveToFirst()); assertEquals("Original", it.getString(0)) }
                old.rawQuery("SELECT textValue FROM field_values WHERE cardId = 'a'", null).use { assertTrue(it.moveToFirst()); assertEquals("Conflict", it.getString(0)) }
            }
        } finally { context.deleteDatabase(name) }
    }

    private val legacySchema = listOf(
        "CREATE TABLE collections (id TEXT NOT NULL, name TEXT NOT NULL, nameKey TEXT NOT NULL, archived INTEGER NOT NULL, sortFieldId TEXT, descending INTEGER NOT NULL, secondaryFieldId TEXT, PRIMARY KEY(id))",
        "CREATE UNIQUE INDEX index_collections_nameKey ON collections(nameKey)",
        "CREATE TABLE fields (id TEXT NOT NULL, collectionId TEXT NOT NULL, name TEXT NOT NULL, nameKey TEXT NOT NULL, type TEXT NOT NULL, position INTEGER NOT NULL, sortable INTEGER NOT NULL, isPrimary INTEGER NOT NULL, archived INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(collectionId) REFERENCES collections(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX index_fields_collectionId_nameKey ON fields(collectionId, nameKey)",
        "CREATE UNIQUE INDEX index_fields_collectionId_id ON fields(collectionId, id)",
        "CREATE TABLE cards (id TEXT NOT NULL, collectionId TEXT NOT NULL, name TEXT NOT NULL, nameKey TEXT NOT NULL, PRIMARY KEY(id), FOREIGN KEY(collectionId) REFERENCES collections(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX index_cards_collectionId_nameKey ON cards(collectionId, nameKey)",
        "CREATE UNIQUE INDEX index_cards_collectionId_id ON cards(collectionId, id)",
        "CREATE TABLE rating_options (id TEXT NOT NULL, fieldId TEXT NOT NULL, label TEXT NOT NULL, labelKey TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(id), FOREIGN KEY(fieldId) REFERENCES fields(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
        "CREATE UNIQUE INDEX index_rating_options_fieldId_labelKey ON rating_options(fieldId, labelKey)",
        "CREATE UNIQUE INDEX index_rating_options_fieldId_id ON rating_options(fieldId, id)",
        "CREATE TABLE field_values (cardId TEXT NOT NULL, fieldId TEXT NOT NULL, collectionId TEXT NOT NULL, textValue TEXT, numberValue TEXT, firstYear INTEGER, latestYear INTEGER, ratingOptionId TEXT, statusValue TEXT, PRIMARY KEY(cardId, fieldId), FOREIGN KEY(collectionId,cardId) REFERENCES cards(collectionId,id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(collectionId,fieldId) REFERENCES fields(collectionId,id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(fieldId,ratingOptionId) REFERENCES rating_options(fieldId,id) ON UPDATE NO ACTION ON DELETE NO ACTION)",
        "CREATE INDEX index_field_values_collectionId_cardId ON field_values(collectionId, cardId)",
        "CREATE INDEX index_field_values_collectionId_fieldId ON field_values(collectionId, fieldId)",
        "CREATE INDEX index_field_values_fieldId_ratingOptionId ON field_values(fieldId, ratingOptionId)",
    )
}
