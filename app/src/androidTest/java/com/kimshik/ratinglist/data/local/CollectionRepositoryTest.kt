package com.kimshik.ratinglist.data.local

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kimshik.ratinglist.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal

@RunWith(AndroidJUnit4::class)
class CollectionRepositoryTest {
    private lateinit var db: RatingListDatabase
    private lateinit var repo: CollectionRepository
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = FieldDraft("Name", FieldType.TEXT, isPrimary = true)
    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        repo = CollectionRepository(db)
    }
    @After fun close() { db.close() }

    @Test fun namesAreScopedAndArchivedNamesReserved() = runBlocking {
        val a = repo.createCollection(" Anime ", listOf(name))
        repo.createCollection("Films", listOf(name))
        repo.createCard(a, "Title")
        repo.setCollectionArchived(a, true)
        try { repo.createCollection("anime", listOf(name)); fail("Duplicate collection accepted") }
        catch (_: SQLiteConstraintException) { }
        repo.setCollectionArchived(a, false)
        try { repo.createCard(a, " TITLE "); fail("Duplicate card accepted") }
        catch (_: SQLiteConstraintException) { }
        val films = repo.collections.first().single { it.name == "Films" }.id
        repo.createCard(films, "Title")
        assertEquals(listOf(1, 1), repo.collections.first().map { it.cardCount })
    }

    @Test fun archiveRetainsValuesAndDeletionCascades() = runBlocking {
        val id = repo.createCollection("Anime", listOf(name, FieldDraft("Rating", FieldType.RATING), FieldDraft("Episodes", FieldType.NUMBER)))
        val snapshot = repo.snapshot(id)!!
        val primary = snapshot.fields.single { it.isPrimary }
        val rating = snapshot.fields.single { it.type == "RATING" }
        val number = snapshot.fields.single { it.type == "NUMBER" }
        val option = snapshot.ratingOptions.first()
        val card = repo.createCard(id, "Title", mapOf(rating.id to FieldValue.Rating(option.id), number.id to FieldValue.Number(BigDecimal("12.5"))))
        repo.updateCollectionSettings(id, rating.id, true, rating.id)
        repo.setFieldArchived(id, rating.id, true)
        val archived = repo.snapshot(id)!!
        assertEquals(primary.id, archived.collection.sortFieldId)
        assertNull(archived.collection.secondaryFieldId)
        assertEquals(2, archived.values.size)
        repo.updateCard(card, "New title", mapOf(number.id to FieldValue.Number(BigDecimal("13"))))
        repo.setFieldArchived(id, rating.id, false)
        assertEquals(option.id, repo.snapshot(id)!!.values.single { it.fieldId == rating.id }.ratingOptionId)
        repo.setFieldArchived(id, rating.id, true)
        repo.deleteCard(card)
        assertTrue(repo.snapshot(id)!!.values.isEmpty())
        val card2 = repo.createCard(id, "Second", mapOf(number.id to FieldValue.Number(BigDecimal.ONE)))
        repo.setFieldArchived(id, rating.id, false)
        repo.updateCard(card2, "Second", mapOf(rating.id to FieldValue.Rating(option.id)))
        repo.deleteField(id, rating.id)
        assertEquals(1, repo.snapshot(id)!!.values.size)
        assertTrue(repo.snapshot(id)!!.ratingOptions.isEmpty())
        repo.deleteCollection(id)
        assertNull(repo.snapshot(id))
        assertNull(db.collectionDao().card(card2))
        assertTrue(db.collectionDao().values(id).isEmpty())
    }

    @Test fun invalidChangesRollback() = runBlocking {
        val id = repo.createCollection("Series", listOf(name, FieldDraft("Period", FieldType.YEAR_PERIOD)))
        val field = repo.snapshot(id)!!.fields.single { it.type == "YEAR_PERIOD" }
        try { repo.createCard(id, "Bad", mapOf(field.id to FieldValue.YearPeriod(2025, 2020))); fail("Invalid year period accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(repo.snapshot(id)!!.cards.isEmpty())
        val other = repo.createCollection("Films", listOf(name))
        try { repo.createCard(other, "Foreign", mapOf(field.id to FieldValue.YearPeriod(2020, 2025))); fail("Foreign field accepted") }
        catch (_: IllegalArgumentException) { }
        assertTrue(repo.snapshot(other)!!.cards.isEmpty())
        try { repo.setFieldArchived(id, repo.snapshot(id)!!.fields.single { it.isPrimary }.id, true); fail("Primary archived") }
        catch (_: IllegalArgumentException) { }
        assertFalse(repo.snapshot(id)!!.fields.single { it.isPrimary }.archived)
    }

    @Test fun creationPersistsPreviewAndRestoresOriginalCollection() = runBlocking {
        val rating = FieldDraft("Rating", FieldType.RATING, ratingLabels = listOf("Great", "Good", "Poor"))
        val id = repo.createCollection("Anime", listOf(name, rating), secondaryFieldIndex = 1)
        val before = repo.snapshot(id)!!
        assertEquals(before.fields.last().id, before.collection.secondaryFieldId)
        assertEquals(before.fields.first().id, before.collection.sortFieldId)
        assertEquals(listOf("Great", "Good", "Poor"), before.ratingOptions.map { it.label })
        val cardId = repo.createCard(id, "Title", mapOf(before.fields.last().id to FieldValue.Rating(before.ratingOptions.first().id)))
        val saved = repo.snapshot(id)!!
        repo.setCollectionArchived(id, true)
        assertTrue(repo.snapshot(id)!!.collection.archived)
        repo.setCollectionArchived(id, false)
        assertEquals(saved, repo.snapshot(id))
        assertEquals(cardId, repo.snapshot(id)!!.cards.single().id)
        try {
            repo.createCollection("Invalid preview", listOf(name), secondaryFieldIndex = 0)
            fail("Primary field accepted as secondary")
        } catch (_: IllegalArgumentException) { }
        try {
            repo.createCollection("Invalid primary position", listOf(rating, name))
            fail("Primary field accepted outside first position")
        } catch (_: IllegalArgumentException) { }
        assertEquals(listOf(id), repo.collections.first().map { it.id })
    }

    @Test fun archivedDeletionIsScopedAndReleasesName() = runBlocking {
        val id = repo.createCollection("Anime", listOf(name, FieldDraft("Rating", FieldType.RATING)))
        val other = repo.createCollection("Films", listOf(name))
        val snapshot = repo.snapshot(id)!!
        val rating = snapshot.fields.single { it.type == "RATING" }
        val cardId = repo.createCard(id, "Title", mapOf(rating.id to FieldValue.Rating(snapshot.ratingOptions.first().id)))
        try {
            repo.deleteArchivedCollection(id)
            fail("Active collection deleted by archived-only action")
        } catch (_: IllegalArgumentException) { }
        assertNotNull(repo.snapshot(id))
        repo.setCollectionArchived(id, true)
        repo.deleteArchivedCollection(id)
        assertNull(repo.snapshot(id))
        assertNull(db.collectionDao().card(cardId))
        assertTrue(db.collectionDao().fields(id).isEmpty())
        assertTrue(db.collectionDao().values(id).isEmpty())
        assertTrue(db.collectionDao().options(id).isEmpty())
        assertNotNull(repo.snapshot(other))
        val recreated = repo.createCollection("anime", listOf(name))
        assertNotEquals(id, recreated)
    }

}
