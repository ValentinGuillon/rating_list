package com.valenting.ratinglist.data.sync

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldDraft
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.FieldValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class SyncJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
        .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
    private suspend fun seed(repo: CollectionRepository): String = repo.createCollection("Films",
        listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
    private suspend fun enroll(db: RatingListDatabase, repo: CollectionRepository): SyncJournalSnapshot =
        SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-journal-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private fun SyncJournalSnapshot.scope() = SyncScope(enrollment.profileId, enrollment.epochId)
    private fun renamed(content: SyncContent, name: String): SyncContent = SyncContent.capture(content.collections.map { s ->
        s.copy(collection = s.collection.copy(name = name, nameKey = Rules.nameKey(name)))
    })

    @Test fun ordinaryProfileEditsAndProtectedRestoreLeaveJournalDormant() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val primary = requireNotNull(repo.snapshot(id)).fields.first { it.isPrimary }
        repo.createCard(id, mapOf(primary.id to FieldValue.Text("Title")))
        val export = repo.exportProfile(AppPreferences())
        val receipt = requireNotNull(export.metadata)
        assertTrue(repo.recordSuccessfulBackup(receipt).coversCurrent)
        repo.replaceProfile(export, protection = receipt)
        assertEquals(export.collections, repo.exportProfile(AppPreferences()).collections)
        assertNull(SyncJournal(db).read())
        assertEquals(0, db.syncJournalDao().enrollmentCount())
        assertTrue(db.syncJournalDao().commits(1).isEmpty())
        assertTrue(db.syncJournalDao().contents(1).isEmpty())
    } }

    @Test fun editsAndPendingCommitsSurviveCloseAndReopenWithLocalSettingsAndBackupIndependent() = runBlocking<Unit> {
        val name = "sync-journal-reopen-${Rules.newId()}.db"
        try {
            val expected = withOpen(name) { db ->
                val repo = CollectionRepository(db)
                val id = seed(repo)
                val initial = enroll(db, repo)
                val primary = requireNotNull(repo.snapshot(id)).fields.first { it.isPrimary }
                repo.createCard(id, mapOf(primary.id to FieldValue.Text("Title")))
                repo.renameCollection(id, "New name")
                val journal = SyncJournal(db)
                val saved = requireNotNull(journal.read())
                assertEquals(3, saved.commits.size)
                assertEquals(3, saved.pendingIds.size)
                assertEquals(initial.enrollment.replicaId, saved.enrollment.replicaId)
                assertEquals(repo.initializeProfileState().stateId, saved.enrollment.appliedStateId)
                repo.updateSorting(id, primary.id, true)
                repo.renameCollection(id, "New name")
                val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
                assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
                assertEquals(saved, journal.read())
                assertFalse(repo.initializeProfileState().needsBackup)
                saved
            }
            withOpen(name) { db ->
                val repo = CollectionRepository(db)
                val actual = requireNotNull(SyncJournal(db).read())
                assertEquals(expected, actual)
                assertEquals("New name", actual.applied.content.collections.single().collection.name)
                assertEquals(1, actual.applied.content.collections.single().cards.size)
                assertTrue(requireNotNull(repo.snapshot(actual.applied.content.collections.single().collection.id)).collection.descending)
                assertFalse(repo.initializeProfileState().needsBackup)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun observedConflictAndExactReceiptsPersistWithoutApplyingOrCoveringBackup() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        repo.renameCollection(id, "Local name")
        val journal = SyncJournal(db)
        val local = requireNotNull(journal.read())
        val state = repo.initializeProfileState()
        val remote = SyncCommit.create(root.scope(), listOf(root.applied.id), renamed(root.applied.content, "Remote name"))
        val recorded = journal.observeVerified(local.enrollment, listOf(root.applied, remote, remote))
        assertEquals(setOf(local.applied.id), recorded.pendingIds)
        assertTrue(recorded.plan is SyncPlan.Conflict)
        assertEquals(local.applied, recorded.applied)
        assertEquals(state, repo.initializeProfileState())
        assertEquals("Local name", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(recorded, journal.observeVerified(recorded.enrollment, listOf(remote, root.applied)))
        val acknowledged = journal.observeVerified(recorded.enrollment, listOf(local.applied))
        assertTrue(acknowledged.pendingIds.isEmpty())
        assertEquals(state, repo.initializeProfileState())
        assertTrue(repo.initializeProfileState().needsBackup)
        assertTrue(acknowledged.plan is SyncPlan.Conflict)
        assertEquals(acknowledged, SyncJournal(db).read())
    } }

    @Test fun staleEnrollmentAndMissingParentsRejectEntireObservationBatch() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        repo.renameCollection(id, "Local")
        val journal = SyncJournal(db)
        val local = requireNotNull(journal.read())
        val remote = SyncCommit.create(root.scope(), listOf(root.applied.id), renamed(root.applied.content, "Remote"))
        assertTrue(runCatching { journal.observeVerified(root.enrollment, listOf(remote)) }.exceptionOrNull() is SyncJournalStale)
        val missing = SyncCommit.create(root.scope(), listOf("f".repeat(64)), remote.content)
        val error = runCatching { journal.observeVerified(local.enrollment, listOf(remote, missing)) }.exceptionOrNull()
        assertEquals(SyncBlock.MISSING_HISTORY, (error as SyncJournalBlocked).reason)
        assertEquals(local, journal.read())
        assertEquals("Local", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun repositoryMutationAndOutboxRollBackTogetherOnAbortedTransaction() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val before = enroll(db, repo)
        val head = repo.initializeProfileState()
        val failed = runCatching {
            db.withTransaction {
                repo.renameCollection(id, "Never committed")
                assertEquals(2, db.syncJournalDao().commits(10).size)
                error("Simulated transaction abort")
            }
        }
        assertTrue(failed.isFailure)
        assertEquals(head, repo.initializeProfileState())
        assertEquals(before, SyncJournal(db).read())
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun historicalOriginalSurvivesDeletionAndRecoveryInEnrolledProfile() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-image-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { /* synthetic bytes in storage-only test */ }
            val repo = CollectionRepository(db, store)
            val id = repo.createCollection("Images", listOf(FieldDraft("Image", FieldType.IMAGES, isPrimary = true)))
            val field = requireNotNull(repo.snapshot(id)).fields.single()
            val draft = Rules.newId()
            val bytes = byteArrayOf(1, 2, 3, 4, 5)
            val hash = store.exclusive { store.stage(draft, ByteArrayInputStream(bytes)) }
            val card = repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            val root = enroll(db, repo)
            repo.deleteCard(card)
            repo.recoverImages()
            assertTrue(store.requireOriginal(hash).readBytes().contentEquals(bytes))
            val actual = requireNotNull(SyncJournal(db).read())
            assertTrue(actual.applied.content.imageHashes.isEmpty())
            assertTrue(root.applied.content.imageHashes.contains(hash))
            assertEquals(listOf(hash), db.syncJournalDao().allPinnedImages())
        } finally { dir.deleteRecursively() }
    } }

    @Test fun largeSharedSnapshotUsesSmallChunksAndRejectsCorruptPayloadWithoutChangingLiveData() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val field = requireNotNull(repo.snapshot(id)).fields.single { it.type == "LONG_TEXT" }
        val note = "abcdefghij".repeat(35_000)
        repo.createCard(id, mapOf(field.id to FieldValue.Text(note)))
        val root = enroll(db, repo)
        val hash = root.applied.content.fingerprint
        val parts = db.syncJournalDao().chunks(hash, 100)
        assertTrue(parts.size > 2)
        assertTrue(parts.all { it.payload.size <= SyncJournal.CHUNK_BYTES })
        assertEquals(root, SyncJournal(db).read())
        val state = repo.initializeProfileState()
        db.openHelper.writableDatabase.execSQL("UPDATE sync_chunks SET payload = ? WHERE contentHash = ? AND partIndex = 0", arrayOf(byteArrayOf(0), hash))
        assertTrue(runCatching { SyncJournal(db).read() }.isFailure)
        assertTrue(runCatching { repo.renameCollection(id, "Must not commit") }.isFailure)
        assertEquals(state, repo.initializeProfileState())
        val live = requireNotNull(repo.snapshot(id))
        assertEquals("Films", live.collection.name)
        assertEquals(note, live.values.single().textValue)
    } }

    @Test fun evenProtectedRestoreCannotReplaceAnEnrolledProfile() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val old = repo.exportProfile(AppPreferences())
        val journal = enroll(db, repo)
        repo.renameCollection(id, "Local work")
        val receipt = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
        assertTrue(repo.recordSuccessfulBackup(receipt).coversCurrent)
        val before = requireNotNull(SyncJournal(db).read())
        assertTrue(runCatching { repo.replaceProfile(old, protection = receipt) }.exceptionOrNull() is SyncJournalReplacementBlocked)
        assertEquals("Local work", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(before, SyncJournal(db).read())
        assertEquals(journal.enrollment.epochId, before.enrollment.epochId)
    } }
}
