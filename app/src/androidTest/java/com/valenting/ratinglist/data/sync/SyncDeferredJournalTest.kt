package com.valenting.ratinglist.data.sync

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

@RunWith(AndroidJUnit4::class)
class SyncDeferredJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
        .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-deferred-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private suspend fun seed(db: RatingListDatabase): Pair<String, SyncJournalSnapshot> {
        val repo = CollectionRepository(db)
        val id = repo.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true)))
        val primary = requireNotNull(repo.snapshot(id)).primaryField()
        repo.createCard(id, mapOf(primary.id to FieldValue.Text("Original")))
        return id to SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
    }
    // Use the very same transaction boundary with a small soft ceiling to
    // exercise deferral without generating thousands of commits in every test.
    private suspend fun forceDeferred(db: RatingListDatabase, id: String, name: String) = db.withTransaction {
        val dao = db.collectionDao()
        val before = requireNotNull(dao.profileState())
        val journal = SyncJournal(db, localCommitLimit = 1)
        journal.verifyDeferredBeforeEdit()
        dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = name, nameKey = Rules.nameKey(name)))
        val next = before.changed()
        journal.captureLocalChange(before, next)
        dao.upsertProfileState(next)
    }
    private fun renamed(content: SyncContent, name: String) = SyncContent.capture(content.collections.map { s ->
        s.copy(collection = s.collection.copy(name = name, nameKey = Rules.nameKey(name)))
    })

    @Test fun offlineTailSurvivesReopenAndCoalescesWithoutLosingPendingHistory() = runBlocking<Unit> {
        val name = "sync-deferred-reopen-${Rules.newId()}.db"
        try {
            val expected = withOpen(name) { db ->
                val (id, root) = seed(db)
                forceDeferred(db, id, "First offline rename")
                val repo = CollectionRepository(db)
                val journal = SyncJournal(db)
                val first = requireNotNull(journal.read())
                assertEquals(root.applied, first.applied)
                assertEquals(root.pendingIds, first.pendingIds)
                assertEquals(SyncPlan.Blocked(SyncBlock.DEFERRED_LOCAL), first.plan)
                assertEquals(root.enrollment.appliedStateId, first.enrollment.appliedStateId)
                repo.renameCollection(id, "Later offline rename")
                val snap = requireNotNull(repo.snapshot(id))
                repo.updateCard(snap.cards.single().id, mapOf(snap.primaryField().id to FieldValue.Text("Offline title")))
                val current = requireNotNull(journal.read())
                assertEquals(1, current.commits.size)
                val local = requireNotNull(current.deferredLocal)
                assertEquals("Later offline rename", local.content.collections.single().collection.name)
                assertEquals("Offline title", local.content.collections.single().values.single().textValue)
                assertEquals(repo.initializeProfileState().stateId, local.marker.liveStateId)
                assertEquals(local, journal.readDeferredLocal())
                assertTrue(runCatching { journal.retryDeferredLocal(first.enrollment, requireNotNull(first.deferredLocal).marker.liveStateId) }
                    .exceptionOrNull() is SyncJournalStale)
                val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
                assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
                assertEquals(current, journal.read())
                current
            }
            withOpen(name) { db ->
                val journal = SyncJournal(db)
                assertEquals(expected, journal.read())
                val repo = CollectionRepository(db)
                val state = repo.initializeProfileState()
                val local = requireNotNull(expected.deferredLocal)
                val resumed = journal.retryDeferredLocal(expected.enrollment, local.marker.liveStateId)
                assertNull(resumed.deferredLocal)
                assertNull(journal.readDeferredLocal())
                assertEquals(2, resumed.commits.size)
                assertEquals(expected.pendingIds + resumed.applied.id, resumed.pendingIds)
                assertEquals(listOf(expected.applied.id), resumed.applied.parents)
                assertEquals(local.content, resumed.applied.content)
                assertEquals(state, repo.initializeProfileState())
                assertEquals(state.stateId, resumed.enrollment.appliedStateId)
                assertEquals(resumed, journal.read())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun deferredStateRejectsRemoteObservationAndApplicationWithoutAcknowledgingAnything() = runBlocking<Unit> { withDb { db ->
        val (id, root) = seed(db)
        forceDeferred(db, id, "Local work")
        val journal = SyncJournal(db)
        val before = requireNotNull(journal.read())
        val remote = SyncCommit.create(root.applied.scope, listOf(root.applied.id), renamed(root.applied.content, "Remote work"))
        assertTrue(runCatching { journal.observeVerified(before.enrollment, listOf(root.applied, remote)) }.exceptionOrNull() is SyncJournalDeferred)
        val repo = CollectionRepository(db)
        assertTrue(runCatching { repo.applySyncReady(before.enrollment, remote.id) }.exceptionOrNull() is SyncJournalDeferred)
        assertEquals(before, journal.read())
        assertEquals("Local work", requireNotNull(repo.snapshot(id)).collection.name)
        val resumed = journal.retryDeferredLocal(before.enrollment, requireNotNull(before.deferredLocal).marker.liveStateId)
        val observed = journal.observeVerified(resumed.enrollment, listOf(root.applied, remote))
        assertTrue(observed.plan is SyncPlan.Conflict)
        assertEquals(resumed.applied, observed.applied)
        assertEquals(setOf(resumed.applied.id), observed.pendingIds)
    } }

    @Test fun deliberateNetReversionClearsTailWithoutInventingCommitOrBackupReceipt() = runBlocking<Unit> { withDb { db ->
        val (id, root) = seed(db)
        forceDeferred(db, id, "Temporary")
        val repo = CollectionRepository(db)
        repo.renameCollection(id, "Films")
        val state = repo.initializeProfileState()
        val journal = SyncJournal(db)
        val tail = requireNotNull(journal.read())
        assertEquals(root.applied.content, requireNotNull(tail.deferredLocal).content)
        val resumed = journal.retryDeferredLocal(tail.enrollment, state.stateId)
        assertEquals(root.commits, resumed.commits)
        assertEquals(root.pendingIds, resumed.pendingIds)
        assertEquals(state, repo.initializeProfileState())
        assertTrue(state.needsBackup)
        assertEquals(state.stateId, resumed.enrollment.appliedStateId)
        assertNull(resumed.deferredLocal)
    } }

    @Test fun failedMarkerWriteRollsBackDomainRowsAndExistingTail() = runBlocking<Unit> { withDb { db ->
        val (id, root) = seed(db)
        val repo = CollectionRepository(db)
        val before = repo.initializeProfileState()
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER reject_deferred_insert BEFORE INSERT ON sync_deferred_local BEGIN SELECT RAISE(ABORT, 'forced deferred failure'); END")
        try {
            assertTrue(runCatching { forceDeferred(db, id, "Must not save") }.isFailure)
            assertEquals(root, SyncJournal(db).read())
            assertEquals(before, repo.initializeProfileState())
            assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
        } finally { sqlite.execSQL("DROP TRIGGER reject_deferred_insert") }
        forceDeferred(db, id, "First offline rename")
        val tail = requireNotNull(SyncJournal(db).read())
        val state = repo.initializeProfileState()
        sqlite.execSQL("CREATE TRIGGER reject_deferred_update BEFORE UPDATE ON sync_deferred_local BEGIN SELECT RAISE(ABORT, 'forced deferred failure'); END")
        try {
            assertTrue(runCatching { repo.renameCollection(id, "Must also not save") }.isFailure)
            assertEquals(tail, SyncJournal(db).read())
            assertEquals(state, repo.initializeProfileState())
            assertEquals("First offline rename", requireNotNull(repo.snapshot(id)).collection.name)
        } finally { sqlite.execSQL("DROP TRIGGER reject_deferred_update") }
    } }

    @Test fun damagedTailCannotBeAppliedOrSilentlyBlessedByLaterEdit() = runBlocking<Unit> { withDb { db ->
        val (id, _) = seed(db)
        forceDeferred(db, id, "Local work")
        val repo = CollectionRepository(db)
        val before = repo.initializeProfileState()
        val journal = SyncJournal(db)
        val tail = requireNotNull(journal.read())
        db.openHelper.writableDatabase.execSQL("UPDATE sync_deferred_local SET liveContentHash = ?", arrayOf("0".repeat(64)))
        assertTrue(runCatching { journal.readDeferredLocal() }.isFailure)
        assertTrue(runCatching { journal.retryDeferredLocal(tail.enrollment, before.stateId) }.isFailure)
        assertTrue(runCatching { repo.renameCollection(id, "Must not mask damage") }.isFailure)
        assertEquals(before, repo.initializeProfileState())
        assertEquals("Local work", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(1, db.syncJournalDao().commits(2).size)
    } }

    @Test fun realHardCommitLimitDoesNotBlockOrdinaryOfflineRepositoryEdits() = runBlocking<Unit> { withDb { db ->
        val (id, root) = seed(db)
        val dao = db.syncJournalDao()
        db.withTransaction {
            var head = root.applied
            repeat(SyncGraph.MAX_COMMITS - 1) {
                head = SyncCommit.create(head.scope, listOf(head.id), head.content)
                dao.insertCommit(SyncCommitRow(head.id, head.parents.single(), head.kind.name, null, head.content.fingerprint, false))
            }
            assertEquals(1, dao.updateEnrollment(root.enrollment.copy(appliedCommitId = head.id)))
        }
        val repo = CollectionRepository(db)
        val journal = SyncJournal(db)
        repo.renameCollection(id, "At hard capacity")
        repo.renameCollection(id, "Still editing offline")
        val local = requireNotNull(journal.readDeferredLocal())
        val enrollment = requireNotNull(dao.enrollment())
        val state = repo.initializeProfileState()
        assertTrue(runCatching { journal.retryDeferredLocal(enrollment, state.stateId) }.exceptionOrNull() is SyncJournalLimit)
        assertEquals(local, journal.readDeferredLocal())
        assertEquals(SyncGraph.MAX_COMMITS, dao.commits(SyncGraph.MAX_COMMITS + 1).size)
        assertEquals("Still editing offline", requireNotNull(repo.snapshot(id)).collection.name)
        val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
        assertEquals(local.content.fingerprint, backup.contentHash)
        assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
        assertEquals(local, journal.readDeferredLocal())
    } }
}
