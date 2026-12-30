package com.valenting.ratinglist.data.sync

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.backup.PortableProfileBackup
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class SyncApplyTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-apply-${CollectionRules.newId()}.db"
        val db = Room.databaseBuilder(context, RatingListDatabase::class.java, name).addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
        try { block(db) } finally { db.close(); context.deleteDatabase(name) }
    }
    private suspend fun seed(repo: CollectionRepository): String = repo.createCollection("Films",
        listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
    private suspend fun enroll(db: RatingListDatabase, repo: CollectionRepository) =
        SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
    private fun child(parent: SyncCommit, change: (CollectionSnapshot) -> CollectionSnapshot) =
        SyncCommit.create(parent.scope, listOf(parent.id), SyncContent.capture(parent.content.collections.map(change)))
    private fun rename(s: CollectionSnapshot, name: String) = s.copy(collection = s.collection.copy(name = name, nameKey = CollectionRules.nameKey(name)))
    private fun SyncJournalSnapshot.ready() = (plan as SyncPlan.Ready).commit

    @Test fun receivedFastForwardPreservesLatestLocalBrowsingAndBackupReceiptWithoutEcho() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val note = requireNotNull(repo.snapshot(id)).fields.single { it.type == "LONG_TEXT" }
        val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
        assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
        val root = enroll(db, repo)
        val remote = child(root.applied) { rename(it, "Remote") }
        val journal = SyncJournal(db)
        val observed = journal.observeVerified(root.enrollment, listOf(root.applied, remote))
        val criteria = SearchCodec.encode(mapOf(note.id to SearchCriterion.Text("local")))
        repo.updateAdvancedSorting(id, note.id, true, "DEFAULT", criteria)
        assertEquals(observed, journal.read())
        val result = repo.applySyncReady(observed.enrollment, remote.id)
        assertEquals(remote, result.applied)
        assertEquals(2, result.commits.size)
        assertTrue(result.pendingIds.isEmpty())
        val current = requireNotNull(repo.snapshot(id))
        assertEquals("Remote", current.collection.name)
        assertEquals(note.id, current.collection.sortFieldId)
        assertTrue(current.collection.descending)
        assertEquals(criteria, current.collection.searchCriteria)
        val head = repo.initializeProfileState()
        assertEquals(backup.head.revision + 1, head.revision)
        assertEquals(backup.backupId, head.lastBackupId)
        assertTrue(head.needsBackup)
        assertEquals(result, repo.applySyncReady(result.enrollment, remote.id))
        assertEquals(head, repo.initializeProfileState())
    } }

    @Test fun concurrentIndependentEditsApplyOnePendingMergeAndExactAcknowledgment() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val primary = requireNotNull(repo.snapshot(id)).primaryField()
        val cardId = repo.createCard(id, mapOf(primary.id to FieldValue.Text("Original")))
        val root = enroll(db, repo)
        repo.updateCard(cardId, mapOf(primary.id to FieldValue.Text("Local edit")))
        val journal = SyncJournal(db)
        val local = requireNotNull(journal.read())
        val remote = child(root.applied) { rename(it, "Remote rename") }
        val observed = journal.observeVerified(local.enrollment, listOf(root.applied, local.applied, remote))
        val merged = observed.ready()
        assertEquals(SyncCommitKind.MERGE, merged.kind)
        val applied = repo.applySyncReady(observed.enrollment, merged.id)
        assertEquals(merged, applied.applied)
        assertEquals(setOf(merged.id), applied.pendingIds)
        assertEquals(4, applied.commits.size)
        val current = requireNotNull(repo.snapshot(id))
        assertEquals("Remote rename", current.collection.name)
        assertEquals("Local edit", current.primaryRaw(cardId))
        val head = repo.initializeProfileState()
        val acknowledged = journal.observeVerified(applied.enrollment, listOf(merged))
        assertTrue(acknowledged.pendingIds.isEmpty())
        assertEquals(head, repo.initializeProfileState())
        assertEquals(acknowledged, repo.applySyncReady(acknowledged.enrollment, merged.id))
    } }

    @Test fun equivalentRemoteHistoryAdvancesCausalMappingWithoutChangingBackupHead() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val changed = child(root.applied) { rename(it, "Temporary") }
        val reverted = SyncCommit.create(changed.scope, listOf(changed.id), root.applied.content)
        val journal = SyncJournal(db)
        val observed = journal.observeVerified(root.enrollment, listOf(root.applied, changed, reverted))
        val head = repo.initializeProfileState()
        val result = repo.applySyncReady(observed.enrollment, reverted.id)
        assertEquals(reverted, result.applied)
        assertEquals(head, repo.initializeProfileState())
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
        assertTrue(result.pendingIds.isEmpty())
    } }

    @Test fun outdatedPreparationAndUnresolvedConflictNeverOverwriteLocalEdit() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val journal = SyncJournal(db)
        val remote = child(root.applied) { rename(it, "Remote") }
        val observed = journal.observeVerified(root.enrollment, listOf(remote))
        repo.renameCollection(id, "New local")
        val latest = requireNotNull(journal.read())
        val head = repo.initializeProfileState()
        assertTrue(latest.plan is SyncPlan.Conflict)
        assertTrue(runCatching { repo.applySyncReady(observed.enrollment, remote.id) }.exceptionOrNull() is SyncJournalStale)
        assertTrue(runCatching { repo.applySyncReady(latest.enrollment, remote.id) }.exceptionOrNull() is SyncJournalConflict)
        assertEquals(latest, journal.read())
        assertEquals(head, repo.initializeProfileState())
        assertEquals("New local", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun abortedApplicationRollsBackMergeRowsOutboxAndBackupHead() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val root = enroll(db, repo)
        val primary = requireNotNull(repo.snapshot(id)).primaryField()
        repo.createCard(id, mapOf(primary.id to FieldValue.Text("Local")))
        val journal = SyncJournal(db)
        val local = requireNotNull(journal.read())
        val remote = child(root.applied) { rename(it, "Remote") }
        val observed = journal.observeVerified(local.enrollment, listOf(remote))
        val head = repo.initializeProfileState()
        val before = repo.snapshot(id)
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER sync_test_abort BEFORE INSERT ON collections BEGIN SELECT RAISE(ABORT, 'forced sync failure'); END")
        try { assertTrue(runCatching { repo.applySyncReady(observed.enrollment, observed.ready().id) }.isFailure) }
        finally { sqlite.execSQL("DROP TRIGGER sync_test_abort") }
        assertEquals(before, repo.snapshot(id))
        assertEquals(head, repo.initializeProfileState())
        assertEquals(observed, journal.read())
        assertEquals(observed.ready(), repo.applySyncReady(observed.enrollment, observed.ready().id).applied)
    } }

    @Test fun missingOrCorruptOriginalBlocksApplicationUntilVerifiedBytesAreStaged() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-apply-${CollectionRules.newId()}")
        try {
            val originals = File(dir, "originals")
            val store = ImageBlobStore(originals, File(dir, "drafts")) { /* synthetic bytes in storage-only test */ }
            val repo = CollectionRepository(db, store)
            val id = repo.createCollection("Images", listOf(FieldDraft("Image", FieldType.IMAGES, isPrimary = true)))
            val root = enroll(db, repo)
            val draft = CollectionRules.newId()
            val bytes = byteArrayOf(8, 6, 7, 5, 3, 0, 9)
            val hash = store.exclusive { store.stage(draft, ByteArrayInputStream(bytes)) }
            val card = CardEntity(CollectionRules.newId(), id, null)
            val remote = child(root.applied) { it.copy(cards = listOf(card), values = listOf(
                FieldValueEntity(card.id, it.primaryField().id, id, textValue = hash))) }
            val journal = SyncJournal(db)
            val observed = journal.observeVerified(root.enrollment, listOf(remote))
            val head = repo.initializeProfileState()
            assertTrue(runCatching { repo.applySyncReady(observed.enrollment, remote.id) }.isFailure)
            assertTrue(originals.isDirectory || originals.mkdirs())
            File(originals, hash).writeBytes(byteArrayOf(1))
            assertTrue(runCatching { repo.applySyncReady(observed.enrollment, remote.id) }.isFailure)
            assertEquals(head, repo.initializeProfileState())
            assertEquals(observed, journal.read())
            assertTrue(requireNotNull(repo.snapshot(id)).cards.isEmpty())
            val applied = repo.applySyncReady(observed.enrollment, remote.id, draft)
            assertEquals(remote, applied.applied)
            assertTrue(store.requireOriginal(hash).readBytes().contentEquals(bytes))
            val deletion = child(remote) { it.copy(cards = emptyList(), values = emptyList()) }
            val next = journal.observeVerified(applied.enrollment, listOf(deletion))
            repo.applySyncReady(next.enrollment, deletion.id)
            repo.recoverImages()
            assertTrue(requireNotNull(repo.snapshot(id)).cards.isEmpty())
            assertTrue(store.requireOriginal(hash).readBytes().contentEquals(bytes))
        } finally { dir.deleteRecursively() }
    } }

    @Test fun openDraftCannotSaveOrDeleteOverRemoteChangeButLocalBrowsingDoesNotInvalidateIt() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db)
        val id = seed(repo)
        val primary = requireNotNull(repo.snapshot(id)).primaryField()
        val card = repo.createCard(id, mapOf(primary.id to FieldValue.Text("Before")))
        val root = enroll(db, repo)
        val draft = requireNotNull(repo.snapshot(id))
        repo.updateSorting(id, primary.id, true)
        repo.updateCard(card, mapOf(primary.id to FieldValue.Text("Before")), expectedSnapshot = draft)
        val remote = child(root.applied) { it.copy(values = it.values.map { v -> v.copy(textValue = "Remote") }) }
        val journal = SyncJournal(db)
        val observed = journal.observeVerified(requireNotNull(journal.read()).enrollment, listOf(remote))
        val applied = repo.applySyncReady(observed.enrollment, remote.id)
        val head = repo.initializeProfileState()
        assertTrue(runCatching { repo.updateCard(card, mapOf(primary.id to FieldValue.Text("Draft")), expectedSnapshot = draft) }.exceptionOrNull() is SyncDraftChanged)
        assertTrue(runCatching { repo.createCard(id, mapOf(primary.id to FieldValue.Text("Draft")), expectedSnapshot = draft) }.exceptionOrNull() is SyncDraftChanged)
        assertTrue(runCatching { repo.deleteCard(card, expectedSnapshot = draft) }.exceptionOrNull() is SyncDraftChanged)
        assertEquals(applied, journal.read())
        assertEquals(head, repo.initializeProfileState())
        val fresh = requireNotNull(repo.snapshot(id))
        assertEquals("Remote", fresh.primaryRaw(card))
        repo.updateCard(card, mapOf(primary.id to FieldValue.Text("Reviewed")), expectedSnapshot = fresh)
        assertEquals("Reviewed", requireNotNull(repo.snapshot(id)).primaryRaw(card))
    } }

    @Test fun fullReminderFixtureAppliesRemoteChangesWithoutLosingExistingRowsOrLocalActivations() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-fixture-apply-${CollectionRules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { /* exact fixture bytes checked by digest and archive CRC */ }
            val draft = CollectionRules.newId()
            val profile = store.exclusive {
                InstrumentationRegistry.getInstrumentation().context.assets.open("rating-list-test-profile-reminders.zip").use {
                    PortableProfileBackup.read(it, store, draft)
                }
            }
            val repo = CollectionRepository(db, store, reminderDeviceId = CollectionRules.newId())
            repo.replaceProfile(profile, imageDraftId = draft)
            repo.activateReminders()
            val before = profile.collections.map { requireNotNull(repo.snapshot(it.collection.id)) }
            assertTrue(before.flatMap { it.values }.mapNotNull { it.dateEntryMetadata }
                .flatMap(DateEntryMetadataCodec::decode).any { it.activation != null })
            val root = enroll(db, repo)
            // Rebuild collections with Choice FK references, archived fields,
            // active reminders and images, rather than only testing empty templates.
            val remote = child(root.applied) { rename(it, it.collection.name + " synced") }
            val journal = SyncJournal(db)
            val observed = journal.observeVerified(root.enrollment, listOf(root.applied, remote))
            val result = repo.applySyncReady(observed.enrollment, remote.id)
            assertEquals(remote, result.applied)
            val after = before.map { requireNotNull(repo.snapshot(it.collection.id)) }
            assertEquals(before.map { rename(it, it.collection.name + " synced") }, after)
            assertEquals(remote.content, SyncContent.capture(after))
            assertEquals(profile.imageHashes, result.applied.content.imageHashes)
            for (hash in profile.imageHashes) assertTrue(store.requireOriginal(hash).isFile)
            db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToNext()) }
            db.openHelper.readableDatabase.query("PRAGMA integrity_check").use {
                assertTrue(it.moveToNext()); assertEquals("ok", it.getString(0)); assertFalse(it.moveToNext())
            }
        } finally { dir.deleteRecursively() }
    } }
}
