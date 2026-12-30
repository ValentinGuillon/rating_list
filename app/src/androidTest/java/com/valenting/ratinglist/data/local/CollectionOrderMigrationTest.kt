package com.valenting.ratinglist.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise current-schema on-disk reopen; schema-15 migration is tested separately. */
@RunWith(AndroidJUnit4::class)
class CollectionSchemaTest {
    @Test fun currentSchemaReopensWithChoicesAndArchives() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "schema-test-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, file).build()
        try {
            val first = open()
            val saved = try {
                val repo = CollectionRepository(first)
                val id = repo.createCollection("Schema", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                    FieldDraft("State", FieldType.CHOICE, choiceLabels = listOf("One", "Two")), FieldDraft("Notes", FieldType.LONG_TEXT)))
                val s = repo.snapshot(id)!!
                val choice = s.choiceOptions.first()
                repo.createCard(id, mapOf(s.primaryField().id to FieldValue.Text("Title"), choice.fieldId to FieldValue.Choice(choice.id), s.fields.last().id to FieldValue.Text("Hidden")))
                repo.updateSorting(id, choice.fieldId, true, choice.id)
                repo.setFieldArchived(id, s.fields.last().id, true)
                repo.snapshot(id)!!
            } finally { first.close() }
            val db = open()
            try {
                val repo = CollectionRepository(db)
                assertEquals(saved, repo.snapshot(saved.collection.id))
                val sqlite = db.openHelper.readableDatabase
                sqlite.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                sqlite.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(21, it.getInt(0)) }
                repo.deleteCollection(saved.collection.id)
                assertTrue(db.collectionDao().values(saved.collection.id).isEmpty())
                assertTrue(db.collectionDao().options(saved.collection.id).isEmpty())
                assertTrue(db.collectionDao().cards(saved.collection.id).isEmpty())
            } finally { db.close() }
        } finally { context.deleteDatabase(file) }
    }
    @Test fun currentSchemaReopensWithOrderedTagsAndPersistedFilter() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "tags-schema-test-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, file).build()
        try {
            val first = open()
            val saved = try {
                val repo = CollectionRepository(first)
                val id = repo.createCollection("Tags", listOf(FieldDraft("Genres", FieldType.TAGS, isPrimary = true), FieldDraft("Notes", FieldType.TEXT)))
                val s = repo.snapshot(id)!!
                val field = s.primaryField()
                repo.createCard(id, mapOf(field.id to FieldValue.Tags(listOf("Horror", "Comedy"))))
                repo.createCard(id, mapOf(field.id to FieldValue.Tags(listOf("Drama"))))
                repo.updateSorting(id, field.id, true, TagValues.filterToken(setOf("Horror", "Comedy"), true))
                repo.snapshot(id)!!
            } finally { first.close() }
            val db = open()
            try {
                val repo = CollectionRepository(db)
                val actual = repo.snapshot(saved.collection.id)!!
                assertEquals(saved, actual)
                assertEquals(setOf("Horror", "Comedy"), actual.tagFilter())
                assertTrue(actual.tagFilterRequiresAll())
                assertEquals("Horror\nComedy", actual.primaryRaw(actual.browseCards("").single().id))
                db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { db.close() }
        } finally { context.deleteDatabase(file) }
    }

    @Test fun currentSchemaReopensWithExtendedPeriodsAndPresent() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "period-schema-test-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, file).build()
        val raw = "@1/2/1:@1/3,2000:PRESENT,@3/23/0:@3/2/0,2000:PRESENT"
        try {
            val db = open()
            val saved = try {
                val repo = CollectionRepository(db)
                val id = repo.createCollection("Periods", listOf(FieldDraft("Period", FieldType.PERIOD, isPrimary = true)))
                val field = repo.snapshot(id)!!.primaryField()
                repo.createCard(id, mapOf(field.id to CardValueDraft.parse(FieldType.PERIOD, raw)))
                repo.snapshot(id)!!
            } finally { db.close() }
            val reopened = open()
            try {
                val actual = CollectionRepository(reopened).snapshot(saved.collection.id)!!
                assertEquals(saved, actual)
                assertEquals(raw, actual.primaryRaw(actual.cards.single().id))
                reopened.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { reopened.close() }
        } finally { context.deleteDatabase(file) }
    }

    @Test fun currentSchemaReopensWithIndependentDurationUnitsAndExplicitZero() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "duration-schema-test-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, file).build()
        val raw = "::::135:,1:0::::,2::3:::,:::::0,::::135:"
        try {
            val db = open()
            val saved = try {
                val repo = CollectionRepository(db)
                val id = repo.createCollection("Durations", listOf(FieldDraft("Duration", FieldType.DURATION, isPrimary = true)))
                val field = repo.snapshot(id)!!.primaryField()
                repo.createCard(id, mapOf(field.id to CardValueDraft.parse(FieldType.DURATION, raw)))
                repo.snapshot(id)!!
            } finally { db.close() }
            val reopened = open()
            try {
                val actual = CollectionRepository(reopened).snapshot(saved.collection.id)!!
                assertEquals(saved, actual)
                assertEquals(raw, actual.primaryRaw(actual.cards.single().id))
                reopened.openHelper.readableDatabase.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(21, it.getInt(0)) }
                reopened.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { reopened.close() }
        } finally { context.deleteDatabase(file) }
    }

    @Test fun currentSchemaReopensWithAddedOrderAndMultipleSearchCriteria() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "advanced-schema-test-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, file).build()
        try {
            val db = open()
            val saved = try {
                var timestamp = 1L
                val repo = CollectionRepository(db) { timestamp++ }
                val id = repo.createCollection("Search", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                    FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("S", "A", "B"))))
                val s = repo.snapshot(id)!!
                val rating = s.fields.single { it.type == "CHOICE" }
                val choices = s.choiceOptions.sortedBy { it.position }
                val first = repo.createNamedCard(id, "Zulu", mapOf(rating.id to FieldValue.Choice(choices.first().id)))
                val second = repo.createNamedCard(id, "Alpha", mapOf(rating.id to FieldValue.Choice(choices.last().id)))
                repo.updateNamedCard(first, "Middle")
                repo.updateSearch(id, SearchCodec.encode(mapOf(rating.id to SearchCriterion.Choices(setOf(choices.first().id, choices.last().id)))))
                repo.updateAdvancedSorting(id, ADDED_SORT, true, "DEFAULT")
                repo.snapshot(id)!!.also { actual ->
                    assertEquals(listOf(second, first), actual.advancedBrowse(ADDED_SORT, true, SortOptions.initial(FieldType.TEXT), actual.savedSearch(), java.time.LocalDateTime.of(2026,1,1,0,0)).cards.map { it.id })
                }
            } finally { db.close() }
            val reopened = open()
            try {
                val repo = CollectionRepository(reopened)
                assertEquals(saved, repo.snapshot(saved.collection.id))
                val backup = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
                repo.replaceProfileWithTestBackup(backup)
                assertEquals(saved, repo.snapshot(saved.collection.id))
                reopened.openHelper.readableDatabase.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(21, it.getInt(0)) }
                reopened.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { reopened.close() }
        } finally { context.deleteDatabase(file) }
    }

    @Test fun unknownAddedOrdersSurviveImportEditingAndDiskReopen() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "unknown-order-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, file).build()
        try {
            val db = open()
            val saved = try {
                var timestamp = 1L
                val repo = CollectionRepository(db) { timestamp++ }
                val id = repo.createCollection("Imported listing", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true)))
                val oldA = repo.createNamedCard(id, "Alpha")
                val oldB = repo.createNamedCard(id, "Beta")
                val exported = repo.exportProfile(com.valenting.ratinglist.data.preferences.AppPreferences())
                val imported = exported.copy(collections = exported.collections.map { snapshot ->
                    snapshot.copy(cards = snapshot.cards.map { it.copy(addedAt = null) })
                })
                val codec = com.valenting.ratinglist.data.backup.ProfileBackupCodec
                val decoded = codec.decode(codec.encode(imported))
                assertEquals(imported, decoded)
                repo.replaceProfileWithTestBackup(decoded)
                val unknown = repo.snapshot(id)!!
                assertTrue(unknown.cards.all { it.addedAt == null })
                assertTrue(unknown.advancedBrowse(ADDED_SORT, false, SortOptions.initial(FieldType.TEXT), emptyMap(),
                    java.time.LocalDateTime.of(2026, 1, 1, 0, 0)).randomCandidates.isEmpty())
                val newA = repo.createNamedCard(id, "Zulu")
                val newB = repo.createNamedCard(id, "Gamma")
                repo.updateNamedCard(oldA, "Alpha edited")
                repo.updateNamedCard(newA, "Zulu edited")
                repo.updateAdvancedSorting(id, ADDED_SORT, true, "DEFAULT")
                repo.snapshot(id)!!.also { actual ->
                    assertNull(actual.cards.single { it.id == oldA }.addedAt)
                    assertNull(actual.cards.single { it.id == oldB }.addedAt)
                    assertEquals(3L, requireNotNull(actual.cards.single { it.id == newA }.addedAt))
                    assertEquals(4L, requireNotNull(actual.cards.single { it.id == newB }.addedAt))
                    for (reverse in listOf(false, true)) {
                        val result = actual.advancedBrowse(ADDED_SORT, reverse, SortOptions.initial(FieldType.TEXT), emptyMap(),
                            java.time.LocalDateTime.of(2026, 1, 1, 0, 0))
                        val known = if (reverse) listOf(newB, newA) else listOf(newA, newB)
                        assertEquals(known + listOf(oldA, oldB), result.cards.map { it.id })
                        assertEquals(known, result.randomCandidates.map { it.id })
                    }
                }
            } finally { db.close() }
            val reopened = open()
            try {
                val repo = CollectionRepository(reopened)
                assertEquals(saved, repo.snapshot(saved.collection.id))
                val sqlite = reopened.openHelper.readableDatabase
                sqlite.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                sqlite.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(21, it.getInt(0)) }
            } finally { reopened.close() }
        } finally { context.deleteDatabase(file) }
    }

}
