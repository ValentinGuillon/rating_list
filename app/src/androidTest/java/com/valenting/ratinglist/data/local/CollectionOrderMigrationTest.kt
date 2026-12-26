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
    @Test fun currentSchemaReopensWithChoicesAndArchives() = runBlocking {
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
                sqlite.query("PRAGMA user_version").use { assertTrue(it.moveToFirst()); assertEquals(9, it.getInt(0)) }
                repo.deleteCollection(saved.collection.id)
                assertTrue(db.collectionDao().values(saved.collection.id).isEmpty())
                assertTrue(db.collectionDao().options(saved.collection.id).isEmpty())
                assertTrue(db.collectionDao().cards(saved.collection.id).isEmpty())
            } finally { db.close() }
        } finally { context.deleteDatabase(file) }
        Unit
    }
}
