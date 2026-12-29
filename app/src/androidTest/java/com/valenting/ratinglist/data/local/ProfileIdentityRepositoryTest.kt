package com.valenting.ratinglist.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.backup.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ProfileIdentityRepositoryTest {
    private lateinit var db: RatingListDatabase
    private lateinit var repo: CollectionRepository
    private val prefs = AppPreferences()
    private val primary = FieldDraft("Name", FieldType.TEXT, isPrimary = true)
    @Before fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, RatingListDatabase::class.java).build()
        repo = CollectionRepository(db, reminderDeviceId = CollectionRules.newId(), clockMillis = { 1767225600000L })
    }
    @After fun close() { db.close() }
    private suspend fun status() = repo.initializeProfileState()
    private suspend fun export() = repo.writeBackup(prefs) { ByteArrayOutputStream() }

    @Test fun contentChangesAdvanceOnceAndNoOpsBrowsingAndFailedWritesDoNot() = runBlocking<Unit> {
        val fresh = status()
        assertEquals(0L, fresh.revision); assertFalse(fresh.needsBackup)
        val id = repo.createCollection("First", listOf(primary, FieldDraft("Note", FieldType.TEXT)))
        assertEquals(1L, status().revision)
        val s = repo.snapshot(id)!!
        val primaryId = s.primaryField().id
        val note = s.fields.last().id
        val card = repo.createCard(id, mapOf(primaryId to FieldValue.Text("A")))
        assertEquals(2L, status().revision)
        val before = status()
        repo.updateCard(card, mapOf(primaryId to FieldValue.Text("A")))
        repo.renameCollection(id, "First")
        repo.updateAdvancedSorting(id, ADDED_SORT, true, "DEFAULT")
        repo.updateSearch(id, SearchCodec.encode(mapOf(primaryId to SearchCriterion.Text("A"))))
        assertEquals(before, status())
        assertTrue(runCatching { repo.updateCard(card, mapOf("invalid" to FieldValue.Text("Bad"))) }.isFailure)
        assertEquals(before, status())
        repo.updateCollectionSettings(id, primaryId, false, note)
        assertEquals(3L, status().revision)
        val second = repo.createCollection("Second", listOf(primary))
        repo.reorderCollections(listOf(id, second), listOf(second, id))
        assertEquals(5L, status().revision)
        repo.reorderCollections(listOf(second, id), listOf(second, id))
        assertEquals(5L, status().revision)
        repo.setCollectionArchived(id, true)
        repo.setCollectionArchived(id, true)
        repo.restoreArchivedCollection(id)
        assertEquals(7L, status().revision)
        repo.setFieldArchived(id, note, true)
        repo.setFieldArchived(id, note, false)
        assertEquals(9L, status().revision)
        repo.deleteCard(card)
        repo.deleteCollection(second)
        repo.deleteCollection(id)
        val empty = status()
        assertEquals(12L, empty.revision)
        assertTrue(empty.needsBackup) // Deleting the last collection is still a change.
        assertEquals(fresh.profileId, empty.profileId)
        assertTrue(export().coversCurrent)
        assertFalse(status().needsBackup)
    }

    @Test fun successfulWritesCoverExactSnapshotAndFailedOrOlderWritesNeverClearDirty() = runBlocking<Unit> {
        val id = repo.createCollection("Before", listOf(primary))
        val dirty = status()
        val candidate = repo.exportProfile(prefs)
        assertTrue(status().needsBackup) // Capturing alone is not a successful export.
        assertTrue(runCatching { repo.writeBackup(prefs) { throw IOException("No destination") } }.isFailure)
        assertEquals(dirty, status())
        assertTrue(runCatching { repo.writeBackup(prefs) {
            object : ByteArrayOutputStream() { override fun close() { throw IOException("Close failed") } }
        } }.isFailure)
        assertEquals(dirty, status())
        val stream = object : ByteArrayOutputStream() {
            override fun close() { runBlocking { repo.renameCollection(id, "After") }; super.close() }
        }
        val older = repo.writeBackup(prefs) { stream }
        assertFalse(older.coversCurrent)
        assertEquals(dirty.head, older.metadata.head)
        assertEquals("Before", ProfileBackupCodec.decode(stream.toByteArray()).collections.single().collection.name)
        assertTrue(status().needsBackup)
        assertNotEquals(candidate.metadata!!.backupId, older.metadata.backupId)
        val first = export()
        assertTrue(first.coversCurrent); assertFalse(status().needsBackup)
        val second = export()
        assertEquals(first.metadata.head, second.metadata.head)
        assertNotEquals(first.metadata.backupId, second.metadata.backupId)
        assertEquals(first.metadata.backupId, second.metadata.previousBackupId)
        assertTrue(status().covers(second.metadata))
        assertFalse(status().covers(first.metadata))
    }

    @Test fun replacementRequiresCurrentReceiptAndRestoredIdentityIsPreserved() = runBlocking<Unit> {
        val id = repo.createCollection("Old", listOf(primary))
        val source = repo.exportProfile(prefs)
        val sourceHead = requireNotNull(source.metadata).head
        val first = export()
        repo.renameCollection(id, "New")
        val newer = status()
        assertTrue(runCatching { repo.replaceProfile(source) }.exceptionOrNull() is BackupProtectionRequired)
        assertTrue(runCatching { repo.replaceProfile(source, protection = first.metadata) }.exceptionOrNull() is BackupProtectionRequired)
        assertEquals(newer, status())
        assertEquals("New", repo.snapshot(id)!!.collection.name)
        val receipt = export()
        repo.replaceProfile(source, protection = receipt.metadata)
        assertEquals(sourceHead, status().head)
        assertFalse(status().needsBackup)
        assertEquals("Old", repo.snapshot(id)!!.collection.name)
        val edited = source.copy(collections = source.collections.map { it.copy(collection = it.collection.copy(name = "Edited", nameKey = "edited")) })
        repo.replaceProfile(edited, protection = export().metadata)
        assertTrue(status().needsBackup)
        assertEquals(sourceHead.revision + 1, status().revision)
        assertNotEquals(sourceHead.stateId, status().stateId)
        assertEquals("Edited", repo.snapshot(id)!!.collection.name)
        repo.replaceProfile(ProfileBackup(prefs, emptyList()), protection = export().metadata)
        assertFalse(status().needsBackup)
        repo.replaceProfile(source) // A genuinely empty profile needs no protective export.
        assertEquals(sourceHead, status().head)
    }

    @Test fun reminderConfigurationChangesRevisionButImportActivationDoesNot() = runBlocking<Unit> {
        val id = repo.createCollection("Dates", listOf(primary, FieldDraft("Date", FieldType.DATE)))
        val f = repo.snapshot(id)!!.fields.last()
        val date = PartialDate.decode("@1/12/25")
        val card = repo.createNamedCard(id, "A", mapOf(f.id to FieldValue.Dates(listOf(date))))
        fun entry(s: CollectionSnapshot) = DateEntryMetadataCodec.decode(requireNotNull(s.values.single { it.fieldId == f.id }.dateEntryMetadata)).single()
        val before = status()
        val reminder = DateReminder(PartialDate.decode("@1/12/25/9/0/0"), true, 0, true, null)
        repo.updateDateReminder(card, f.id, date, entry(repo.snapshot(id)!!), reminder)
        assertEquals(before.revision + 1, status().revision)
        val configured = repo.exportProfile(prefs)
        repo.replaceProfile(configured, protection = export().metadata)
        assertNull(entry(repo.snapshot(id)!!).activation)
        val restored = status()
        repo.activateReminders()
        assertNotNull(entry(repo.snapshot(id)!!).activation)
        assertEquals(restored, status())
        repo.updateDateReminder(card, f.id, date, entry(repo.snapshot(id)!!), reminder.copy(enabled = false))
        assertEquals(restored.revision + 1, status().revision)
        assertTrue(status().needsBackup)
    }

    @Test fun verifiedCloudReceiptCoversOnlyItsHeadAndKeepsConcurrentManualProtection() = runBlocking<Unit> {
        val id = repo.createCollection("Cloud", listOf(primary))
        val older = repo.exportProfile(prefs).metadata!!
        repo.renameCollection(id, "Edited")
        assertFalse(repo.recordSuccessfulBackup(older, preserveConcurrentReceipt = true).coversCurrent)
        assertTrue(status().needsBackup)
        val candidate = repo.exportProfile(prefs).metadata!!
        assertTrue(repo.recordSuccessfulBackup(candidate, preserveConcurrentReceipt = true).coversCurrent)
        assertTrue(status().covers(candidate))
        val inFlight = repo.exportProfile(prefs).metadata!!
        val protective = export().metadata
        assertTrue(repo.recordSuccessfulBackup(inFlight, preserveConcurrentReceipt = true).coversCurrent)
        assertTrue(status().covers(protective))
        assertFalse(status().covers(inFlight))
    }

    @Test fun profileIdentityAndCoverageSurviveDatabaseReopen() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val filename = "profile-${CollectionRules.newId()}.db"
        fun open() = Room.databaseBuilder(context, RatingListDatabase::class.java, filename).build()
        try {
            val state = open().let { disk ->
                try {
                    val r = CollectionRepository(disk)
                    r.createCollection("Saved", listOf(primary))
                    r.writeBackup(prefs) { ByteArrayOutputStream() }
                    r.initializeProfileState()
                } finally { disk.close() }
            }
            val reopened = open()
            try {
                val r = CollectionRepository(reopened)
                assertEquals(state, r.initializeProfileState())
                assertFalse(r.initializeProfileState().needsBackup)
                assertEquals(state.head, r.exportProfile(prefs).metadata!!.head)
            } finally { reopened.close() }
        } finally { context.deleteDatabase(filename) }
    }
}
