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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class SyncRecoveryJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
        .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-recovery-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private suspend fun seed(repo: CollectionRepository, name: String = "Films", type: FieldType = FieldType.TEXT) =
        repo.createCollection(name, listOf(FieldDraft("Title", type, isPrimary = true)))
    private data class Setup(val old: SyncCommit, val next: SyncCommit, val joined: SyncJournalSnapshot, val target: SyncRemoteTarget) {
        val link get() = SyncEpochLink.from(old)
        fun observation(before: List<SyncCommit>, after: List<SyncCommit>, proofs: List<SyncRecoveryProof> = emptyList()) =
            SyncRemoteRecoveryObservation(target, SyncRecoveryLedger.verify(SyncEpochTransition.verify(link, before, after), proofs))
        fun candidate(before: List<SyncCommit>, after: List<SyncCommit>, proofs: List<SyncRecoveryProof> = emptyList()) =
            ((observation(before, after, proofs).status as SyncRecoveryStatus.Complete).ledger.prepare() as SyncRecoveryPreparation.Candidate)
    }
    private suspend fun setup(db: RatingListDatabase, repo: CollectionRepository): Setup {
        val root = SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
        val old = root.applied
        val link = SyncEpochLink.from(old)
        val next = SyncCommit.create(link.successor, emptyList(), old.content)
        val target = SyncRemoteTarget("synthetic-account", "debug", old.scope)
        val joined = repo.applySyncCoveredHandoff(root.enrollment, SyncEpochObservation.Linked(target,
            SyncEpochTransition.verify(link, listOf(old), listOf(next))))
        return Setup(old, next, joined, target)
    }
    private fun edit(parent: SyncCommit, id: String, name: String) = SyncCommit.create(parent.scope, listOf(parent.id),
        SyncContent.capture(parent.content.collections.map { if (it.collection.id != id) it else
            it.copy(collection = it.collection.copy(name = name, nameKey = Rules.nameKey(name))) }))

    @Test fun completedProofAndOldHistorySurviveReopenAndReplayDoesNotAdvanceHead() = runBlocking<Unit> {
        val name = "sync-recovery-reopen-${Rules.newId()}.db"
        try {
            val result = withOpen(name) { db ->
                val repo = CollectionRepository(db)
                val id = seed(repo)
                val s = setup(db, repo)
                val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
                assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
                val late = edit(s.old, id, "Offline rename")
                val c = s.candidate(listOf(s.old, late), listOf(s.next))
                val evidence = s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof))
                val applied = repo.applySyncRecovery(s.joined.enrollment, evidence)
                assertEquals(c.commit, applied.applied)
                val receipt = requireNotNull(applied.recoveryReceipt)
                assertEquals(setOf(s.old, late), receipt.oldHistory.toSet())
                assertEquals(listOf(c.proof), receipt.completedProofs)
                assertTrue(applied.pendingIds.isEmpty())
                assertEquals("Offline rename", requireNotNull(repo.snapshot(id)).collection.name)
                val head = repo.initializeProfileState()
                assertEquals(backup.backupId, head.lastBackupId)
                assertTrue(head.needsBackup)
                assertEquals(backup.head.revision + 1, head.revision)
                Triple(applied, evidence, head)
            }
            withOpen(name) { db ->
                val repo = CollectionRepository(db)
                assertEquals(result.first, SyncJournal(db).read())
                assertEquals(result.first, repo.applySyncRecovery(result.first.enrollment, result.second))
                assertEquals(result.third, repo.initializeProfileState())
                assertEquals(4, db.syncJournalDao().commits(5).size)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun pendingObservationSurvivesReopenAndMissingEvidenceCannotApply() = runBlocking<Unit> {
        val name = "sync-recovery-pending-${Rules.newId()}.db"
        try {
            val evidence = withOpen(name) { db ->
                val repo = CollectionRepository(db)
                val id = seed(repo)
                val s = setup(db, repo)
                val late = edit(s.old, id, "Late")
                val c = s.candidate(listOf(s.old, late), listOf(s.next))
                val pending = s.observation(listOf(s.old, late), listOf(s.next), listOf(c.proof))
                val head = repo.initializeProfileState()
                assertTrue(runCatching { repo.applySyncRecovery(s.joined.enrollment, pending) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                val noted = requireNotNull(SyncJournal(db).read())
                assertEquals(setOf(c.proof.id), requireNotNull(noted.recoveryReceipt).knownProofIds)
                assertTrue(requireNotNull(noted.recoveryReceipt).completedProofIds.isEmpty())
                assertEquals(head, repo.initializeProfileState())
                assertEquals(s.next, noted.applied)
                Triple(s, late, c)
            }
            withOpen(name) { db ->
                val (s, late, c) = evidence
                val journal = SyncJournal(db)
                val repo = CollectionRepository(db)
                val noted = requireNotNull(journal.read())
                val missing = s.observation(listOf(s.old), listOf(s.next))
                assertTrue(runCatching { repo.applySyncRecovery(noted.enrollment, missing) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                val legacy = SyncEpochObservation.Linked(s.target, SyncEpochTransition.verify(s.link, listOf(s.old), listOf(s.next)))
                assertTrue(runCatching { journal.observeVerified(noted.enrollment, emptyList(), legacy) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                assertTrue(runCatching { repo.applySyncReady(noted.enrollment, s.next.id, epochObservation = legacy) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                assertEquals(noted, journal.read())
                val complete = s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof))
                assertEquals(c.commit, repo.applySyncRecovery(noted.enrollment, complete).applied)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun observedCompletedProofCannotDowngradeToPendingBeforeLocalApply() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val s = setup(db, repo)
        val late = edit(s.old, id, "Late")
        val c = s.candidate(listOf(s.old, late), listOf(s.next))
        val complete = s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof))
        val journal = SyncJournal(db)
        val noted = journal.noteRecoveryObservation(s.joined.enrollment, complete)
        assertEquals(setOf(c.proof.id), requireNotNull(noted.recoveryReceipt).knownCompletedProofIds)
        assertTrue(requireNotNull(noted.recoveryReceipt).completedProofIds.isEmpty())
        val pending = s.observation(listOf(s.old, late), listOf(s.next), listOf(c.proof))
        assertTrue(runCatching { journal.noteRecoveryObservation(noted.enrollment, pending) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals(noted, journal.read())
        assertEquals(c.commit, repo.applySyncRecovery(noted.enrollment, complete).applied)
    } }

    @Test fun independentPendingLocalEditMergesAndRemainsPendingUntilPublished() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val a = seed(repo)
        val b = seed(repo, "Series")
        val s = setup(db, repo)
        val late = edit(s.old, a, "Offline films")
        val c = s.candidate(listOf(s.old, late), listOf(s.next))
        repo.renameCollection(b, "Local series")
        val local = requireNotNull(SyncJournal(db).read())
        val applied = repo.applySyncRecovery(local.enrollment, s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof)))
        assertEquals(SyncCommitKind.MERGE, applied.applied.kind)
        assertEquals(setOf(local.applied.id, c.commit.id), applied.applied.parents.toSet())
        assertEquals(setOf(local.applied.id, applied.applied.id), applied.pendingIds)
        assertEquals("Offline films", requireNotNull(repo.snapshot(a)).collection.name)
        assertEquals("Local series", requireNotNull(repo.snapshot(b)).collection.name)
        val head = repo.initializeProfileState()
        val saved = repo.applySyncRecovery(applied.enrollment, s.observation(listOf(s.old, late), applied.commits, listOf(c.proof)))
        assertEquals(applied.applied, saved.applied)
        assertTrue(saved.pendingIds.isEmpty())
        assertEquals(head, repo.initializeProfileState())
    } }

    @Test fun concurrentConflictKeepsBothAlternativesAndContinuedLocalEditing() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val s = setup(db, repo)
        val late = edit(s.old, id, "Offline rename")
        val c = s.candidate(listOf(s.old, late), listOf(s.next))
        repo.renameCollection(id, "Local rename")
        val journal = SyncJournal(db)
        val local = requireNotNull(journal.read())
        val head = repo.initializeProfileState()
        val retained = repo.applySyncRecovery(local.enrollment, s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof)))
        assertTrue(retained.plan is SyncPlan.Conflict)
        assertEquals(local.applied, retained.applied)
        assertTrue(c.commit in retained.commits)
        assertEquals(listOf(c.proof), requireNotNull(retained.recoveryReceipt).completedProofs)
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Local rename", requireNotNull(repo.snapshot(id)).collection.name)
        repo.renameCollection(id, "Continued editing")
        assertEquals("Continued editing", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(listOf(c.proof), requireNotNull(requireNotNull(journal.read()).recoveryReceipt).completedProofs)
    } }

    @Test fun successiveImportsDoNotResurrectDeliberateLocalReversion() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val a = seed(repo)
        val b = seed(repo, "Series")
        val s = setup(db, repo)
        val late = edit(s.old, a, "Late films")
        val first = s.candidate(listOf(s.old, late), listOf(s.next))
        repo.applySyncRecovery(s.joined.enrollment, s.observation(listOf(s.old, late), listOf(s.next, first.commit), listOf(first.proof)))
        repo.renameCollection(a, "Films")
        val local = requireNotNull(SyncJournal(db).read())
        val later = edit(late, b, "Later series")
        val second = s.candidate(listOf(s.old, late, later), local.commits, listOf(first.proof))
        val applied = repo.applySyncRecovery(local.enrollment, s.observation(listOf(s.old, late, later), local.commits + second.commit, listOf(first.proof, second.proof)))
        assertEquals(second.commit, applied.applied)
        assertTrue(applied.pendingIds.isEmpty())
        assertEquals("Films", requireNotNull(repo.snapshot(a)).collection.name)
        assertEquals("Later series", requireNotNull(repo.snapshot(b)).collection.name)
        assertEquals(listOf(first.proof, second.proof), requireNotNull(applied.recoveryReceipt).completedProofs)
    } }

    @Test fun stalePreparationAndFailedSqlWriteLeaveProofBarrierButNeverPartialData() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val s = setup(db, repo)
        val late = edit(s.old, id, "Late")
        val c = s.candidate(listOf(s.old, late), listOf(s.next))
        val evidence = s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof))
        val journal = SyncJournal(db)
        val noted = journal.noteRecoveryObservation(s.joined.enrollment, evidence)
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER recovery_abort BEFORE UPDATE ON sync_recovery_receipt WHEN NEW.completedProofs <> '' BEGIN SELECT RAISE(ABORT, 'forced recovery failure'); END")
        sqlite.execSQL("CREATE TRIGGER recovery_insert_abort BEFORE INSERT ON sync_recovery_receipt WHEN NEW.completedProofs <> '' BEGIN SELECT RAISE(ABORT, 'forced recovery failure'); END")
        val head = repo.initializeProfileState()
        try { assertTrue(runCatching { repo.applySyncRecovery(noted.enrollment, evidence) }.isFailure) }
        finally { sqlite.execSQL("DROP TRIGGER recovery_abort"); sqlite.execSQL("DROP TRIGGER recovery_insert_abort") }
        assertEquals(noted, journal.read())
        assertEquals(head, repo.initializeProfileState())
        assertEquals(2, db.syncJournalDao().commits(5).size)
        repo.renameCollection(id, "New local edit")
        val newer = requireNotNull(journal.read())
        assertTrue(runCatching { repo.applySyncRecovery(noted.enrollment, evidence) }.exceptionOrNull() is SyncJournalStale)
        assertEquals(newer, journal.read())
        assertEquals("New local edit", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun historicalRecoveryImageMustExistAndRemainsPinnedAfterDeletion() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-recovery-images-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store)
            val id = seed(repo, "Images", FieldType.IMAGES)
            val s = setup(db, repo)
            val bytes = byteArrayOf(3, 5, 7, 9)
            val draft = Rules.newId()
            val hash = store.exclusive { store.stage(draft, ByteArrayInputStream(bytes)) }
            val row = s.old.content.collections.single()
            val card = CardEntity(Rules.newId(), id)
            val oldContent = SyncContent.capture(listOf(row.copy(cards = listOf(card),
                values = listOf(FieldValueEntity(card.id, row.fields.single().id, id, textValue = hash)))))
            val added = SyncCommit.create(s.old.scope, listOf(s.old.id), oldContent)
            val deleted = SyncCommit.create(s.old.scope, listOf(added.id), s.old.content)
            val before = listOf(s.old, added, deleted)
            val c = s.candidate(before, listOf(s.next))
            val evidence = s.observation(before, listOf(s.next, c.commit), listOf(c.proof))
            val head = repo.initializeProfileState()
            assertTrue(runCatching { repo.applySyncRecovery(s.joined.enrollment, evidence) }.isFailure)
            val noted = requireNotNull(SyncJournal(db).read())
            assertEquals(head, repo.initializeProfileState())
            val applied = repo.applySyncRecovery(noted.enrollment, evidence, draft)
            assertEquals(head, repo.initializeProfileState())
            assertTrue(applied.applied.content.imageHashes.isEmpty())
            assertEquals(listOf(hash), db.syncJournalDao().allPinnedImages())
            repo.recoverImages()
            assertTrue(bytes.contentEquals(store.requireOriginal(hash).readBytes()))
        } finally { dir.deleteRecursively() }
    } }

    @Test fun deferredTailAndWrongAccountCannotBeReplacedByRecovery() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val s = setup(db, repo)
        val late = edit(s.old, id, "Late")
        val c = s.candidate(listOf(s.old, late), listOf(s.next))
        val evidence = s.observation(listOf(s.old, late), listOf(s.next, c.commit), listOf(c.proof))
        val journal = SyncJournal(db)
        assertTrue(runCatching { repo.applySyncRecovery(s.joined.enrollment, evidence.copy(target = s.target.copy(accountId = "other"))) }
            .exceptionOrNull() is SyncJournalStale)
        assertEquals(s.joined, journal.read())
        db.withTransaction {
            val dao = db.collectionDao()
            val before = requireNotNull(dao.profileState())
            dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = "Deferred", nameKey = Rules.nameKey("Deferred")))
            val next = before.changed()
            SyncJournal(db, localCommitLimit = 1).captureLocalChange(before, next)
            dao.upsertProfileState(next)
        }
        val local = requireNotNull(journal.read())
        assertNotNull(local.deferredLocal)
        val head = repo.initializeProfileState()
        assertTrue(runCatching { repo.applySyncRecovery(local.enrollment, evidence) }.exceptionOrNull() is SyncJournalDeferred)
        val retained = requireNotNull(journal.read())
        assertEquals(local.deferredLocal, retained.deferredLocal)
        assertEquals(setOf(c.proof.id), requireNotNull(retained.recoveryReceipt).knownCompletedProofIds)
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Deferred", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun unprovenRecoveryCannotEnterOrdinaryJournalOrCoveredHandoff() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
        val old = root.applied
        val link = SyncEpochLink.from(old)
        val next = SyncCommit.create(link.successor, emptyList(), old.content)
        val target = SyncRemoteTarget("synthetic-account", "debug", old.scope)
        val journal = SyncJournal(db)
        // Structurally well-formed but no verified recovery proof exists.
        val fakeOld = SyncCommit.create(old.scope, listOf(old.id), old.content, SyncCommitKind.RECOVERY, "a".repeat(64))
        val fakeNext = SyncCommit.create(next.scope, listOf(next.id), next.content, SyncCommitKind.RECOVERY, "b".repeat(64))
        val head = repo.initializeProfileState()
        assertTrue(runCatching { journal.observeVerified(root.enrollment, listOf(fakeOld)) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        val badLink = SyncEpochObservation.Linked(target, SyncEpochTransition.verify(link, listOf(old), listOf(next, fakeNext)))
        assertTrue(runCatching { repo.applySyncCoveredHandoff(root.enrollment, badLink) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals(root, journal.read())
        val joined = repo.applySyncCoveredHandoff(root.enrollment, SyncEpochObservation.Linked(target,
            SyncEpochTransition.verify(link, listOf(old), listOf(next))))
        assertTrue(runCatching { journal.observeVerified(joined.enrollment, listOf(fakeNext), badLink) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        assertTrue(runCatching { repo.applySyncReady(joined.enrollment, fakeNext.id, epochObservation = badLink) }.isFailure)
        assertEquals(joined, journal.read())
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
    } }

}
