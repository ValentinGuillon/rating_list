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
class SyncRecoveredHandoffTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
        .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-recovered-handoff-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private suspend fun seed(repo: CollectionRepository, name: String = "Films", type: FieldType = FieldType.TEXT) =
        repo.createCollection(name, listOf(FieldDraft("Title", type, isPrimary = true)))
    private data class Setup(val old: SyncCommit, val next: SyncCommit, val root: SyncJournalSnapshot, val target: SyncRemoteTarget) {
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
        return Setup(old, next, root, target)
    }
    private fun edit(parent: SyncCommit, id: String, name: String) = SyncCommit.create(parent.scope, listOf(parent.id),
        SyncContent.capture(parent.content.collections.map { if (it.collection.id != id) it else
            it.copy(collection = it.collection.copy(name = name, nameKey = Rules.nameKey(name))) }))

    @Test fun recoveredOfflineDeviceJoinsSuccessorAndSurvivesReopenWithoutReplayingChanges() = runBlocking<Unit> {
        val name = "sync-recovered-handoff-reopen-${Rules.newId()}.db"
        try {
            val result = withOpen(name) { db ->
                val repo = CollectionRepository(db)
                val a = seed(repo); val b = seed(repo, "Series")
                val s = setup(db, repo)
                repo.renameCollection(a, "Offline films")
                val local = requireNotNull(SyncJournal(db).read())
                val remote = edit(s.next, b, "New series")
                val c = s.candidate(local.commits, listOf(s.next, remote))
                val evidence = s.observation(local.commits, listOf(s.next, remote, c.commit), listOf(c.proof))
                val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
                assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
                val joined = repo.applySyncRecoveredHandoff(local.enrollment, s.link, evidence)
                assertEquals(c.commit, joined.applied)
                assertEquals(local.enrollment.replicaId, joined.enrollment.replicaId)
                assertEquals(s.link.successor.epochId, joined.enrollment.epochId)
                assertEquals(local.applied.id, requireNotNull(joined.epochReceipt).row.sourceAppliedId)
                assertEquals(setOf(s.old.id), SyncEpochReceipt.coveredIds(requireNotNull(joined.epochReceipt).row))
                assertEquals(local.commits.toSet(), requireNotNull(joined.recoveryReceipt).oldHistory.toSet())
                assertEquals(listOf(c.proof), requireNotNull(joined.recoveryReceipt).completedProofs)
                assertNull(joined.handoffObservation)
                assertTrue(joined.pendingIds.isEmpty())
                assertEquals("Offline films", requireNotNull(repo.snapshot(a)).collection.name)
                assertEquals("New series", requireNotNull(repo.snapshot(b)).collection.name)
                val head = repo.initializeProfileState()
                assertEquals(backup.backupId, head.lastBackupId)
                assertTrue(head.needsBackup)
                assertEquals(backup.head.revision + 1, head.revision)
                Triple(joined, evidence, head)
            }
            withOpen(name) { db ->
                val repo = CollectionRepository(db)
                assertEquals(result.first, SyncJournal(db).read())
                assertEquals(result.first, repo.applySyncRecovery(result.first.enrollment, result.second))
                assertEquals(result.third, repo.initializeProfileState())
                assertEquals(5, db.syncJournalDao().commits(6).size)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun equalContentRecoveredHandoffPreservesExactLocalHeadAndBackupCoverage() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val s = setup(db, repo)
        repo.renameCollection(id, "Offline")
        val local = requireNotNull(SyncJournal(db).read())
        val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
        assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
        val head = repo.initializeProfileState()
        val c = s.candidate(local.commits, listOf(s.next))
        val evidence = s.observation(local.commits, listOf(s.next, c.commit), listOf(c.proof))
        val joined = repo.applySyncRecoveredHandoff(local.enrollment, s.link, evidence)
        assertEquals(c.commit, joined.applied)
        assertEquals(head, repo.initializeProfileState())
        assertFalse(repo.initializeProfileState().needsBackup)
        assertTrue(joined.pendingIds.isEmpty())
        assertEquals(1, db.syncJournalDao().recoveryReceiptCount())
        assertEquals(0, db.syncJournalDao().handoffObservationCount())
    } }

    @Test fun pendingEvidenceSurvivesReopenBlocksLegacyPathsAndProtectsNewOfflineEdit() = runBlocking<Unit> {
        val name = "sync-old-barrier-${Rules.newId()}.db"
        try {
            val saved = withOpen(name) { db ->
                val repo = CollectionRepository(db); val id = seed(repo); val s = setup(db, repo)
                repo.renameCollection(id, "Offline")
                val local = requireNotNull(SyncJournal(db).read())
                val c = s.candidate(local.commits, listOf(s.next))
                val pending = s.observation(local.commits, listOf(s.next), listOf(c.proof))
                val head = repo.initializeProfileState()
                assertTrue(runCatching { repo.applySyncRecoveredHandoff(local.enrollment, s.link, pending) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                val noted = requireNotNull(SyncJournal(db).read())
                assertEquals(setOf(c.proof.id), SyncLocalRecovery.ids(requireNotNull(noted.handoffObservation).knownProofIds))
                assertEquals(local.applied, noted.applied)
                assertEquals(local.pendingIds, noted.pendingIds)
                assertEquals(head, repo.initializeProfileState())
                Triple(s, c, id)
            }
            withOpen(name) { db ->
                val repo = CollectionRepository(db); val journal = SyncJournal(db)
                val (s, c, id) = saved
                val local = requireNotNull(journal.read())
                assertNotNull(local.handoffObservation)
                val omitted = s.observation(listOf(s.old), listOf(s.next))
                assertTrue(runCatching { journal.noteHandoffObservation(local.enrollment, s.link, omitted) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                assertTrue(runCatching { journal.observeVerified(local.enrollment, local.commits) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                assertTrue(runCatching { repo.applySyncReady(local.enrollment, local.applied.id) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                assertTrue(runCatching { repo.applySyncCoveredHandoff(local.enrollment, SyncEpochObservation.Linked(s.target,
                    SyncEpochTransition.verify(s.link, listOf(s.old), listOf(s.next)))) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                val complete = s.observation(local.commits, listOf(s.next, c.commit), listOf(c.proof))
                val noted = journal.noteHandoffObservation(local.enrollment, s.link, complete)
                val pending = s.observation(local.commits, listOf(s.next), listOf(c.proof))
                assertTrue(runCatching { journal.noteHandoffObservation(noted.enrollment, s.link, pending) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                repo.renameCollection(id, "Later offline edit")
                val newer = requireNotNull(journal.read())
                assertTrue(runCatching { repo.applySyncRecoveredHandoff(noted.enrollment, s.link, complete) }.exceptionOrNull() is SyncJournalStale)
                assertTrue(runCatching { repo.applySyncRecoveredHandoff(newer.enrollment, s.link, complete) }.exceptionOrNull() is SyncEpochRecoveryRequired)
                assertEquals(newer, journal.read())
                assertEquals("Later offline edit", requireNotNull(repo.snapshot(id)).collection.name)
                val second = s.candidate(newer.commits, listOf(s.next, c.commit), listOf(c.proof))
                val all = s.observation(newer.commits, listOf(s.next, c.commit, second.commit), listOf(c.proof, second.proof))
                val joined = repo.applySyncRecoveredHandoff(newer.enrollment, s.link, all)
                assertEquals(second.commit, joined.applied)
                assertEquals(listOf(c.proof, second.proof), requireNotNull(joined.recoveryReceipt).completedProofs)
                assertEquals("Later offline edit", requireNotNull(repo.snapshot(id)).collection.name)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun failedFinalReceiptRollsBackHandoffButKeepsObservation() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val other = seed(repo, "Series"); val s = setup(db, repo)
        repo.renameCollection(id, "Offline")
        val journal = SyncJournal(db); val local = requireNotNull(journal.read())
        val remote = edit(s.next, other, "Remote series")
        val c = s.candidate(local.commits, listOf(s.next, remote))
        val evidence = s.observation(local.commits, listOf(s.next, remote, c.commit), listOf(c.proof))
        val noted = journal.noteHandoffObservation(local.enrollment, s.link, evidence)
        val head = repo.initializeProfileState()
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER handoff_abort BEFORE INSERT ON sync_recovery_receipt BEGIN SELECT RAISE(ABORT, 'forced handoff failure'); END")
        try { assertTrue(runCatching { repo.applySyncRecoveredHandoff(noted.enrollment, s.link, evidence) }.isFailure) }
        finally { sqlite.execSQL("DROP TRIGGER handoff_abort") }
        assertEquals(noted, journal.read())
        assertEquals(head, repo.initializeProfileState())
        assertEquals(0, db.syncJournalDao().epochReceiptCount())
        assertEquals(0, db.syncJournalDao().recoveryReceiptCount())
        assertEquals(2, db.syncJournalDao().commits(6).size)
        assertEquals("Series", requireNotNull(repo.snapshot(other)).collection.name)
        assertEquals(c.commit, repo.applySyncRecoveredHandoff(noted.enrollment, s.link, evidence).applied)
    } }

    @Test fun historicalOriginalMustBeVerifiedBeforeOldDeviceCanJoin() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-handoff-images-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val id = seed(repo, "Images", FieldType.IMAGES); val s = setup(db, repo)
            val draft = Rules.newId(); val bytes = byteArrayOf(3, 5, 7, 9)
            val hash = store.exclusive { store.stage(draft, ByteArrayInputStream(bytes)) }
            val row = s.old.content.collections.single(); val card = CardEntity(Rules.newId(), id)
            val added = SyncCommit.create(s.old.scope, listOf(s.old.id), SyncContent.capture(listOf(row.copy(cards = listOf(card),
                values = listOf(FieldValueEntity(card.id, row.fields.single().id, id, textValue = hash))))))
            val deleted = SyncCommit.create(s.old.scope, listOf(added.id), s.old.content)
            val before = listOf(s.old, added, deleted)
            val c = s.candidate(before, listOf(s.next))
            val evidence = s.observation(before, listOf(s.next, c.commit), listOf(c.proof))
            val head = repo.initializeProfileState()
            assertTrue(runCatching { repo.applySyncRecoveredHandoff(s.root.enrollment, s.link, evidence) }.isFailure)
            val noted = requireNotNull(SyncJournal(db).read())
            assertNotNull(noted.handoffObservation)
            assertEquals(head, repo.initializeProfileState())
            val joined = repo.applySyncRecoveredHandoff(noted.enrollment, s.link, evidence, draft)
            assertEquals(c.commit, joined.applied)
            assertTrue(joined.applied.content.imageHashes.isEmpty())
            assertTrue(hash in db.syncJournalDao().allPinnedImages())
            assertTrue(bytes.contentEquals(store.requireOriginal(hash).readBytes()))
        } finally { dir.deleteRecursively() }
    } }

    @Test fun wrongAccountDeferredTailAndCompetingProofsNeverAuthorizeHandoff() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val s = setup(db, repo)
        val journal = SyncJournal(db)
        val ready = s.observation(listOf(s.old), listOf(s.next))
        assertTrue(runCatching { journal.noteHandoffObservation(s.root.enrollment, s.link,
            ready.copy(target = s.target.copy(accountId = "other-account"))) }.exceptionOrNull() is SyncJournalStale)
        assertNull(requireNotNull(journal.read()).handoffObservation)
        db.withTransaction {
            val dao = db.collectionDao(); val before = requireNotNull(dao.profileState())
            dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = "Deferred", nameKey = Rules.nameKey("Deferred")))
            val next = before.changed()
            SyncJournal(db, localCommitLimit = 1).captureLocalChange(before, next)
            dao.upsertProfileState(next)
        }
        val local = requireNotNull(journal.read())
        assertTrue(runCatching { repo.applySyncRecoveredHandoff(local.enrollment, s.link, ready) }.exceptionOrNull() is SyncJournalDeferred)
        val noted = requireNotNull(journal.read())
        assertNotNull(noted.handoffObservation)
        assertEquals(local.deferredLocal, noted.deferredLocal)
        val one = edit(s.old, id, "A"); val two = edit(s.old, id, "B")
        val a = s.candidate(listOf(s.old, one), listOf(s.next)); val b = s.candidate(listOf(s.old, two), listOf(s.next))
        val competing = SyncRemoteRecoveryObservation(s.target, SyncRecoveryStatus.Competing(listOf(a.proof, b.proof)))
        val marked = journal.noteHandoffObservation(noted.enrollment, s.link, competing)
        assertEquals(setOf(a.proof.id, b.proof.id), SyncLocalRecovery.ids(requireNotNull(marked.handoffObservation).knownProofIds))
        assertTrue(runCatching { journal.noteHandoffObservation(marked.enrollment, s.link, ready) }.exceptionOrNull() is SyncEpochRecoveryRequired)
        assertEquals("Deferred", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(local.deferredLocal, marked.deferredLocal)
    } }

    @Test fun storedLateSourceHeadRequiresRecoveryResultInActualHandoffAncestry() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val s = setup(db, repo)
        repo.renameCollection(id, "Offline")
        val journal = SyncJournal(db); val local = requireNotNull(journal.read())
        val c = s.candidate(local.commits, listOf(s.next))
        val evidence = s.observation(local.commits, listOf(s.next, c.commit), listOf(c.proof))
        repo.applySyncRecoveredHandoff(local.enrollment, s.link, evidence)
        repo.renameCollection(id, "Later")
        val row = requireNotNull(db.syncJournalDao().epochReceipt())
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("UPDATE sync_epoch_receipt SET successorAppliedId = ?, successorStateId = ?", arrayOf(s.next.id, Rules.newId()))
        assertTrue(runCatching { journal.read() }.isFailure)
        sqlite.execSQL("UPDATE sync_epoch_receipt SET successorAppliedId = ?, successorStateId = ?", arrayOf(row.successorAppliedId, row.successorStateId))
        assertEquals("Later", requireNotNull(journal.read()).applied.content.collections.single().collection.name)
    } }
}
