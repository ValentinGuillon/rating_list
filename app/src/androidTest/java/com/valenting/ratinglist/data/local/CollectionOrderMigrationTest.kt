package com.valenting.ratinglist.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Development builds use the current schema only; exercise a real on-disk reopen. */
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
                sqlite.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(11, it.getInt(0)) }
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
                reopened.openHelper.readableDatabase.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(11, it.getInt(0)) }
                reopened.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            } finally { reopened.close() }
        } finally { context.deleteDatabase(file) }
    }

}
