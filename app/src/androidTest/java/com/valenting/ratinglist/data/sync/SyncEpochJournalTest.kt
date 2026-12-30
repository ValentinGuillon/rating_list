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
class SyncEpochJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
        .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-epoch-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private suspend fun seed(repo: CollectionRepository): String = repo.createCollection("Films",
        listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
    private suspend fun enroll(db: RatingListDatabase, repo: CollectionRepository) =
        SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
    private fun rename(c: SyncContent, name: String) = SyncContent.capture(c.collections.map { s ->
        s.copy(collection = s.collection.copy(name = name, nameKey = Rules.nameKey(name)))
    })
    private fun edit(parent: SyncCommit, name: String) = SyncCommit.create(parent.scope, listOf(parent.id), rename(parent.content, name))
    private fun successor(parent: SyncCommit): SyncCommit = SyncCommit.create(SyncEpochLink.from(parent).successor, emptyList(), parent.content)
    private fun observed(parent: SyncCommit, old: List<SyncCommit> = listOf(parent), after: List<SyncCommit> = listOf(successor(parent)),
        account: String = "synthetic-account", namespace: String = "debug") = SyncEpochObservation.Linked(
        SyncRemoteTarget(account, namespace, parent.scope), SyncEpochTransition.verify(SyncEpochLink.from(parent), old, after))

    @Test fun identicalHandoffRetainsHistoryAndBackupAcrossReopenAndRejectsReplay() = runBlocking<Unit> {
        val name = "sync-epoch-reopen-${Rules.newId()}.db"
        try {
            val result = withOpen(name) { db ->
                val repo = CollectionRepository(db)
                seed(repo)
                val local = enroll(db, repo)
                val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
                assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
                val head = repo.initializeProfileState()
                val proof = observed(local.applied)
                val joined = repo.applySyncCoveredHandoff(local.enrollment, proof)
                assertEquals(head, repo.initializeProfileState())
                assertEquals(local.enrollment.replicaId, joined.enrollment.replicaId)
                assertEquals(proof.transition.checkpoint.successorRoot, joined.applied)
                assertEquals(listOf(local.applied), requireNotNull(joined.epochReceipt).oldHistory)
                assertEquals(2, db.syncJournalDao().commits(3).size)
                assertEquals(1, db.syncJournalDao().contents(3).size)
                assertTrue(joined.pendingIds.isEmpty())
                assertTrue(runCatching { repo.applySyncCoveredHandoff(local.enrollment, proof) }.exceptionOrNull() is SyncJournalStale)
                assertEquals(joined, SyncJournal(db).read())
                joined
            }
            withOpen(name) { db ->
                val journal = SyncJournal(db)
                val repo = CollectionRepository(db)
                assertEquals(result, journal.read())
                assertFalse(repo.initializeProfileState().needsBackup)
                val old = requireNotNull(result.epochReceipt).oldHistory.single()
                val id = result.applied.content.collections.single().collection.id
                repo.renameCollection(id, "New epoch edit")
                val local = requireNotNull(journal.read())
                assertEquals(listOf(result.applied.id), local.applied.parents)
                assertEquals(setOf(local.applied.id), local.pendingIds)
                assertEquals(result.epochReceipt, local.epochReceipt)
                val proof = observed(old, after = listOf(result.applied, local.applied))
                assertTrue(runCatching { journal.observeVerified(local.enrollment, listOf(local.applied)) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                val ack = journal.observeVerified(local.enrollment, listOf(local.applied), proof)
                assertTrue(ack.pendingIds.isEmpty())
                assertEquals(local.applied, ack.applied)
                assertEquals(result.epochReceipt, ack.epochReceipt)
                assertEquals(ack, journal.read())
                assertTrue(runCatching { repo.applySyncCoveredHandoff(ack.enrollment, observed(ack.applied, ack.commits)) }
                    .exceptionOrNull() is SyncEpochRecoveryRequired)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun coveredStaleReplicaCatchesUpAndPreservesCurrentLocalBrowsing() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val oldHead = edit(root.applied, "Old epoch latest")
        val nextRoot = successor(oldHead)
        val nextHead = edit(nextRoot, "New epoch latest")
        val proof = observed(oldHead, listOf(root.applied, oldHead), listOf(nextHead, nextRoot))
        val primary = requireNotNull(repo.snapshot(id)).primaryField()
        repo.updateSorting(id, primary.id, true)
        val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
        assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
        val joined = repo.applySyncCoveredHandoff(root.enrollment, proof)
        assertEquals(nextHead, joined.applied)
        assertEquals(setOf(root.applied, oldHead), requireNotNull(joined.epochReceipt).oldHistory.toSet())
        assertEquals("New epoch latest", requireNotNull(repo.snapshot(id)).collection.name)
        assertTrue(requireNotNull(repo.snapshot(id)).collection.descending)
        val head = repo.initializeProfileState()
        assertEquals(backup.head.revision + 1, head.revision)
        assertEquals(backup.backupId, head.lastBackupId)
        assertTrue(head.needsBackup)
        val remote = edit(nextHead, "Follow-up")
        val more = observed(oldHead, listOf(root.applied, oldHead), listOf(nextRoot, nextHead, remote))
        // Cannot apply against a new verified graph before observing it.
        assertTrue(runCatching { repo.applySyncReady(joined.enrollment, nextHead.id, epochObservation = more) }.exceptionOrNull() is SyncJournalStale)
        val journal = SyncJournal(db)
        val saved = journal.observeVerified(joined.enrollment, listOf(remote), more)
        assertTrue(runCatching { repo.applySyncReady(saved.enrollment, remote.id) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals(saved, journal.read())
        val applied = repo.applySyncReady(saved.enrollment, remote.id, epochObservation = more)
        assertEquals(remote, applied.applied)
        assertEquals(joined.epochReceipt, applied.epochReceipt)
        assertTrue(applied.pendingIds.isEmpty())
    } }

    @Test fun unpublishedLocalLateRemoteWrongAccountAndStaleEnrollmentBlockHandoff() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val journal = SyncJournal(db)
        val head = repo.initializeProfileState()
        assertTrue(runCatching { repo.applySyncCoveredHandoff(root.enrollment, observed(root.applied, account = "other")) }
            .exceptionOrNull() is SyncJournalStale)
        assertTrue(runCatching { repo.applySyncCoveredHandoff(root.enrollment, observed(root.applied, namespace = "release")) }
            .exceptionOrNull() is SyncJournalStale)
        val late = edit(root.applied, "Late remote")
        assertTrue(runCatching { repo.applySyncCoveredHandoff(root.enrollment, observed(root.applied, listOf(root.applied, late))) }
            .exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals(root, journal.read())
        assertEquals(head, repo.initializeProfileState())
        repo.renameCollection(id, "Unpublished local")
        val local = requireNotNull(journal.read())
        assertTrue(runCatching { repo.applySyncCoveredHandoff(root.enrollment, observed(root.applied)) }.exceptionOrNull() is SyncJournalStale)
        assertTrue(runCatching { repo.applySyncCoveredHandoff(local.enrollment, observed(root.applied)) }
            .exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals(local, journal.read())
        assertEquals("Unpublished local", requireNotNull(repo.snapshot(id)).collection.name)
        assertNull(db.syncJournalDao().epochReceipt())
    } }

    @Test fun deferredLiveContentCannotBeReplacedByCoveredHandoff() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        db.withTransaction {
            val dao = db.collectionDao()
            val before = requireNotNull(dao.profileState())
            dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = "Deferred", nameKey = Rules.nameKey("Deferred")))
            val next = before.changed()
            SyncJournal(db, localCommitLimit = 1).captureLocalChange(before, next)
            dao.upsertProfileState(next)
        }
        val journal = SyncJournal(db)
        val local = requireNotNull(journal.read())
        assertNotNull(local.deferredLocal)
        assertTrue(runCatching { repo.applySyncCoveredHandoff(local.enrollment, observed(root.applied)) }.isFailure)
        assertEquals(local, journal.read())
        assertEquals("Deferred", requireNotNull(repo.snapshot(id)).collection.name)
        assertNull(db.syncJournalDao().epochReceipt())
    } }

    @Test fun lateOldWritesCompetingMarkersAndMissingSuccessorHistoryBlockFurtherApply() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val proof = observed(root.applied)
        val joined = repo.applySyncCoveredHandoff(root.enrollment, proof)
        val journal = SyncJournal(db)
        val remote = edit(joined.applied, "Successor")
        val more = observed(root.applied, after = listOf(joined.applied, remote))
        val saved = journal.observeVerified(joined.enrollment, listOf(remote), more)
        val late = edit(root.applied, "Late old edit")
        val lateProof = observed(root.applied, listOf(root.applied, late), listOf(joined.applied, remote))
        val head = repo.initializeProfileState()
        for (blocked in listOf(lateProof, SyncEpochObservation.NoLink,
            SyncEpochObservation.Competing(listOf(proof.transition.link, SyncEpochLink.from(late))))) {
            assertTrue(runCatching { repo.applySyncReady(saved.enrollment, remote.id, epochObservation = blocked) }
                .exceptionOrNull() is SyncEpochRecoveryRequired)
            assertTrue(runCatching { journal.observeVerified(saved.enrollment, emptyList(), blocked) }.isFailure)
        }
        assertTrue(runCatching { repo.applySyncReady(saved.enrollment, remote.id, epochObservation = proof) }.exceptionOrNull() is SyncJournalStale)
        assertEquals(saved, journal.read())
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
        // Local offline edits remain possible while recovery is required.
        repo.renameCollection(id, "Still editable offline")
        assertEquals("Still editable offline", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(joined.epochReceipt, requireNotNull(journal.read()).epochReceipt)
    } }

    @Test fun receiptAndDomainWriteRollBackTogetherIfFinalSqlInsertFails() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val next = successor(root.applied)
        val newer = edit(next, "Never committed")
        val proof = observed(root.applied, after = listOf(next, newer))
        val head = repo.initializeProfileState()
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER sync_receipt_abort BEFORE INSERT ON sync_epoch_receipt BEGIN SELECT RAISE(ABORT, 'forced receipt failure'); END")
        try { assertTrue(runCatching { repo.applySyncCoveredHandoff(root.enrollment, proof) }.isFailure) }
        finally { sqlite.execSQL("DROP TRIGGER sync_receipt_abort") }
        assertEquals(root, SyncJournal(db).read())
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(1, db.syncJournalDao().commits(4).size)
        assertNull(db.syncJournalDao().epochReceipt())
        assertEquals(newer, repo.applySyncCoveredHandoff(root.enrollment, proof).applied)
    } }

    @Test fun retiredCardIdCannotReappearInNewEpochLocalTransaction() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val field = requireNotNull(repo.snapshot(id)).primaryField()
        val cardId = repo.createCard(id, mapOf(field.id to FieldValue.Text("Retired")))
        val root = enroll(db, repo)
        repo.deleteCard(cardId)
        val journal = SyncJournal(db)
        val old = requireNotNull(journal.read())
        val joined = repo.applySyncCoveredHandoff(old.enrollment, observed(old.applied, old.commits))
        val head = repo.initializeProfileState()
        assertTrue(runCatching { db.withTransaction {
            val dao = db.collectionDao()
            val original = root.applied.content.collections.single()
            dao.insertCard(original.cards.single())
            dao.upsertValue(original.values.single())
            val next = head.changed()
            journal.captureLocalChange(head, next)
            dao.upsertProfileState(next)
        } }.isFailure)
        assertEquals(head, repo.initializeProfileState())
        assertEquals(joined, journal.read())
        assertTrue(requireNotNull(repo.snapshot(id)).cards.isEmpty())
        repo.createCard(id, mapOf(field.id to FieldValue.Text("New identity")))
        assertEquals(1, requireNotNull(repo.snapshot(id)).cards.size)
    } }

    @Test fun historicalOriginalRequiredAndPinnedEvenWhenSuccessorHasNoImageReference() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-epoch-images-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { /* synthetic bytes in storage-only test */ }
            val repo = CollectionRepository(db, store)
            val id = repo.createCollection("Images", listOf(FieldDraft("Image", FieldType.IMAGES, isPrimary = true)))
            val field = requireNotNull(repo.snapshot(id)).primaryField()
            val draft = Rules.newId()
            val bytes = byteArrayOf(2, 4, 6, 8)
            val hash = store.exclusive { store.stage(draft, ByteArrayInputStream(bytes)) }
            val cardId = repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            enroll(db, repo)
            repo.deleteCard(cardId)
            val journal = SyncJournal(db)
            val old = requireNotNull(journal.read())
            val proof = observed(old.applied, old.commits)
            assertTrue(old.applied.content.imageHashes.isEmpty())
            assertTrue(store.requireOriginal(hash).delete())
            assertTrue(runCatching { repo.applySyncCoveredHandoff(old.enrollment, proof) }.isFailure)
            assertEquals(old, journal.read())
            val repair = Rules.newId()
            assertEquals(hash, store.exclusive { store.stage(repair, ByteArrayInputStream(bytes)) })
            val joined = repo.applySyncCoveredHandoff(old.enrollment, proof, repair)
            assertTrue(joined.applied.content.imageHashes.isEmpty())
            assertEquals(listOf(hash), db.syncJournalDao().allPinnedImages())
            repo.recoverImages()
            assertTrue(bytes.contentEquals(store.requireOriginal(hash).readBytes()))
        } finally { dir.deleteRecursively() }
    } }

    @Test fun corruptedCoveredReceiptCannotAuthorizeReadingOrReplacingLiveProfile() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        repo.applySyncCoveredHandoff(root.enrollment, observed(root.applied))
        val head = repo.initializeProfileState()
        db.openHelper.writableDatabase.execSQL("UPDATE sync_epoch_receipt SET coveredIds = ''")
        assertTrue(runCatching { SyncJournal(db).read() }.isFailure)
        assertTrue(runCatching { repo.renameCollection(id, "Not committed") }.isFailure)
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
    } }
}
