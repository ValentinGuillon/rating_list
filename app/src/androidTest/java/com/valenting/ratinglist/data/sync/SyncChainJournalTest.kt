package com.valenting.ratinglist.data.sync

import androidx.room.Room
import androidx.room.withTransaction
import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.CloudReservedFiles
import com.valenting.ratinglist.data.cloud.CloudSlotOccupied
import java.io.InputStream
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.domain.FieldValue
import java.io.ByteArrayInputStream
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.data.preferences.AppPreferences
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldDraft
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.DateEntryMetadata
import com.valenting.ratinglist.domain.DateEntryMetadataCodec
import com.valenting.ratinglist.domain.DateReminder
import com.valenting.ratinglist.domain.PartialDate
import com.valenting.ratinglist.domain.ImageValues
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncChainJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name).build()
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-chain-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private suspend fun seed(repo: CollectionRepository, name: String = "Films") =
        repo.createCollection(name, listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true)))
    private suspend fun enroll(db: RatingListDatabase, repo: CollectionRepository) =
        SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
    private fun edit(c: SyncCommit, id: String, name: String) = SyncCommit.create(c.scope, listOf(c.id),
        SyncContent.capture(c.content.collections.map { s -> if (s.collection.id != id) s else
            s.copy(collection = s.collection.copy(name = name, nameKey = Rules.nameKey(name))) }))
    private fun observe(root: SyncCommit, history: List<SyncCommit>) =
        SyncChainObservation(SyncRemoteTarget("synthetic-account", "debug", root.scope), SyncEpochChain.verify(root.scope, history))
    private fun failure(block: Result<*>): Throwable = checkNotNull(block.exceptionOrNull())

    @Test fun unacceptedSuccessorCannotReplaceLocalHistoryOrPendingEdits() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val journal = SyncJournal(db); val id = seed(repo)
        val start = enroll(db, repo); val r = start.applied
        repo.applySyncChain(start.enrollment, observe(r, listOf(r)))
        repo.renameCollection(id, "Offline edit")
        val local = requireNotNull(journal.read()); val head = repo.initializeProfileState()
        val successor = SyncCommit.create(SyncEpochLink.from(r).successor, emptyList(), r.content)
        val unaccepted = observe(successor, listOf(successor))
        assertTrue(runCatching { repo.applySyncChain(local.enrollment, unaccepted) }.isFailure)
        assertEquals(local, journal.read()); assertEquals(head, repo.initializeProfileState())
        assertEquals("Offline edit", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun activeConflictKeepsBothAlternativesAndLiveLocalData() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val journal = SyncJournal(db)
        val local = enroll(db, repo); val r = local.applied
        repo.applySyncChain(local.enrollment, observe(r, listOf(r)))
        repo.renameCollection(id, "Local")
        val before = requireNotNull(journal.read()); val remote = edit(r, id, "Remote")
        val after = repo.applySyncChain(before.enrollment, observe(r, listOf(r, remote)))
        assertTrue(after.plan is SyncPlan.Conflict); assertEquals(before.applied, after.applied)
        assertTrue(after.commits.containsAll(listOf(before.applied, remote)))
        assertEquals(before.pendingIds, after.pendingIds)
        assertEquals("Local", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(after, journal.read())
    } }

    @Test fun wrongAccountAndChangedObservationCannotReplaceLocalData() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val journal = SyncJournal(db)
        val local = enroll(db, repo); val r = local.applied
        val obs = observe(r, listOf(r, edit(r, id, "Remote")))
        assertTrue(failure(runCatching { repo.applySyncChain(local.enrollment, obs.copy(target = obs.target.copy(accountId = "other"))) }) is SyncJournalStale)
        assertEquals(local, journal.read()); assertTrue(db.syncJournalDao().chainEvidence().isEmpty())
        val noted = journal.noteChainObservation(local.enrollment, obs)
        repo.renameCollection(id, "New local edit")
        assertTrue(failure(runCatching { journal.applyChain(noted.enrollment, obs) { error("Must not write") } }) is SyncJournalStale)
        assertEquals("New local edit", requireNotNull(repo.snapshot(id)).collection.name)
        assertNull(requireNotNull(journal.read()).localChain?.applied)
    } }

    @Test fun failedAppliedReceiptRollsBackAllHistoryAndDomainWritesButKeepsObservation() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val id = seed(repo); val journal = SyncJournal(db)
        val local = enroll(db, repo); val r = local.applied
        val remote = edit(r, id, "Remote"); val obs = observe(r, listOf(r, remote))
        val before = repo.initializeProfileState()
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER chain_abort BEFORE INSERT ON sync_chain_evidence WHEN NEW.slot = 'applied' BEGIN SELECT RAISE(ABORT, 'forced chain failure'); END")
        try { assertTrue(runCatching { repo.applySyncChain(local.enrollment, obs) }.isFailure) }
        finally { sqlite.execSQL("DROP TRIGGER chain_abort") }
        val noted = requireNotNull(journal.read())
        assertEquals(local.applied, noted.applied); assertNull(noted.localChain?.applied)
        assertEquals(1, db.syncJournalDao().commits(5).size)
        assertEquals(before, repo.initializeProfileState()); assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
        assertEquals(remote, repo.applySyncChain(noted.enrollment, obs).applied)
    } }

    private class ReadDrive(val target: SyncRemoteTarget, private val idPrefix: String = "") : CloudReservedFiles {
        val records = linkedMapOf<CloudFile, ByteArray>()
        var failListing = false
        var failBeforeName: String? = null
        var failAfterName: String? = null
        var failAfterEvent: String? = null
        var serverMillis: Long? = null
        var afterList: (() -> Unit)? = null
        var beforeRead: suspend (String) -> Unit = { }
        private var serial = 0
        private val reservations = mutableSetOf<String>()
        var loseAcceptedSlot = false
        var listCalls = 0
        var mediaReads = 0
        var lookupCalls = 0
        override suspend fun reserveId(): String = "${idPrefix}reserved-${serial++}".also { reservations += it }
        override suspend fun findReserved(id: String): CloudFile? {
            lookupCalls++
            return records.keys.singleOrNull { it.id == id }
        }
        override suspend fun createReserved(id: String, name: String, file: File, properties: Map<String, String>): CloudFile {
            require(id in reservations)
            if (findReserved(id) != null) throw CloudSlotOccupied()
            val bytes = file.readBytes()
            val saved = CloudFile(id, name, bytes.size.toLong(), syncBytesHash(bytes), properties, serverMillis)
            records[saved] = bytes
            if (loseAcceptedSlot && properties["syncSlotRecord"] == "1") error("Simulated lost slot response")
            return saved
        }
        private fun add(name: String, bytes: ByteArray, properties: Map<String, String>): CloudFile =
            CloudFile("${idPrefix}record-${serial++}", name, bytes.size.toLong(), syncBytesHash(bytes), properties, serverMillis).also { records[it] = bytes }
        fun commit(c: SyncCommit, history: List<SyncCommit>): CloudFile {
            val bytes = SyncWireCommit.encode(c, history.associateBy { it.id })
            return add(target.copy(scope = c.scope).commitName(c.id), bytes,
                mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to syncBytesHash(bytes)))
        }
        fun original(hash: String, bytes: ByteArray): CloudFile = add(target.imageName(hash), bytes,
            mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash))
        override suspend fun list(): List<CloudFile> {
            listCalls++
            check(!failListing) { "Simulated unavailable listing" }
            return records.keys.toList().also { afterList?.invoke() }
        }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            mediaReads++
            beforeRead(id)
            return records.entries.single { it.key.id == id }.value.inputStream().use(read)
        }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            check(name != failBeforeName) { "Simulated interrupted upload" }
            val fileRecord = add(name, file.readBytes(), properties)
            check(name != failAfterName && (failAfterEvent == null || properties["event"] != failAfterEvent)) { "Simulated lost upload response" }
            return fileRecord
        }
        var allowDuplicateCleanup = false
        override suspend fun delete(id: String) {
            check(allowDuplicateCleanup) { "Unexpected remote deletion" }
            records.keys.singleOrNull { it.id == id }?.let { records.remove(it) }
        }
        suspend fun reader() = SyncRemoteChain.open(target, target.namespace, this) { target.accountId }
    }

    @Test fun durableInitialReadAndNewFailedAttemptRejectEarlierReceipt() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val journal = SyncJournal(db); val id = seed(repo)
        val start = enroll(db, repo); val r = start.applied
        val remote = ReadDrive(SyncRemoteTarget(start.enrollment.accountId, start.enrollment.namespace, r.scope))
        remote.commit(r, listOf(r))
        val reader = remote.reader()
        val first = reader.observeDurably(journal, start.enrollment)
        val noted = requireNotNull(journal.read())
        val applied = repo.applySyncChain(noted.enrollment, first)
        assertEquals(r, applied.applied); assertTrue(applied.pendingIds.isEmpty())
        assertEquals(setOf(r.id), requireNotNull(applied.localChain?.manifest).ids)
        assertEquals(3, db.syncJournalDao().chainEvidence().size)
        val backup = requireNotNull(repo.exportProfile(AppPreferences()).metadata)
        assertTrue(repo.recordSuccessfulBackup(backup).coversCurrent)
        val state = repo.initializeProfileState()
        val untracked = reader.observe()
        remote.failListing = true
        assertTrue(runCatching { reader.observeDurably(journal, applied.enrollment) }.isFailure)
        val blocked = requireNotNull(journal.read())
        assertNotEquals(first.readId, requireNotNull(blocked.chainReadFence).readId)
        assertTrue(runCatching { repo.applySyncChain(blocked.enrollment, first) }.isFailure)
        assertTrue(runCatching { repo.applySyncChain(blocked.enrollment, untracked) }.isFailure)
        assertTrue(runCatching { journal.observeVerified(blocked.enrollment, listOf(r)) }.isFailure)
        assertEquals(state, repo.initializeProfileState())
        repo.renameCollection(id, "Offline edit")
        assertEquals("Offline edit", requireNotNull(repo.snapshot(id)).collection.name)
        remote.failListing = false
        val updated = requireNotNull(journal.read())
        val current = reader.observeDurably(journal, updated.enrollment)
        val ready = requireNotNull(journal.read())
        val final = repo.applySyncChain(ready.enrollment, current)
        assertEquals(updated.applied, final.applied); assertEquals(updated.pendingIds, final.pendingIds)
        assertEquals("Offline edit", requireNotNull(repo.snapshot(id)).collection.name)
    } }

    @Test fun unsupportedRecordRemainsDurableBarrierAcrossReopen() = runBlocking<Unit> {
        val name = "sync-obsolete-record-${Rules.newId()}.db"
        try {
            val remote = withOpen(name) { db ->
                val repo = CollectionRepository(db); val journal = SyncJournal(db); val id = seed(repo)
                val start = enroll(db, repo); val r = start.applied
                val target = SyncRemoteTarget(start.enrollment.accountId, start.enrollment.namespace, r.scope)
                val drive = ReadDrive(target); drive.commit(r, listOf(r))
                val first = drive.reader().observeDurably(journal, start.enrollment)
                val ready = repo.applySyncChain(requireNotNull(journal.read()).enrollment, first)
                val ticket = journal.beginChainRead(ready.enrollment, target)
                journal.noteChainInventory(ticket, listOf("${target.prefix}${r.scope.profileId}-${r.scope.epochId}-recovery-${r.id}.bin"))
                repo.renameCollection(id, "Offline edit")
                drive
            }
            withOpen(name) { db ->
                val journal = SyncJournal(db); val repo = CollectionRepository(db)
                val before = requireNotNull(journal.read()); val head = repo.initializeProfileState()
                assertEquals(2, requireNotNull(before.chainReadFence).required.size)
                assertTrue(runCatching { remote.reader().observeDurably(journal, before.enrollment) }.isFailure)
                val after = requireNotNull(journal.read())
                assertEquals(before.chainReadFence?.required, after.chainReadFence?.required)
                assertEquals(before.applied, after.applied); assertEquals(before.pendingIds, after.pendingIds)
                assertEquals(head, repo.initializeProfileState())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun changedFinalListingRetainsNewRecordAndTracksImageReceive() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-read-fence-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val journal = SyncJournal(db); val id = seed(repo)
            val start = enroll(db, repo); val r = start.applied; val later = edit(r, id, "Later")
            val remote = ReadDrive(SyncRemoteTarget(start.enrollment.accountId, start.enrollment.namespace, r.scope))
            remote.commit(r, listOf(r))
            var added: CloudFile? = null
            remote.afterList = { if (added == null) added = remote.commit(later, listOf(r, later)) }
            assertTrue(runCatching { remote.reader().receiveDurably(journal, start.enrollment, store) }.isFailure)
            remote.afterList = null
            val blocked = requireNotNull(journal.read())
            assertEquals(2, requireNotNull(blocked.chainReadFence).required.size)
            val removed = requireNotNull(added); val bytes = requireNotNull(remote.records.remove(removed))
            assertTrue(runCatching { remote.reader().receiveDurably(journal, blocked.enrollment, store) }.isFailure)
            remote.records[removed] = bytes
            val current = requireNotNull(journal.read())
            val received = remote.reader().receiveDurably(journal, current.enrollment, store)
            try {
                val final = repo.applySyncChain(requireNotNull(journal.read()).enrollment, received.observation, received.draftId)
                assertEquals(later, final.applied)
                assertEquals("Later", requireNotNull(repo.snapshot(id)).collection.name)
            } finally { store.discard(received.draftId) }
        } finally { dir.deleteRecursively() }
    } }

    @Test fun supersededReadStillPreservesNewEvidenceButCannotAuthorizeApplication() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val journal = SyncJournal(db); val id = seed(repo)
        val start = enroll(db, repo); val r = start.applied; val later = edit(r, id, "Later")
        val target = SyncRemoteTarget(start.enrollment.accountId, start.enrollment.namespace, r.scope)
        val first = journal.beginChainRead(start.enrollment, target)
        val second = journal.beginChainRead(requireNotNull(journal.read()).enrollment, target)
        journal.noteChainInventory(second, listOf(target.commitName(r.id)))
        val observed = SyncChainObservation(target, SyncEpochChain.verify(r.scope, listOf(r)))
        val verified = journal.verifyChainRead(second, observed)
        // A slow first request returns evidence after the second request.
        assertTrue(runCatching { journal.noteChainInventory(first, listOf(target.commitName(later.id))) }.exceptionOrNull() is SyncJournalStale)
        val current = requireNotNull(journal.read())
        assertEquals(2, requireNotNull(current.chainReadFence).required.size)
        assertEquals(second.id, requireNotNull(current.chainReadFence).readId)
        assertTrue(runCatching { repo.applySyncChain(current.enrollment, verified) }.isFailure)
        assertTrue(runCatching { journal.verifyChainRead(first, observed) }.isFailure)
        assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
        val remote = ReadDrive(target); remote.commit(r, listOf(r)); remote.commit(later, listOf(r, later))
        val complete = remote.reader().observeDurably(journal, current.enrollment)
        val applied = repo.applySyncChain(requireNotNull(journal.read()).enrollment, complete)
        assertEquals(later, applied.applied)
        assertEquals("Later", requireNotNull(repo.snapshot(id)).collection.name)
    } }


    private suspend fun orphanOriginal(store: ImageBlobStore, bytes: ByteArray): String = store.exclusive {
        val draft = Rules.newId(); val hash = store.stage(draft, bytes.inputStream())
        store.install(setOf(hash), draft); store.discard(draft); hash
    }

    @Test fun localCleanupKeepsHistoricalArchivedPendingAndDraftImages() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-cleanup-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val journal = SyncJournal(db)
            val id = repo.createCollection("Images", listOf(FieldDraft("Image", FieldType.IMAGES, isPrimary = true)))
            val field = requireNotNull(repo.snapshot(id)).primaryField()
            val first = Rules.newId(); val historical = store.stage(first, byteArrayOf(1, 2, 3).inputStream())
            val card = repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(historical))), imageDraftId = first)
            store.discard(first); enroll(db, repo); repo.deleteCard(card)
            val second = Rules.newId(); val pending = store.stage(second, byteArrayOf(4, 5, 6).inputStream())
            repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(pending))), imageDraftId = second)
            store.discard(second)
            repo.setCollectionArchived(id, true)
            val orphan = orphanOriginal(store, byteArrayOf(7, 8, 9))
            val draft = Rules.newId(); val unsaved = store.stage(draft, byteArrayOf(10, 11, 12).inputStream())
            val before = requireNotNull(journal.read()); val head = repo.initializeProfileState()
            assertTrue(before.pendingIds.isNotEmpty()); assertEquals(setOf(pending), before.applied.content.imageHashes)
            assertEquals(setOf(historical, pending), journal.retainedImagesForCollection())
            repo.recoverImages()
            assertNull(store.find(orphan)); assertTrue(store.requireOriginal(historical).isFile)
            assertTrue(store.requireOriginal(pending).isFile); assertTrue(requireNotNull(store.find(unsaved, draft)).isFile)
            assertEquals(before, journal.read()); assertEquals(head, repo.initializeProfileState())
            // A failed save must not leave the original installed, nor destroy
            // the editor's draft or advance the shared state.
            assertTrue(runCatching { repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(unsaved))), imageDraftId = draft) }.isFailure)
            assertNull(store.find(unsaved)); assertTrue(requireNotNull(store.find(unsaved, draft)).isFile)
            assertEquals(before, journal.read()); assertEquals(head, repo.initializeProfileState())
        } finally { dir.deleteRecursively() }
    } }

    @Test fun cleanupWaitsForIncompleteTrackedEvidenceAndReleasesUnpinnedFilesAfterApply() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-cleanup-evidence-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val journal = SyncJournal(db); val id = seed(repo)
            val start = enroll(db, repo); val r = start.applied
            val remote = ReadDrive(SyncRemoteTarget(start.enrollment.accountId, start.enrollment.namespace, r.scope))
            remote.commit(r, listOf(r)); val first = remote.reader().observeDurably(journal, start.enrollment)
            val ready = repo.applySyncChain(requireNotNull(journal.read()).enrollment, first)
            val changed = edit(r, id, "Remote edit"); val added = remote.commit(changed, listOf(r, changed))
            val orphan = orphanOriginal(store, byteArrayOf(31, 32, 33))
            // Seeing a new logical name does not yet prove its contents or
            // cover all of its original images.
            val ticket = journal.beginChainRead(ready.enrollment, remote.target)
            journal.noteChainInventory(ticket, listOf(added.name))
            assertNull(journal.retainedImagesForCollection()); repo.recoverImages()
            assertTrue(store.requireOriginal(orphan).isFile)
            val observation = remote.reader().observeDurably(journal, requireNotNull(journal.read()).enrollment)
            val noted = journal.noteChainObservation(requireNotNull(journal.read()).enrollment, observation)
            assertNull(journal.retainedImagesForCollection()); repo.recoverImages()
            assertTrue(store.requireOriginal(orphan).isFile)
            val applied = repo.applySyncChain(noted.enrollment, observation)
            assertEquals(changed, applied.applied); assertEquals(emptySet<String>(), journal.retainedImagesForCollection())
            repo.recoverImages(); assertNull(store.find(orphan))
        } finally { dir.deleteRecursively() }
    } }

    @Test fun missingHistoricalPinCannotAuthorizeRemovalOfAnyOriginal() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-cleanup-damaged-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store)
            val id = repo.createCollection("Images", listOf(FieldDraft("Image", FieldType.IMAGES, isPrimary = true)))
            val field = requireNotNull(repo.snapshot(id)).primaryField()
            val draft = Rules.newId(); val historical = store.stage(draft, byteArrayOf(41, 42, 43).inputStream())
            val card = repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(historical))), imageDraftId = draft)
            store.discard(draft); enroll(db, repo); repo.deleteCard(card)
            val orphan = orphanOriginal(store, byteArrayOf(51, 52, 53))
            db.openHelper.writableDatabase.execSQL("DELETE FROM sync_image_pins")
            assertTrue(runCatching { repo.recoverImages() }.isFailure)
            assertTrue(store.requireOriginal(historical).isFile); assertTrue(store.requireOriginal(orphan).isFile)
        } finally { dir.deleteRecursively() }
    } }

    @Test fun deferredLocalTailPreventsUnreferencedOriginalCleanup() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-cleanup-deferred-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val journal = SyncJournal(db); val id = seed(repo)
            enroll(db, repo)
            db.withTransaction {
                val dao = db.collectionDao(); val before = requireNotNull(dao.profileState())
                val bounded = SyncJournal(db, localCommitLimit = 1)
                bounded.verifyDeferredBeforeEdit()
                dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = "Deferred", nameKey = Rules.nameKey("Deferred")))
                val changed = before.changed()
                bounded.captureLocalChange(before, changed); dao.upsertProfileState(changed)
            }
            val orphan = orphanOriginal(store, byteArrayOf(61, 62, 63))
            val local = requireNotNull(journal.read()); assertNotNull(local.deferredLocal)
            assertNull(journal.retainedImagesForCollection()); repo.recoverImages()
            assertTrue(store.requireOriginal(orphan).isFile)
            val materialized = journal.retryDeferredLocal(local.enrollment, requireNotNull(local.deferredLocal).marker.liveStateId)
            assertNull(materialized.deferredLocal); assertEquals(emptySet<String>(), journal.retainedImagesForCollection())
            repo.recoverImages(); assertNull(store.find(orphan))
        } finally { dir.deleteRecursively() }
    } }

    @Test fun unresolvedConflictPinsBothImageAlternativesDuringCleanup() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-cleanup-conflict-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val journal = SyncJournal(db)
            val id = repo.createCollection("Images", listOf(FieldDraft("Image", FieldType.IMAGES, isPrimary = true)))
            val field = requireNotNull(repo.snapshot(id)).primaryField()
            val initialDraft = Rules.newId(); val original = store.stage(initialDraft, byteArrayOf(71, 72).inputStream())
            val card = repo.createCard(id, mapOf(field.id to FieldValue.Images(listOf(original))), imageDraftId = initialDraft)
            store.discard(initialDraft); val start = enroll(db, repo); val r = start.applied
            val localDraft = Rules.newId(); val localHash = store.stage(localDraft, byteArrayOf(73, 74).inputStream())
            // The local card is edited while the remote branch deletes it
            // and adds another card with its own image.
            repo.updateCard(card, mapOf(field.id to FieldValue.Images(listOf(localHash))), imageDraftId = localDraft)
            store.discard(localDraft)
            val local = requireNotNull(journal.read())
            val remoteHash = orphanOriginal(store, byteArrayOf(75, 76)); val remoteCard = Rules.newId()
            val remoteContent = SyncContent.capture(r.content.collections.map { snap -> snap.copy(
                cards = listOf(CardEntity(remoteCard, id, 1000L)),
                values = listOf(snap.values.single().copy(cardId = remoteCard, textValue = remoteHash))) })
            val remote = SyncCommit.create(r.scope, listOf(r.id), remoteContent)
            val result = repo.applySyncChain(local.enrollment, observe(r, listOf(r, remote)))
            assertTrue(result.plan is SyncPlan.Conflict); assertEquals(local.applied, result.applied)
            val orphan = orphanOriginal(store, byteArrayOf(77, 78)); repo.recoverImages()
            assertNull(store.find(orphan)); assertTrue(store.requireOriginal(original).isFile)
            assertTrue(store.requireOriginal(localHash).isFile); assertTrue(store.requireOriginal(remoteHash).isFile)
            assertEquals(setOf(original, localHash, remoteHash), journal.retainedImagesForCollection())
            assertEquals(result, journal.read())
        } finally { dir.deleteRecursively() }
    } }

    @Test fun compactedCurrentHistoryKeepsHistoricalImagesAndExactChainReceipts() = runBlocking<Unit> { withDb { db ->
        val dir = File(context.cacheDir, "sync-compact-images-${Rules.newId()}")
        try {
            val store = ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }
            val repo = CollectionRepository(db, store); val journal = SyncJournal(db)
            val id = repo.createCollection("Notes and images", listOf(FieldDraft("Notes", FieldType.LONG_TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = requireNotNull(repo.snapshot(id)).fields
            val draft = Rules.newId(); val historical = store.stage(draft, byteArrayOf(91, 92, 93).inputStream())
            val card = repo.createCard(id, mapOf(fields.first { it.type == "LONG_TEXT" }.id to FieldValue.Text("Historical note\n".repeat(10000)),
                fields.first { it.type == "IMAGES" }.id to FieldValue.Images(listOf(historical))), imageDraftId = draft)
            store.discard(draft)
            val start = enroll(db, repo); val r = start.applied
            repo.deleteCard(card)
            val deleted = requireNotNull(journal.read()).applied
            val obs = observe(r, listOf(r, deleted))
            val joined = repo.applySyncChain(requireNotNull(journal.read()).enrollment, obs)
            val head = repo.initializeProfileState(); val pins = db.syncJournalDao().allPinnedImages()
            val compact = journal.compactRetainedStorage(joined.enrollment)
            assertTrue(compact.afterBytes < compact.beforeBytes / 10); assertTrue(compact.rewrittenContents > 0)
            assertEquals(joined, journal.read()); assertEquals(head, repo.initializeProfileState())
            assertEquals(pins, db.syncJournalDao().allPinnedImages()); assertEquals(setOf(historical), journal.retainedImagesForCollection())
            val orphan = orphanOriginal(store, byteArrayOf(94, 95, 96)); repo.recoverImages()
            assertNull(store.find(orphan)); assertTrue(store.requireOriginal(historical).isFile)
            repo.renameCollection(id, "After compaction")
            val edited = requireNotNull(journal.read())
            assertEquals(listOf(deleted.id), edited.applied.parents); assertEquals(joined.localChain?.manifest, edited.localChain?.manifest)
        } finally { dir.deleteRecursively() }
    } }

    @Test fun compactionKeepsDeferredLocalContentAndCannotAcknowledgeIt() = runBlocking<Unit> { withDb { db ->
        val repo = CollectionRepository(db); val journal = SyncJournal(db)
        val id = repo.createCollection("Notes", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
        val fields = requireNotNull(repo.snapshot(id)).fields
        repo.createCard(id, mapOf(fields.last().id to FieldValue.Text("Retained note\n".repeat(10000))))
        enroll(db, repo)
        db.withTransaction {
            val dao = db.collectionDao(); val before = requireNotNull(dao.profileState())
            val bounded = SyncJournal(db, localCommitLimit = 1)
            bounded.verifyDeferredBeforeEdit()
            dao.updateCollection(requireNotNull(dao.collection(id)).copy(name = "Deferred", nameKey = Rules.nameKey("Deferred")))
            val changed = before.changed()
            bounded.captureLocalChange(before, changed); dao.upsertProfileState(changed)
        }
        val before = requireNotNull(journal.read()); val head = repo.initializeProfileState(); assertNotNull(before.deferredLocal)
        val compact = journal.compactRetainedStorage(before.enrollment)
        assertTrue(compact.afterBytes < compact.beforeBytes / 10)
        assertEquals(before, journal.read()); assertEquals(head, repo.initializeProfileState()); assertNull(journal.retainedImagesForCollection())
        val materialized = journal.retryDeferredLocal(before.enrollment, requireNotNull(before.deferredLocal).marker.liveStateId)
        assertEquals(requireNotNull(before.deferredLocal).content, materialized.applied.content)
        assertNull(materialized.deferredLocal); assertTrue(materialized.applied.id in materialized.pendingIds)
    } }


    private suspend fun withManualStores(block: suspend (File, ImageBlobStore, ImageBlobStore) -> Unit) {
        val dir = File(context.cacheDir, "manual-sync-${Rules.newId()}")
        check(dir.mkdir())
        try {
            block(dir, ImageBlobStore(File(dir, "a-originals"), File(dir, "a-drafts")) { },
                ImageBlobStore(File(dir, "b-originals"), File(dir, "b-drafts")) { })
        } finally { dir.deleteRecursively() }
    }

    @Test fun manualSyncEnrollsTwoMatchingProfilesAndConvergesIndependentEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = seed(a); val series = seed(a, "Series")
            val backup = a.exportProfile(AppPreferences())
            b.replaceProfile(backup)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.NOT_ENROLLED, sa.run(false, dir))
            assertTrue(drive.records.isEmpty()); assertNull(SyncJournal(first).read())
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val beforeJoin = b.initializeProfileState()
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            assertEquals(beforeJoin, b.initializeProfileState())
            assertNotEquals(SyncJournal(first).read()!!.enrollment.replicaId, SyncJournal(second).read()!!.enrollment.replicaId)
            a.renameCollection(films, "Films A"); b.renameCollection(series, "Series B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals("Films A", a.snapshot(films)!!.collection.name)
            assertEquals("Films A", b.snapshot(films)!!.collection.name)
            assertEquals("Series B", a.snapshot(series)!!.collection.name)
            assertEquals("Series B", b.snapshot(series)!!.collection.name)
            val aa = SyncJournal(first).read()!!; val bb = SyncJournal(second).read()!!
            assertEquals(aa.applied, bb.applied); assertTrue(aa.pendingIds.isEmpty() && bb.pendingIds.isEmpty())
            assertEquals(4, drive.records.size)
        } } }
    }

    @Test fun manualSyncPreservesBothConflictingDeviceAlternatives() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a); b.replaceProfile(a.exportProfile(AppPreferences()))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Films A"); b.renameCollection(id, "Films B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            assertEquals("Films A", a.snapshot(id)!!.collection.name)
            assertEquals("Films B", b.snapshot(id)!!.collection.name)
            val aa = SyncJournal(first).read()!!; val bb = SyncJournal(second).read()!!
            assertTrue(aa.plan is SyncPlan.Conflicted && bb.plan is SyncPlan.Conflicted)
            assertEquals(aa.commits.toSet(), bb.commits.toSet())
            assertTrue(aa.pendingIds.isEmpty() && bb.pendingIds.isEmpty())
            assertEquals(3, drive.records.size)
        } } }
    }

    @Test fun manualJoinRejectsLocallyChangedCopyAndWrongAccount() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a); b.replaceProfile(a.exportProfile(AppPreferences()))
            b.renameCollection(id, "Unsynchronized independent changes")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val original = b.initializeProfileState(); val count = drive.records.size
            assertEquals(SyncManualResult.JOIN_MISMATCH, sb.run(true, dir))
            assertNull(SyncJournal(second).read()); assertEquals(original, b.initializeProfileState())
            assertEquals("Unsynchronized independent changes", b.snapshot(id)!!.collection.name)
            assertEquals(count, drive.records.size)
            val wrong = SyncManualSession(first, aStore, drive, "other-account", target.namespace) { "other-account" }
            assertEquals(SyncManualResult.WRONG_ACCOUNT, wrong.run(true, dir))
            assertEquals(count, drive.records.size)
        } } }
    }

    @Test fun manualFirstUploadCanResumeAfterLostResponseWithOfflineEdits() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store); val id = seed(repo)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val session = SyncManualSession(db, store, drive, target.accountId, target.namespace) { target.accountId }
            val root = SyncCommit.create(target.scope, emptyList(), SyncContent.capture(repo.exportProfile(AppPreferences()).collections))
            drive.failBeforeName = target.commitName(root.id)
            assertTrue(runCatching { session.run(true, dir) }.isFailure)
            assertTrue(drive.records.isEmpty())
            repo.renameCollection(id, "Offline edit after failed start")
            drive.failBeforeName = null; drive.failAfterName = target.commitName(root.id)
            assertTrue(runCatching { session.run(false, dir) }.isFailure)
            assertEquals(1, drive.records.size)
            assertEquals(2, SyncJournal(db).read()!!.pendingIds.size)
            drive.failAfterName = null
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            assertEquals(2, drive.records.size)
            assertEquals("Offline edit after failed start", repo.snapshot(id)!!.collection.name)
            assertTrue(SyncJournal(db).read()!!.pendingIds.isEmpty())
        } }
    }

    @Test fun manualSyncTransfersOriginalBytesAndKeepsHistoricalImageAfterCardDeletion() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared images", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields
            b.replaceProfile(a.exportProfile(AppPreferences()))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val bytes = byteArrayOf(91, 21, 35, 44, 55)
            val draft = Rules.newId(); val hash = aStore.stage(draft, bytes.inputStream())
            val card = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Shared original"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertTrue(bytes.contentEquals(bStore.requireOriginal(hash).readBytes()))
            assertEquals(setOf(hash), SyncJournal(second).read()!!.applied.content.imageHashes)
            b.deleteCard(card)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertTrue(a.snapshot(id)!!.cards.isEmpty() && b.snapshot(id)!!.cards.isEmpty())
            a.recoverImages(); b.recoverImages()
            assertTrue(bytes.contentEquals(aStore.requireOriginal(hash).readBytes()))
            assertTrue(bytes.contentEquals(bStore.requireOriginal(hash).readBytes()))
            assertEquals(1, drive.records.keys.count { it.name == target.imageName(hash) })
        } } }
    }

    @Test fun manualJoinRestoresEmptyDeviceDirectlyWithOriginalImagesAndMergesOfflineEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Shared images", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val series = seed(a, "Series")
            val fields = a.snapshot(films)!!.fields
            val bytes = byteArrayOf(91, 21, 35, 44, 55)
            val draft = Rules.newId(); val hash = aStore.stage(draft, bytes.inputStream())
            a.createCard(films, mapOf(fields.first().id to FieldValue.Text("Shared original"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val oldState = b.initializeProfileState()
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            assertNotEquals(target.scope.profileId, oldState.profileId)
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.NOT_ENROLLED, sb.run(false, dir))
            assertTrue(second.collectionDao().allCollections().isEmpty())
            val count = drive.records.size
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            assertEquals(count, drive.records.size)
            val restored = b.initializeProfileState()
            assertEquals(target.scope.profileId, restored.profileId)
            assertNotEquals(oldState.stateId, restored.stateId)
            assertNull(restored.coveredStateId); assertNull(restored.lastBackupId)
            assertTrue(bytes.contentEquals(bStore.requireOriginal(hash).readBytes()))
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
            a.renameCollection(films, "Films offline A"); b.renameCollection(series, "Series offline B")
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals("Films offline A", b.snapshot(films)!!.collection.name)
            assertEquals("Series offline B", a.snapshot(series)!!.collection.name)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualJoinRefusesDifferentNonemptyProfileAndCompetingCloudProfiles() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = seed(a); val different = seed(b, "Unrelated local content")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val bBefore = b.initializeProfileState()
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val count = drive.records.size
            assertEquals(SyncManualResult.JOIN_MISMATCH, sb.run(true, dir))
            assertNull(SyncJournal(second).read()); assertEquals(bBefore, b.initializeProfileState())
            assertEquals("Unrelated local content", b.snapshot(different)!!.collection.name)
            assertNull(b.snapshot(films)); assertEquals(count, drive.records.size)
            val unrelated = SyncCommit.create(manualSyncOrigin(bBefore.profileId), emptyList(), SyncContent.capture(b.exportProfile(AppPreferences()).collections))
            drive.commit(unrelated, listOf(unrelated))
            val before = SyncJournal(first).read()!!
            assertEquals(SyncManualResult.RECOVERY_REQUIRED, sa.run(false, dir))
            assertEquals(SyncManualResult.RECOVERY_REQUIRED, sb.run(true, dir))
            assertEquals(before.applied, SyncJournal(first).read()!!.applied)
            assertNull(SyncJournal(second).read()); assertEquals(bBefore, b.initializeProfileState())
            assertEquals(count + 1, drive.records.size)
        } } }
    }

    @Test fun manualJoinRefusesLocalEditDuringDownloadAndDoesNotInventEnrollment() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val count = drive.records.size
            var created: String? = null
            drive.beforeRead = {
                if (created == null) created = seed(b, "Created while downloading")
            }
            assertTrue(failure(runCatching { sb.run(true, dir) }) is SyncJournalStale)
            assertNull(SyncJournal(second).read()); assertNull(b.snapshot(id))
            assertEquals("Created while downloading", b.snapshot(requireNotNull(created))!!.collection.name)
            assertEquals(count, drive.records.size)
            drive.beforeRead = { }
            assertEquals(SyncManualResult.JOIN_MISMATCH, sb.run(true, dir))
        } } }
    }

    @Test fun manualJoinRejectsUnsupportedWireVersionWithoutReplacingLocalState() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            seed(a)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val entry = drive.records.entries.single(); val record = entry.key; val bytes = entry.value
            drive.records.clear()
            drive.records[record.copy(properties = record.properties + ("syncWire" to (SyncWireCommit.VERSION + 1).toString()))] = bytes
            val before = b.initializeProfileState()
            assertTrue(runCatching { sb.run(true, dir) }.isFailure)
            assertNull(SyncJournal(second).read()); assertEquals(before, b.initializeProfileState())
            assertTrue(second.collectionDao().allCollections().isEmpty()); assertEquals(1, drive.records.size)
        } } }
    }

    @Test fun manualDetachKeepsCurrentContentAndOriginalsWithoutDeletingRemoteHistory() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store); val journal = SyncJournal(db)
            val id = repo.createCollection("Shared images", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Image", FieldType.IMAGES)))
            val fields = repo.snapshot(id)!!.fields
            suspend fun card(label: String, bytes: ByteArray): Pair<String, String> {
                val draft = Rules.newId(); val hash = store.stage(draft, bytes.inputStream())
                val cardId = repo.createCard(id, mapOf(fields.first().id to FieldValue.Text(label),
                    fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
                store.discard(draft)
                return cardId to hash
            }
            val liveBytes = byteArrayOf(1, 4, 9); val live = card("Keep", liveBytes)
            val removed = card("Remove", byteArrayOf(2, 5, 10))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val session = SyncManualSession(db, store, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
            repo.deleteCard(removed.first)
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            val before = journal.read()!!
            assertEquals(setOf(live.second, removed.second), db.syncJournalDao().allPinnedImages().toSet())
            assertTrue(store.requireOriginal(removed.second).exists())
            val state = repo.initializeProfileState(); val snapshot = repo.snapshot(id)
            val remote = drive.records.keys.toSet()
            assertEquals(before.enrollment, journal.detachableEnrollment())
            // A missing live original must not be hidden by clearing its pin.
            val original = store.requireOriginal(live.second)
            val held = File(dir, "held-original")
            assertTrue(original.renameTo(held))
            try {
                assertTrue(runCatching { repo.detachSync(before.enrollment) }.isFailure)
                assertEquals(before, journal.read())
            } finally { assertTrue(held.renameTo(original)) }
            repo.detachSync(before.enrollment)
            assertNull(journal.binding()); assertNull(journal.read())
            assertEquals(0L, db.syncJournalDao().chunkCount()); assertEquals(0L, db.syncJournalDao().pinCount())
            assertEquals(state, repo.initializeProfileState()); assertEquals(snapshot, repo.snapshot(id))
            assertTrue(liveBytes.contentEquals(store.requireOriginal(live.second).readBytes()))
            assertTrue(runCatching { store.requireOriginal(removed.second) }.isFailure)
            assertEquals(remote, drive.records.keys.toSet())
            assertEquals(SyncManualResult.NOT_ENROLLED, session.run(false, dir))
            // An unchanged copy can explicitly rejoin without creating a root.
            assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
            assertNotEquals(before.enrollment.replicaId, journal.binding()!!.replicaId)
            assertEquals(state, repo.initializeProfileState()); assertEquals(remote, drive.records.keys.toSet())
        } }
    }

    @Test fun manualDetachRefusesPendingAndAcknowledgedConflictingAlternatives() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a); val journal = SyncJournal(first)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Offline A")
            val pending = journal.read()!!
            assertTrue(pending.pendingIds.isNotEmpty())
            assertTrue(runCatching { a.detachSync(pending.enrollment) }.exceptionOrNull() is SyncDetachBlocked)
            assertEquals(pending, journal.read())
            b.renameCollection(id, "Offline B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val conflict = journal.read()!!; val remote = drive.records.keys.toSet()
            assertTrue(conflict.pendingIds.isEmpty() && conflict.plan is SyncPlan.Conflicted)
            assertTrue(runCatching { a.detachSync(conflict.enrollment) }.exceptionOrNull() is SyncDetachBlocked)
            assertEquals(conflict, journal.read()); assertEquals("Offline A", a.snapshot(id)!!.collection.name)
            assertEquals(remote, drive.records.keys.toSet())
        } } }
    }

    @Test fun manualDetachRechecksVersionAndUnappliedReadFence() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store); val journal = SyncJournal(db); val id = seed(repo)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val session = SyncManualSession(db, store, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
            val old = journal.detachableEnrollment()
            repo.renameCollection(id, "New local")
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            assertTrue(runCatching { repo.detachSync(old) }.exceptionOrNull() is SyncJournalStale)
            val clean = journal.read()!!
            val remote = edit(clean.applied, id, "New remote")
            val file = drive.commit(remote, clean.commits + remote)
            drive.beforeRead = { readId -> check(readId != file.id) { "Interrupted observation" } }
            assertTrue(runCatching { session.run(false, dir) }.isFailure)
            val blocked = journal.read()!!
            assertEquals(clean.applied, blocked.applied)
            assertTrue(blocked.pendingIds.isEmpty())
            assertTrue(blocked.chainReadFence!!.required.size > clean.chainReadFence!!.required.size)
            assertTrue(runCatching { repo.detachSync(blocked.enrollment) }.exceptionOrNull() is SyncDetachBlocked)
            assertEquals(blocked, journal.read()); assertEquals("New local", repo.snapshot(id)!!.collection.name)
            drive.beforeRead = { }
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            repo.detachSync(journal.detachableEnrollment())
            assertNull(journal.read()); assertEquals("New remote", repo.snapshot(id)!!.collection.name)
        } }
    }

    @Test fun manualPausedReplicaKeepsBindingAndOfflineEditsAcrossDatabaseReopen() = runBlocking<Unit> {
        val name = "sync-paused-${Rules.newId()}.db"
        try { withManualStores { dir, store, _ ->
            val saved = withOpen(name) { db ->
                val repo = CollectionRepository(db, images = store); val id = seed(repo)
                val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
                val drive = ReadDrive(target)
                val session = SyncManualSession(db, store, drive, target.accountId, target.namespace) { target.accountId }
                assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
                val replica = SyncJournal(db).binding()!!.replicaId
                repo.renameCollection(id, "Edit while disconnected")
                Triple(id, replica, drive)
            }
            withOpen(name) { db ->
                val journal = SyncJournal(db); val before = journal.read()!!
                assertEquals(saved.second, journal.binding()!!.replicaId)
                assertTrue(before.pendingIds.isNotEmpty())
                val wrong = SyncManualSession(db, store, saved.third, "other-account", "debug") { "other-account" }
                assertEquals(SyncManualResult.WRONG_ACCOUNT, wrong.run(true, dir)); assertEquals(before, journal.read())
                val target = saved.third.target
                val session = SyncManualSession(db, store, saved.third, target.accountId, target.namespace) { target.accountId }
                assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
                val repo = CollectionRepository(db, images = store)
                assertEquals("Edit while disconnected", repo.snapshot(saved.first)!!.collection.name)
                assertEquals(saved.second, journal.detachableEnrollment().replicaId)
            }
        } } finally { context.deleteDatabase(name) }
    }

    @Test fun manualDetachRollsBackAllJournalDeletesOnSQLiteFailure() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store); val journal = SyncJournal(db); val id = seed(repo)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val session = SyncManualSession(db, store, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
            val before = journal.read()!!; val state = repo.initializeProfileState(); val snapshot = repo.snapshot(id)
            val sqlite = db.openHelper.writableDatabase
            sqlite.execSQL("CREATE TRIGGER detach_abort BEFORE DELETE ON sync_contents BEGIN SELECT RAISE(ABORT, 'forced detach failure'); END")
            try { assertTrue(runCatching { repo.detachSync(before.enrollment) }.isFailure) }
            finally { sqlite.execSQL("DROP TRIGGER detach_abort") }
            assertEquals(before, journal.read()); assertEquals(state, repo.initializeProfileState())
            assertEquals(snapshot, repo.snapshot(id)); assertEquals(1, drive.records.size)
            repo.detachSync(journal.detachableEnrollment()); assertNull(journal.read())
        } }
    }

    @Test fun manualSyncDefersIncomingContentUntilEveryEditorClosesAndMergesLocalDraft() = runBlocking<Unit> {
        withDb { aDb -> withDb { bDb -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(aDb, images = aStore); val b = CollectionRepository(bDb, images = bStore)
            val films = seed(a); val series = seed(a, "Series")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(aDb, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(bDb, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val before = b.initializeProfileState()
            val first = b.protectSyncEditor()
            // A different repository instance must use the same gate.
            val second = CollectionRepository(bDb).protectSyncEditor()
            try {
                val draft = b.readSyncEditor(series)
                assertNotEquals(SyncEditorRead.LOCAL, draft.stamp)
                // Unchanged content can still be observed/acknowledged.
                assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
                a.renameCollection(films, "Online films")
                assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
                assertEquals(SyncManualResult.EDITOR_OPEN, sb.run(false, dir))
                assertEquals(before, b.initializeProfileState())
                assertEquals("Films", b.snapshot(films)!!.collection.name)
                assertEquals(draft, b.readSyncEditor(series))
                val journal = SyncJournal(bDb).read()!!
                assertNotEquals(journal.localChain!!.observed.evidence, journal.localChain!!.applied!!.evidence)
                first.close(); first.close()
                assertEquals(SyncManualResult.EDITOR_OPEN, sb.run(false, dir))
                val original = draft.snapshot!!
                b.createCard(series, mapOf(original.fields.single().id to com.valenting.ratinglist.domain.FieldValue.Text("Offline draft")), expectedSnapshot = original)
                assertTrue(SyncJournal(bDb).read()!!.pendingIds.isNotEmpty())
            } finally { first.close(); second.close() }
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals("Online films", b.snapshot(films)!!.collection.name)
            assertEquals("Offline draft", b.snapshot(series)!!.values.single().textValue)
            assertEquals(SyncJournal(aDb).read()!!.applied.content, SyncJournal(bDb).read()!!.applied.content)
            assertTrue(SyncJournal(bDb).read()!!.pendingIds.isEmpty())
        } } }
    }

    @Test fun manualJoinWhileEditorOpenDoesNotAdoptRemoteProfileUntilClose() = runBlocking<Unit> {
        withDb { aDb -> withDb { bDb -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(aDb, images = aStore); val b = CollectionRepository(bDb, images = bStore)
            val id = seed(a)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(aDb, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(bDb, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val before = b.initializeProfileState()
            val lease = b.protectSyncEditor()
            try {
                assertEquals(SyncManualResult.EDITOR_OPEN, sb.run(true, dir))
                assertNull(SyncJournal(bDb).read())
                assertNull(b.snapshot(id))
                assertEquals(before, b.initializeProfileState())
            } finally { lease.close() }
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            assertEquals("Films", b.snapshot(id)!!.collection.name)
            assertEquals(a.initializeProfileState().profileId, b.initializeProfileState().profileId)
        } } }
    }

    @Test fun manualStaleEditorCannotSaveOrDeleteAfterRemoteCardChange() = runBlocking<Unit> {
        withDb { aDb -> withDb { bDb -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(aDb, images = aStore); val b = CollectionRepository(bDb, images = bStore)
            val id = seed(a); val field = a.snapshot(id)!!.fields.single().id
            val card = a.createCard(id, mapOf(field to com.valenting.ratinglist.domain.FieldValue.Text("Original")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(aDb, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(bDb, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val stale = b.readSyncEditor(id)
            a.updateCard(card, mapOf(field to com.valenting.ratinglist.domain.FieldValue.Text("Remote")))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertNotEquals(stale.stamp, b.readSyncEditor(id).stamp)
            val head = b.initializeProfileState(); val journal = SyncJournal(bDb).read()
            assertTrue(failure(runCatching { b.updateCard(card, mapOf(field to com.valenting.ratinglist.domain.FieldValue.Text("Stale draft")), expectedSnapshot = stale.snapshot) }) is SyncDraftChanged)
            assertTrue(failure(runCatching { b.deleteCard(card, expectedSnapshot = stale.snapshot) }) is SyncDraftChanged)
            assertTrue(failure(runCatching { b.createCard(id, mapOf(field to com.valenting.ratinglist.domain.FieldValue.Text("Stale new card")), expectedSnapshot = stale.snapshot) }) is SyncDraftChanged)
            assertEquals(head, b.initializeProfileState()); assertEquals(journal, SyncJournal(bDb).read())
            assertEquals("Remote", b.snapshot(id)!!.values.single().textValue)
            a.deleteCard(card)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertTrue(failure(runCatching { b.deleteCard(card, expectedSnapshot = stale.snapshot) }) is SyncDraftChanged)
            assertTrue(b.snapshot(id)!!.cards.isEmpty())
        } } }
    }

    @Test fun manualBrowseConfirmationRejectsNewerRemoteContentBeforeEveryMutation() = runBlocking<Unit> {
        withDb { aDb -> withDb { bDb -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(aDb, images = aStore); val b = CollectionRepository(bDb, images = bStore)
            val id = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Dates", FieldType.DATE)))
            val template = a.snapshot(id)!!
            val title = template.fields.single { it.isPrimary }.id
            val dateField = template.fields.single { it.type == FieldType.DATE.name }.id
            val date = com.valenting.ratinglist.domain.PartialDate(2030, 1, 1)
            val card = a.createCard(id, mapOf(title to FieldValue.Text("Original"), dateField to FieldValue.Dates(listOf(date))))
            val archived = seed(a, "Archived")
            a.setCollectionArchived(archived, true)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(aDb, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(bDb, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val old = b.readBrowse(setOf(id, archived))
            val archiveRead = b.readBrowseCollections()
            assertEquals(old.stamp, archiveRead.stamp)
            assertTrue(archiveRead.data.single { it.id == archived }.archived)
            val oldFilm = old.data.single { it.collection.id == id }
            val occurrence = com.valenting.ratinglist.domain.DateEntryMetadataCodec.decode(
                oldFilm.values.single { it.fieldId == dateField }.dateEntryMetadata!!).single()
            // Preference writes and a successful portable backup do not invalidate a confirmation.
            b.updateAdvancedSorting(id, title, true, "DEFAULT")
            assertEquals(old.stamp, b.readBrowse(setOf(id)).stamp)
            val backup = b.exportProfile(AppPreferences()).metadata!!
            assertTrue(b.recordSuccessfulBackup(backup).coversCurrent)
            assertEquals(old.stamp, b.readBrowseCollections().stamp)
            a.updateCard(card, mapOf(title to FieldValue.Text("Newer remote value")))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            val fresh = b.readBrowse(setOf(id, archived)); val currentState = b.initializeProfileState()
            val journal = SyncJournal(bDb).read()!!
            assertNotEquals(old.stamp, fresh.stamp)
            assertEquals("Newer remote value", fresh.data.single { it.collection.id == id }.values.single { it.fieldId == title }.textValue)
            assertEquals(fresh.stamp, b.readBrowseCollections().stamp)
            suspend fun reject(block: suspend () -> Unit) {
                assertTrue(failure(runCatching { block() }) is BrowseActionChanged)
                assertEquals(currentState, b.initializeProfileState())
                assertEquals(journal, SyncJournal(bDb).read())
                assertEquals(fresh, b.readBrowse(setOf(id, archived)))
            }
            reject { b.renameCollection(id, "Stale rename", expectedBrowseStamp = old.stamp) }
            reject { b.setCollectionArchived(id, true, expectedBrowseStamp = old.stamp) }
            reject { b.deleteCards(id, setOf(card), expectedBrowseStamp = old.stamp) }
            reject { b.deleteCard(card, expectedBrowseStamp = old.stamp) }
            reject { b.deleteCollection(id, expectedBrowseStamp = old.stamp) }
            reject { b.deleteArchivedCollection(archived, expectedBrowseStamp = archiveRead.stamp) }
            reject { b.restoreArchivedCollection(archived, expectedBrowseStamp = archiveRead.stamp) }
            reject { b.updateDateReminder(card, dateField, date, occurrence, null, expectedBrowseStamp = old.stamp) }
            reject { b.createCollection("New from stale draft", listOf(FieldDraft("Name", FieldType.TEXT, isPrimary = true)),
                expectedBrowseStamp = old.stamp) }
            // A genuinely renewed confirmation is still an ordinary synchronized deletion.
            b.deleteCards(id, setOf(card), expectedBrowseStamp = fresh.stamp)
            assertTrue(b.snapshot(id)!!.cards.isEmpty())
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertTrue(a.snapshot(id)!!.cards.isEmpty())
            assertTrue(a.snapshot(archived)!!.collection.archived)
            val latest = b.readBrowseCollections()
            b.restoreArchivedCollection(archived, expectedBrowseStamp = latest.stamp)
            assertFalse(b.snapshot(archived)!!.collection.archived)
        } } }
    }

    @Test fun manualScheduledSessionNeverEnrollsAndReportsOnlyVerifiedLocalState() = runBlocking<Unit> {
        withDb { aDb -> withDb { bDb -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(aDb, images = aStore); val b = CollectionRepository(bDb, images = bStore)
            val id = seed(a); val original = a.initializeProfileState()
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(original.profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(aDb, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(bDb, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualReport(SyncManualResult.NOT_ENROLLED), sa.runReported(false, dir))
            assertTrue(drive.records.isEmpty()); assertNull(SyncJournal(aDb).read())
            assertEquals(original, a.initializeProfileState())
            val first = sa.runReported(true, dir)
            assertEquals(SyncManualReport(SyncManualResult.CURRENT, a.initializeProfileState().stateId), first)
            val records = drive.records.size
            val empty = b.initializeProfileState()
            assertEquals(SyncManualReport(SyncManualResult.NOT_ENROLLED), sb.runReported(false, dir))
            assertEquals(empty, b.initializeProfileState()); assertNull(SyncJournal(bDb).read())
            assertEquals(records, drive.records.size)
            assertEquals(SyncManualResult.CURRENT, sb.runReported(true, dir).result)
            val oldB = b.initializeProfileState()
            a.renameCollection(id, "Offline edit")
            assertNotEquals(first.verifiedStateId, a.initializeProfileState().stateId)
            assertEquals(SyncManualReport(SyncManualResult.CURRENT, oldB.stateId), sb.runReported(false, dir))
            assertEquals("Films", b.snapshot(id)!!.collection.name)
            val updated = sa.runReported(false, dir)
            assertEquals(SyncManualReport(SyncManualResult.CURRENT, a.initializeProfileState().stateId), updated)
            val lease = b.protectSyncEditor()
            try {
                assertEquals(SyncManualReport(SyncManualResult.EDITOR_OPEN), sb.runReported(false, dir))
                assertEquals(oldB, b.initializeProfileState())
            } finally { lease.close() }
            val applied = sb.runReported(false, dir)
            assertEquals(SyncManualReport(SyncManualResult.CURRENT, b.initializeProfileState().stateId), applied)
            assertNotEquals(oldB.stateId, applied.verifiedStateId)
            assertEquals("Offline edit", b.snapshot(id)!!.collection.name)
            val published = drive.records.size
            assertEquals(updated, sa.runReported(false, dir)); assertEquals(applied, sb.runReported(false, dir))
            assertEquals(published, drive.records.size)
            assertEquals(SyncJournal(aDb).read()!!.applied.content, SyncJournal(bDb).read()!!.applied.content)
        } } }
    }

    @Test fun manualConfirmedIndependentReplacementAdoptsOnlyVerifiedDriveContent() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            suspend fun imageCard(repo: CollectionRepository, store: ImageBlobStore, name: String, bytes: ByteArray): Pair<String, String> {
                val id = repo.createCollection(name, listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
                val fields = repo.snapshot(id)!!.fields
                val draft = Rules.newId(); val hash = store.stage(draft, bytes.inputStream())
                try { repo.createCard(id, mapOf(fields.first().id to FieldValue.Text(name), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft) }
                finally { store.discard(draft) }
                return id to hash
            }
            val original = byteArrayOf(91, 23, 45, 67, 89)
            val (sharedId, sharedHash) = imageCard(a, aStore, "Shared", original)
            val (localId, localHash) = imageCard(b, bStore, "Independent", byteArrayOf(12, 34, 56, 78))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val before = b.initializeProfileState(); val count = drive.records.size
            var discovered: String? = null
            drive.beforeRead = { assertEquals(target.scope.profileId, discovered) }
            val report = sb.runReported(true, dir, expectedSharedProfileId = target.scope.profileId,
                onSharedProfileDiscovered = { discovered = it })
            drive.beforeRead = { }
            assertEquals(target.scope.profileId, discovered)
            assertEquals(SyncManualResult.JOIN_MISMATCH, report.result)
            val offer = requireNotNull(report.joinOffer)
            assertEquals(before.head, offer.localHead); assertEquals(target, offer.target)
            assertEquals(SyncJournal(first).read()!!.applied.id, offer.remoteCommitId)
            assertEquals(before, b.initializeProfileState()); assertNull(SyncJournal(second).read())
            assertNotNull(b.snapshot(localId)); assertNull(b.snapshot(sharedId)); assertEquals(count, drive.records.size)
            assertTrue(bStore.requireOriginal(localHash).isFile)
            assertEquals(SyncManualResult.CURRENT, sb.runReported(true, dir, target.scope.profileId, offer).result)
            assertEquals(count, drive.records.size)
            assertNull(b.snapshot(localId)); assertNotNull(b.snapshot(sharedId))
            assertTrue(original.contentEquals(bStore.requireOriginal(sharedHash).readBytes()))
            assertTrue(runCatching { bStore.requireOriginal(localHash) }.isFailure)
            assertEquals(target.scope.profileId, b.initializeProfileState().profileId)
            assertNull(b.initializeProfileState().lastBackupId)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
            assertTrue(failure(runCatching { sb.runReported(true, dir, replacement = offer) }) is SyncJournalStale)
            b.renameCollection(sharedId, "Shared after join")
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals("Shared after join", a.snapshot(sharedId)!!.collection.name)
        } } }
    }

    @Test fun manualConfirmedReplacementRejectsLocalEditsBeforeAndDuringDownloadAndOpenEditor() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val remoteId = seed(a); val localId = seed(b, "Independent")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val count = drive.records.size
            suspend fun offer() = requireNotNull(sb.runReported(true, dir).joinOffer)
            val stale = offer()
            b.renameCollection(localId, "Edited after confirmation shown")
            val afterEdit = b.initializeProfileState()
            assertTrue(failure(runCatching { sb.runReported(true, dir, replacement = stale) }) is SyncJournalStale)
            assertEquals(afterEdit, b.initializeProfileState()); assertNull(SyncJournal(second).read())
            val next = offer(); var changed = false
            drive.beforeRead = { if (!changed) { changed = true; b.renameCollection(localId, "Edited during download") } }
            assertTrue(failure(runCatching { sb.runReported(true, dir, replacement = next) }) is SyncJournalStale)
            drive.beforeRead = { }
            assertEquals("Edited during download", b.snapshot(localId)!!.collection.name)
            val before = b.initializeProfileState(); val fresh = offer()
            val gate = b.protectSyncEditor()
            try {
                assertEquals(SyncManualResult.EDITOR_OPEN, sb.runReported(true, dir, replacement = fresh).result)
                assertEquals(before, b.initializeProfileState()); assertNull(SyncJournal(second).read())
            } finally { gate.close() }
            assertEquals(count, drive.records.size); assertNull(b.snapshot(remoteId))
            assertEquals(SyncManualResult.CURRENT, sb.runReported(true, dir, replacement = offer()).result)
            assertNull(b.snapshot(localId)); assertNotNull(b.snapshot(remoteId)); assertEquals(count, drive.records.size)
        } } }
    }

    @Test fun manualConfirmedReplacementRejectsChangedOrMissingRemoteProfileAndNeverCreatesNewRoot() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val sharedId = seed(a); val localId = seed(b, "Independent")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val before = b.initializeProfileState(); val old = requireNotNull(sb.runReported(true, dir).joinOffer)
            a.renameCollection(sharedId, "New remote content")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertTrue(failure(runCatching { sb.runReported(true, dir, replacement = old) }) is SyncJournalStale)
            val fresh = requireNotNull(sb.runReported(true, dir).joinOffer)
            assertNotEquals(old.remoteCommitId, fresh.remoteCommitId)
            val records = drive.records.toMap(); drive.records.clear()
            assertTrue(failure(runCatching { sb.runReported(true, dir, replacement = fresh) }) is SyncJournalStale)
            assertEquals(SyncManualResult.RECOVERY_REQUIRED, sb.runReported(true, dir, expectedSharedProfileId = target.scope.profileId).result)
            assertTrue(drive.records.isEmpty()); assertEquals(before, b.initializeProfileState())
            assertNull(SyncJournal(second).read()); assertNotNull(b.snapshot(localId)); assertNull(b.snapshot(sharedId))
            drive.records.putAll(records)
            assertEquals(SyncManualResult.CURRENT, sb.runReported(true, dir, target.scope.profileId, fresh).result)
            assertEquals("New remote content", b.snapshot(sharedId)!!.collection.name)
            assertEquals(records, drive.records)
        } } }
    }

    @Test fun manualReplacementOfferCannotAuthorizeAnotherAccountVariantOrAutomaticWorker() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            seed(a); val localId = seed(b, "Independent")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            val before = b.initializeProfileState(); val count = drive.records.size
            val offer = requireNotNull(sb.runReported(true, dir).joinOffer)
            val wrongAccount = SyncManualSession(second, bStore, drive, "other-account", "debug") { "other-account" }
            val wrongVariant = SyncManualSession(second, bStore, drive, target.accountId, "release") { target.accountId }
            assertTrue(failure(runCatching { wrongAccount.runReported(true, dir, replacement = offer) }) is SyncJournalStale)
            assertTrue(failure(runCatching { wrongVariant.runReported(true, dir, replacement = offer) }) is SyncJournalStale)
            assertTrue(failure(runCatching { sb.runReported(false, dir, replacement = offer) }) is SyncJournalStale)
            assertEquals(SyncManualResult.NOT_ENROLLED, sb.run(false, dir))
            assertEquals(before, b.initializeProfileState()); assertNull(SyncJournal(second).read())
            assertNotNull(b.snapshot(localId)); assertEquals(count, drive.records.size)
        } } }
    }

    @Test fun manualReviewedChoiceResolutionRetainsBothIndependentEditsAndRetriesPublication() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("B", "A", "S")), FieldDraft("Notes", FieldType.LONG_TEXT)))
            val initial = a.snapshot(films)!!
            val title = initial.fields.single { it.name == "Title" }.id
            val rating = initial.fields.single { it.name == "Rating" }.id
            val notes = initial.fields.single { it.name == "Notes" }.id
            val options = initial.choiceOptions.associate { it.label to it.id }
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), rating to FieldValue.Choice(options.getValue("B"))))
            val series = seed(a, "Series")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.updateCard(card, mapOf(rating to FieldValue.Choice(options.getValue("A")), notes to FieldValue.Text("Independent A notes")))
            b.updateCard(card, mapOf(rating to FieldValue.Choice(options.getValue("S"))))
            b.renameCollection(series, "Independent B series")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val journal = SyncJournal(first)
            val review = journal.read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(rating, item.conflict.fieldId)
            val selected = item.alternatives.single { it.display.raw == options.getValue("S") }
            val request = SyncResolutionRequest(review, mapOf(item.conflict to selected.inputIndex))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            assertEquals(review, journal.read()!!.reviewResolution())
            val before = a.initializeProfileState()
            val count = drive.records.size
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(request, dir).result)
            val pending = journal.read()!!
            assertEquals(SyncCommitKind.RESOLUTION, pending.applied.kind)
            assertEquals(review.conflictId, pending.applied.resolutionOf)
            assertEquals(setOf(pending.applied.id), pending.pendingIds)
            assertEquals(count, drive.records.size)
            assertEquals(before.coveredStateId, a.initializeProfileState().coveredStateId)
            val result = a.snapshot(films)!!
            assertEquals(options.getValue("S"), result.values.single { it.fieldId == rating }.choiceOptionId)
            assertEquals("Independent A notes", result.values.single { it.fieldId == notes }.textValue)
            assertEquals("Independent B series", a.snapshot(series)!!.collection.name)
            assertTrue(failure(runCatching { sa.resolveReviewed(request, dir) }) is SyncJournalStale)
            drive.failBeforeName = target.commitName(pending.applied.id)
            assertTrue(runCatching { sa.run(false, dir) }.isFailure)
            assertEquals(pending.applied, journal.read()!!.applied)
            assertEquals(pending.pendingIds, journal.read()!!.pendingIds)
            drive.failBeforeName = null; drive.failAfterName = target.commitName(pending.applied.id)
            assertTrue(runCatching { sa.run(false, dir) }.isFailure)
            drive.failAfterName = null
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(journal.read()!!.applied, SyncJournal(second).read()!!.applied)
            assertEquals(SyncContent.capture(a.exportProfile(AppPreferences()).collections), SyncContent.capture(b.exportProfile(AppPreferences()).collections))
            assertEquals(count + 1, drive.records.size)
        } } }
    }

    @Test fun manualReviewedResolutionRejectsWrongReplicaInvalidChoiceAndOpenEditor() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Films A"); b.renameCollection(id, "Films B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val journal = SyncJournal(first)
            val review = journal.read()!!.reviewResolution()!!
            val item = review.items.single()
            val request = SyncResolutionRequest(review, mapOf(item.conflict to item.alternatives.single { it.display.raw == "Films A" }.inputIndex))
            val before = a.initializeProfileState()
            val count = drive.records.size
            assertTrue(failure(runCatching { sb.resolveReviewed(request, dir) }) is SyncJournalStale)
            assertTrue(failure(runCatching { sa.resolveReviewed(request.copy(selections = emptyMap()), dir) }) is SyncResolutionInvalid)
            assertTrue(failure(runCatching { sa.resolveReviewed(request.copy(selections = mapOf(item.conflict to -1)), dir) }) is SyncResolutionInvalid)
            val editor = SyncEditorGate.forDatabase(first).enter()
            try { assertTrue(failure(runCatching { sa.resolveReviewed(request, dir) }) is SyncEditorOpen) }
            finally { editor.close() }
            assertEquals(before, a.initializeProfileState())
            assertEquals(review, journal.read()!!.reviewResolution())
            assertEquals(count, drive.records.size)
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(request, dir).result)
            // Same content as current local replica: causal resolution still
            // exists and must be published even without a new portable head.
            assertEquals(before, a.initializeProfileState())
            assertEquals(SyncCommitKind.RESOLUTION, journal.read()!!.applied.kind)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals("Films A", b.snapshot(id)!!.collection.name)
        } } }
    }

    @Test fun manualReviewedResolutionRefusesRemoteChangeAfterReviewAndAllowsFreshReview() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Films A"); b.renameCollection(id, "Films B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val journal = SyncJournal(first)
            fun request(review: SyncResolutionReview, name: String): SyncResolutionRequest {
                val item = review.items.single()
                return SyncResolutionRequest(review, mapOf(item.conflict to item.alternatives.single { it.display.raw == name }.inputIndex))
            }
            val old = request(journal.read()!!.reviewResolution()!!, "Films B")
            b.renameCollection(id, "Films C")
            assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            val before = a.initializeProfileState()
            val count = drive.records.size
            assertTrue(failure(runCatching { sa.resolveReviewed(old, dir) }) is SyncJournalStale)
            assertEquals(before, a.initializeProfileState())
            assertEquals(count, drive.records.size)
            val fresh = journal.read()!!.reviewResolution()!!
            assertNotEquals(old.review.conflictId, fresh.conflictId)
            assertEquals(setOf("Films A", "Films C"), fresh.items.single().alternatives.map { it.display.raw }.toSet())
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(request(fresh, "Films C"), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals("Films C", a.snapshot(id)!!.collection.name)
        } } }
    }

    @Test fun manualReviewedResolutionRejectsInvalidCombinedChoicesWithoutChangingRowsOrHistory() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
            val fields = a.snapshot(id)!!.fields.associate { it.name to it.id }
            val title = fields.getValue("Title"); val notes = fields.getValue("Notes")
            val card = a.createCard(id, mapOf(title to FieldValue.Text("Original title"), notes to FieldValue.Text("Original notes")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.updateCard(card, mapOf(title to null, notes to FieldValue.Text("New notes")))
            b.updateCard(card, mapOf(title to FieldValue.Text("New title"), notes to null))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val journal = SyncJournal(first)
            val before = journal.read()!!
            val review = before.reviewResolution()!!
            val state = a.initializeProfileState()
            val rows = a.snapshot(id)
            val request = SyncResolutionRequest(review, review.items.associate { item -> item.conflict to item.alternatives.single { it.display.raw == null }.inputIndex })
            assertTrue(failure(runCatching { sa.resolveReviewed(request, dir) }) is SyncResolutionInvalid)
            val after = journal.read()!!
            assertEquals(before.commits, after.commits)
            assertEquals(before.applied, after.applied)
            assertEquals(before.pendingIds, after.pendingIds)
            assertEquals(state, a.initializeProfileState())
            assertEquals(rows, a.snapshot(id))
            val valid = request.copy(selections = review.items.associate { item -> item.conflict to item.alternatives.single { it.display.raw != null }.inputIndex })
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(valid, dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(2, a.snapshot(id)!!.values.size)
        } } }
    }


    @Test fun manualReviewedDateResolutionPreservesOccurrenceIdsAndLocalActivationRules() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val aDevice = Rules.newId(); val bDevice = Rules.newId()
            val a = CollectionRepository(first, images = aStore, reminderDeviceId = aDevice)
            val b = CollectionRepository(second, images = bStore, reminderDeviceId = bDevice)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Dates", FieldType.DATE)))
            val fields = a.snapshot(films)!!.fields
            val title = fields.single { it.isPrimary }.id; val dateField = fields.single { it.type == FieldType.DATE.name }.id
            val date = PartialDate.decode("@1/12/25")
            val entries = listOf(DateEntryMetadata(), DateEntryMetadata())
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), dateField to FieldValue.Dates(listOf(date, date), entries)))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val ra = DateReminder(PartialDate.decode("@1/12/25/9/0/0"), true, 60, true, null)
            val rb = ra.copy(offsetSeconds = 3600)
            a.updateCard(card, mapOf(dateField to FieldValue.Dates(listOf(PartialDate.decode("@1/12/26"), date), entries)))
            a.updateDateReminder(card, dateField, date, entries.last(), ra)
            b.updateDateReminder(card, dateField, date, entries.last(), rb)
            fun metadata(row: CollectionSnapshot) = DateEntryMetadataCodec.decode(row.values.single { it.fieldId == dateField }.dateEntryMetadata!!)
            assertTrue(metadata(a.snapshot(films)!!).last().activation!!.startsWith("$aDevice/"))
            val bActivation = metadata(b.snapshot(films)!!).last().activation!!
            assertTrue(bActivation.startsWith("$bDevice/"))
            b.renameCollection(films, "Renamed films")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(first).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(entries.last().id, item.conflict.dateEntryId); assertEquals(2, item.originalEntryPosition)
            val chosen = item.alternatives.single { it.display.dateEntries.single().reminder == rb }
            val request = SyncResolutionRequest(review, mapOf(item.conflict to chosen.inputIndex))
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(request, dir).result)
            assertEquals(SyncCommitKind.RESOLUTION, SyncJournal(first).read()!!.applied.kind)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a, b)) {
                val result = repo.snapshot(films)!!
                assertEquals("Renamed films", result.collection.name)
                val row = result.values.single { it.fieldId == dateField }
                assertEquals("@1/12/26,@1/12/25", row.textValue)
                val saved = DateEntryMetadataCodec.decode(row.dateEntryMetadata!!)
                assertEquals(listOf(entries.first(), entries.last().copy(reminder = rb)), saved.map { it.copy(activation = null) })
                assertEquals(if (repo === a) null else bActivation, saved.last().activation)
            }
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedImageResolutionUsesPinnedOriginalsAndKeepsOrderedReferences() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Images", FieldType.IMAGES), FieldDraft("Notes", FieldType.LONG_TEXT)))
            val fields = a.snapshot(films)!!.fields
            val title = fields.single { it.isPrimary }.id; val images = fields.single { it.type == FieldType.IMAGES.name }.id
            val notes = fields.single { it.type == FieldType.LONG_TEXT.name }.id
            val originals = listOf(byteArrayOf(91, 21, 35, 44), byteArrayOf(21, 50, 62, 70), byteArrayOf(4, 17, 61, 93), byteArrayOf(9, 15, 23, 33))
            val initialDraft = Rules.newId()
            val initialHashes = originals.take(2).map { aStore.stage(initialDraft, it.inputStream()) }
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), images to FieldValue.Images(initialHashes)), imageDraftId = initialDraft)
            aStore.discard(initialDraft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val ad = Rules.newId(); val bd = Rules.newId()
            val ah = aStore.stage(ad, originals[2].inputStream()); val bh = bStore.stage(bd, originals[3].inputStream())
            val left = listOf(initialHashes[1], ah); val right = listOf(bh, initialHashes[0])
            a.updateCard(card, mapOf(images to FieldValue.Images(left), notes to FieldValue.Text("Independent notes")), imageDraftId = ad)
            b.updateCard(card, mapOf(images to FieldValue.Images(right)), imageDraftId = bd)
            aStore.discard(ad); bStore.discard(bd)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(first).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(initialHashes, item.before.imageHashes)
            val hashes = initialHashes + listOf(ah, bh)
            assertEquals(hashes.toSet(), review.imageHashes)
            a.recoverImages(); b.recoverImages()
            for (store in listOf(aStore, bStore)) for ((index, hash) in hashes.withIndex()) {
                assertTrue(originals[index].contentEquals(store.requireOriginal(hash).readBytes()))
            }
            val chosen = item.alternatives.single { it.display.imageHashes == right }
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to chosen.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a, b)) {
                val result = repo.snapshot(films)!!
                assertEquals(right, ImageValues.decode(result.values.single { it.fieldId == images }.textValue!!))
                assertEquals("Independent notes", result.values.single { it.fieldId == notes }.textValue)
            }
            assertEquals(right.toSet(), SyncJournal(second).read()!!.applied.content.imageHashes)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
            for (store in listOf(aStore, bStore)) assertTrue(originals[3].contentEquals(store.requireOriginal(bh).readBytes()))
        } } }
    }

    @Test fun manualReviewedCardDeletionConflictRetainsEditedCardAndOriginalImages() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Images", FieldType.IMAGES)))
            val fields = a.snapshot(films)!!.fields
            val title = fields.single { it.isPrimary }.id; val images = fields.single { it.type == FieldType.IMAGES.name }.id
            val original = byteArrayOf(21, 14, 53, 89); val replacement = byteArrayOf(45, 98, 12, 39)
            val draft = Rules.newId(); val firstHash = aStore.stage(draft, original.inputStream())
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), images to FieldValue.Images(listOf(firstHash))), imageDraftId = draft)
            aStore.discard(draft)
            val other = a.createCard(films, mapOf(title to FieldValue.Text("Other film")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val bd = Rules.newId(); val secondHash = bStore.stage(bd, replacement.inputStream())
            a.deleteCard(card); a.updateCard(other, mapOf(title to FieldValue.Text("Independent edit")))
            b.updateCard(card, mapOf(title to FieldValue.Text("Edited film"), images to FieldValue.Images(listOf(secondHash))), imageDraftId = bd)
            bStore.discard(bd)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(first).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.CARD, item.conflict.target); assertEquals(setOf(firstHash, secondHash), review.imageHashes)
            a.recoverImages(); b.recoverImages()
            for (store in listOf(aStore, bStore)) {
                assertTrue(original.contentEquals(store.requireOriginal(firstHash).readBytes()))
                assertTrue(replacement.contentEquals(store.requireOriginal(secondHash).readBytes()))
            }
            val keep = item.alternatives.single { it.display.structure != null }
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to keep.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a, b)) {
                val result = repo.snapshot(films)!!
                assertEquals(setOf(card, other), result.cards.map { it.id }.toSet())
                assertEquals("Edited film", result.values.single { it.cardId == card && it.fieldId == title }.textValue)
                assertEquals("Independent edit", result.values.single { it.cardId == other && it.fieldId == title }.textValue)
                assertEquals(secondHash, result.values.single { it.cardId == card && it.fieldId == images }.textValue)
            }
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedCollectionDeletionPropagatesWithoutDroppingIndependentCollectionEdit() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = seed(a); val series = seed(a, "Series")
            val title = a.snapshot(films)!!.fields.single { it.isPrimary }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.deleteCollection(films); b.updateCard(card, mapOf(title to FieldValue.Text("Edited film")))
            b.renameCollection(series, "Edited series")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(second).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.COLLECTION, item.conflict.target)
            val retained = item.alternatives.single { it.display.structure != null }
            assertTrue(retained.display.structure!!.snapshot.values.any { it.textValue == "Edited film" })
            val remove = item.alternatives.single { it.display.structure == null }
            assertEquals(SyncManualResult.PENDING, sb.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to remove.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            for (repo in listOf(a, b)) {
                assertNull(repo.snapshot(films)); assertEquals("Edited series", repo.snapshot(series)!!.collection.name)
            }
            assertEquals(SyncCommitKind.RESOLUTION, SyncJournal(first).read()!!.applied.kind)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedFieldDeletionRetainsEditedValuesAndIndependentNewCard() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Notes", FieldType.LONG_TEXT)), secondaryFieldIndex = 1)
            val fields = a.snapshot(films)!!.fields
            val title = fields.single { it.isPrimary }.id; val notes = fields.single { it.type == FieldType.LONG_TEXT.name }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), notes to FieldValue.Text("Original notes")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val snapshot = a.snapshot(films)!!
            val rules = snapshot.templateEditRules()
            val draft = rules.initial(snapshot.collection.name, snapshot.collection.secondaryFieldId)
            a.updateTemplate(snapshot, rules.remove(draft, notes, com.valenting.ratinglist.domain.FieldRemoval.DELETE))
            a.updateCard(card, mapOf(title to FieldValue.Text("Independent title")))
            b.updateCard(card, mapOf(notes to FieldValue.Text("Edited notes")))
            val added = b.createCard(films, mapOf(title to FieldValue.Text("New film"), notes to FieldValue.Text("New notes")))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(first).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.FIELD, item.conflict.target)
            val keep = item.alternatives.single { it.display.structure != null }
            assertEquals(notes, keep.display.structure!!.dependencyFieldId)
            assertEquals(setOf(card, added), keep.display.structure!!.snapshot.cards.map { it.id }.toSet())
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to keep.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a, b)) {
                val result = repo.snapshot(films)!!
                assertEquals(notes, result.collection.secondaryFieldId)
                assertEquals(setOf(card, added), result.cards.map { it.id }.toSet())
                assertEquals("Independent title", result.values.single { it.cardId == card && it.fieldId == title }.textValue)
                assertEquals("Edited notes", result.values.single { it.cardId == card && it.fieldId == notes }.textValue)
                assertEquals("New notes", result.values.single { it.cardId == added && it.fieldId == notes }.textValue)
            }
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedChoiceOptionDeletionRetainsPreviousSelectionAndIndependentEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("A", "B", "C"))))
            val before = a.snapshot(films)!!
            val title = before.fields.single { it.isPrimary }.id; val rating = before.fields.single { it.type == FieldType.CHOICE.name }.id
            val removed = before.choiceOptions.single { it.label == "A" }.id
            val previous = before.choiceOptions.single { it.label == "B" }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), rating to FieldValue.Choice(previous)))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val snapshot = a.snapshot(films)!!
            val rules = snapshot.templateEditRules()
            val draft = rules.initial(snapshot.collection.name, snapshot.collection.secondaryFieldId)
            val field = draft.fields.single { it.id == rating }
            val scale = requireNotNull(field.choiceEdit)
            a.updateTemplate(snapshot, draft.replace(field.copy(choiceEdit = scale.remove(removed, null, scale.options.map { it.id }.toSet()))))
            a.updateCard(card, mapOf(title to FieldValue.Text("Independent title")))
            b.updateCard(card, mapOf(rating to FieldValue.Choice(removed)))
            b.renameCollection(films, "Renamed films")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(second).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.OPTION, item.conflict.target)
            assertEquals(removed, item.before.structure!!.dependencyOptionId)
            val delete = item.alternatives.single { it.display.structure == null }
            assertEquals(SyncManualResult.PENDING, sb.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to delete.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            for (repo in listOf(a, b)) {
                val result = repo.snapshot(films)!!
                assertEquals("Renamed films", result.collection.name)
                assertFalse(result.choiceOptions.any { it.id == removed })
                assertEquals(previous, result.values.single { it.cardId == card && it.fieldId == rating }.choiceOptionId)
                assertEquals("Independent title", result.values.single { it.cardId == card && it.fieldId == title }.textValue)
            }
            assertEquals(SyncCommitKind.RESOLUTION, SyncJournal(first).read()!!.applied.kind)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedPrimaryLayoutConvergesWithBothIndependentCardEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Notes", FieldType.LONG_TEXT), FieldDraft("Director", FieldType.TEXT)), secondaryFieldIndex = 1)
            val before = a.snapshot(films)!!
            val title = before.fields.single { it.isPrimary }.id
            val notes = before.fields.single { it.name == "Notes" }.id
            val director = before.fields.single { it.name == "Director" }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), notes to FieldValue.Text("Notes"), director to FieldValue.Text("Director")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val left = a.snapshot(films)!!; val right = b.snapshot(films)!!
            a.updateTemplate(left, left.templateEditRules().initial(left.collection.name, left.collection.secondaryFieldId).selectPrimary(notes))
            b.updateTemplate(right, right.templateEditRules().initial(right.collection.name, right.collection.secondaryFieldId).selectPrimary(director))
            a.updateCard(card, mapOf(title to FieldValue.Text("Independent title")))
            b.updateCard(card, mapOf(notes to FieldValue.Text("Independent notes")))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(first).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.TEMPLATE, item.conflict.target)
            val choose = item.alternatives.single { it.display.templateLayout!!.fields.first().id == director }
            assertEquals(notes, choose.display.templateLayout!!.secondaryId)
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to choose.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a,b)) {
                val result = repo.snapshot(films)!!
                assertEquals(director, result.fields.single { it.isPrimary }.id)
                assertEquals(notes, result.collection.secondaryFieldId)
                assertEquals(listOf(director,title,notes), result.fields.sortedBy { it.position }.map { it.id })
                assertEquals("Independent title", result.values.single { it.fieldId == title }.textValue)
                assertEquals("Independent notes", result.values.single { it.fieldId == notes }.textValue)
                assertEquals("Director", result.values.single { it.fieldId == director }.textValue)
            }
            assertEquals(SyncCommitKind.RESOLUTION, SyncJournal(first).read()!!.applied.kind)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedCollectionOrderConvergesWithArchivedSlotsAndIndependentChanges() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = seed(a, "Films"); val archived = seed(a, "Archive"); val series = seed(a, "Series"); val anime = seed(a, "Anime")
            a.setCollectionArchived(archived, true)
            val archivedSlot = a.snapshot(archived)!!.collection.creationOrder
            val title = a.snapshot(films)!!.fields.single { it.isPrimary }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film")))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val before = listOf(films, series, anime)
            a.reorderCollections(before, listOf(series, films, anime))
            b.reorderCollections(before, listOf(films, anime, series))
            a.renameCollection(series, "Renamed series")
            b.updateCard(card, mapOf(title to FieldValue.Text("Edited film")))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(first).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.ORDER, item.conflict.target)
            val choose = item.alternatives.single { it.display.orderedLabels == listOf("Films", "Anime", "Renamed series") }
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to choose.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a,b)) {
                val result = before.map { repo.snapshot(it)!!.collection }.sortedBy { it.creationOrder }
                assertEquals(listOf(films, anime, series), result.map { it.id })
                assertEquals("Renamed series", result.last().name)
                assertEquals(archivedSlot, repo.snapshot(archived)!!.collection.creationOrder)
                assertTrue(repo.snapshot(archived)!!.collection.archived)
                assertEquals("Edited film", repo.snapshot(films)!!.values.single().textValue)
            }
            assertEquals(SyncCommitKind.RESOLUTION, SyncJournal(first).read()!!.applied.kind)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualReviewedChoiceOrderConvergesWithRenamedOptionAndIndependentSelection() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Rating", FieldType.CHOICE, choiceLabels = listOf("A", "B", "C"))))
            val before = a.snapshot(films)!!
            val title = before.fields.single { it.isPrimary }.id
            val rating = before.fields.single { it.type == FieldType.CHOICE.name }.id
            val firstOption = before.choiceOptions.single { it.label == "A" }.id
            val secondOption = before.choiceOptions.single { it.label == "B" }.id
            val thirdOption = before.choiceOptions.single { it.label == "C" }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), rating to FieldValue.Choice(secondOption)))
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val left = a.snapshot(films)!!; val right = b.snapshot(films)!!
            val dl = left.templateEditRules().initial(left.collection.name, left.collection.secondaryFieldId)
            val dr = right.templateEditRules().initial(right.collection.name, right.collection.secondaryFieldId)
            val fl = dl.fields.single { it.id == rating }; val fr = dr.fields.single { it.id == rating }
            val reordered = requireNotNull(fl.choiceEdit).move(secondOption, -1)
            val renamed = reordered.copy(options = reordered.options.map { if (it.id == firstOption) it.copy(label = "Top") else it })
            a.updateTemplate(left, dl.replace(fl.copy(choiceEdit = renamed)))
            b.updateTemplate(right, dr.replace(fr.copy(choiceEdit = requireNotNull(fr.choiceEdit).move(thirdOption, -1))))
            a.updateCard(card, mapOf(title to FieldValue.Text("Edited film")))
            b.updateCard(card, mapOf(rating to FieldValue.Choice(thirdOption)))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val review = SyncJournal(second).read()!!.reviewResolution()!!
            val item = review.items.single()
            assertEquals(SyncTarget.FIELD, item.conflict.target)
            assertEquals(rating, item.conflict.fieldId)
            val choose = item.alternatives.single { it.display.orderedLabels == listOf("Top", "C", "B") }
            assertEquals(SyncManualResult.PENDING, sb.resolveReviewed(SyncResolutionRequest(review, mapOf(item.conflict to choose.inputIndex)), dir).result)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            for (repo in listOf(a,b)) {
                val result = repo.snapshot(films)!!
                assertEquals(listOf(firstOption, thirdOption, secondOption), result.choiceOptions.sortedBy { it.position }.map { it.id })
                assertEquals(listOf("Top", "C", "B"), result.choiceOptions.sortedBy { it.position }.map { it.label })
                assertEquals(thirdOption, result.values.single { it.fieldId == rating }.choiceOptionId)
                assertEquals("Edited film", result.values.single { it.fieldId == title }.textValue)
            }
            assertEquals(SyncCommitKind.RESOLUTION, SyncJournal(first).read()!!.applied.kind)
            assertEquals(SyncJournal(first).read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }


    @Test fun manualGeneralReviewResolvesOverlappingFieldAndCardChangesWithoutDiscardingCompatibleEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val films = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
            val original = a.snapshot(films)!!
            val title = original.fields.single { it.isPrimary }.id
            val notes = original.fields.single { !it.isPrimary }.id
            val card = a.createCard(films, mapOf(title to FieldValue.Text("Film"), notes to FieldValue.Text("Note")))
            val series = seed(a, "Series")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val left = a.snapshot(films)!!; val right = b.snapshot(films)!!
            val dl = left.templateEditRules().initial(left.collection.name, left.collection.secondaryFieldId)
            val dr = right.templateEditRules().initial(right.collection.name, right.collection.secondaryFieldId)
            a.updateTemplate(left, dl.replace(dl.fields.single { it.id == notes }.copy(name = "Description A")))
            b.updateTemplate(right, dr.replace(dr.fields.single { it.id == notes }.copy(name = "Description B")))
            a.updateCard(card, mapOf(title to FieldValue.Text("Title A"), notes to FieldValue.Text("Independent notes")))
            b.updateCard(card, mapOf(title to FieldValue.Text("Title B")))
            b.renameCollection(series, "Independent series")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val journal = SyncJournal(first)
            val review = journal.read()!!.reviewResolution()!!
            assertTrue(review.general)
            val item = review.items.single()
            assertTrue(item.completeCollection)
            val choice = item.alternatives.single { it.display.structure!!.snapshot.fields.any { f -> f.name == "Description B" } }
            assertTrue(choice.combined)
            val request = SyncResolutionRequest(review, mapOf(item.conflict to choice.inputIndex))
            assertTrue(failure(runCatching { sa.resolveReviewed(request.copy(selections = emptyMap()), dir) }) is SyncResolutionInvalid)
            assertEquals(review, journal.read()!!.reviewResolution())
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(request, dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            for (repo in listOf(a,b)) {
                val result = repo.snapshot(films)!!
                assertEquals("Description B", result.fields.single { it.id == notes }.name)
                assertEquals("Title B", result.values.single { it.fieldId == title }.textValue)
                assertEquals("Independent notes", result.values.single { it.fieldId == notes }.textValue)
                assertEquals("Independent series", repo.snapshot(series)!!.collection.name)
            }
            assertEquals(journal.read()!!.applied, SyncJournal(second).read()!!.applied)
        } } }
    }

    @Test fun manualGeneralReviewConvergesAfterTwoDifferentConcurrentResolutions() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a, "Films")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Films A"); b.renameCollection(id, "Films B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            val ja = SyncJournal(first); val jb = SyncJournal(second)
            // Explicitly request the complete review on one device even
            // though the precise review is available. The mode is part of
            // the exact rechecked request and must survive the fresh read.
            val ra = ja.read()!!.reviewResolution(general = true)!!
            val rb = jb.read()!!.reviewResolution()!!
            assertTrue(ra.general); assertFalse(rb.general)
            fun choose(review: SyncResolutionReview, name: String): SyncResolutionRequest {
                val item = review.items.single()
                return SyncResolutionRequest(review, mapOf(item.conflict to item.alternatives.single { it.display.raw == name }.inputIndex))
            }
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(choose(ra,"Films A"), dir).result)
            assertEquals(SyncManualResult.PENDING, sb.resolveReviewed(choose(rb,"Films B"), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sb.run(false, dir))
            assertEquals(SyncManualResult.CONFLICT, sa.run(false, dir))
            assertTrue(ja.read()!!.plan is SyncPlan.CausalConflict)
            val review = ja.read()!!.reviewResolution()!!
            assertTrue(review.general); assertFalse(review.items.single().baseKnown)
            assertEquals(SyncManualResult.PENDING, sa.resolveReviewed(choose(review,"Films B"), dir).result)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals("Films B", a.snapshot(id)!!.collection.name)
            assertEquals("Films B", b.snapshot(id)!!.collection.name)
            assertEquals(ja.read()!!.applied, jb.read()!!.applied)
        } } }
    }

    @Test fun manualSharedImportRestoresOlderContentWithoutReintroducingRetiredIdsAndRetriesPublication() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Images", FieldType.IMAGES), FieldDraft("Dates", FieldType.DATE)))
            val fields = a.snapshot(id)!!.fields
            val title = fields.single { it.isPrimary }.id
            val images = fields.single { it.type == FieldType.IMAGES.name }.id
            val dates = fields.single { it.type == FieldType.DATE.name }.id
            val original = byteArrayOf(91, 24, 35, 44)
            val draft = Rules.newId(); val hash = aStore.stage(draft, original.inputStream())
            val entry = DateEntryMetadata()
            val removed = a.createCard(id, mapOf(title to FieldValue.Text("Retired"), images to FieldValue.Images(listOf(hash)),
                dates to FieldValue.Dates(listOf(PartialDate.decode("@1/12/25")), listOf(entry))), imageDraftId = draft)
            aStore.discard(draft)
            val kept = a.createCard(id, mapOf(title to FieldValue.Text("Original")))
            val source = a.exportProfile(AppPreferences())
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target)
            val sa = SyncManualSession(first,aStore,drive,target.accountId,target.namespace) { target.accountId }
            val sb = SyncManualSession(second,bStore,drive,target.accountId,target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT,sa.run(true,dir)); assertEquals(SyncManualResult.CURRENT,sb.run(true,dir))
            a.deleteCard(removed); a.updateCard(kept,mapOf(title to FieldValue.Text("Later")))
            assertEquals(SyncManualResult.CURRENT,sa.run(false,dir)); assertEquals(SyncManualResult.CURRENT,sb.run(false,dir))
            val journal = SyncJournal(first)
            val before = a.initializeProfileState()
            val export = a.exportProfile(AppPreferences()).metadata!!
            assertTrue(a.recordSuccessfulBackup(export).coversCurrent)
            val report = sa.runReported(false,dir)
            val offer = journal.reviewImport(source,report.verifiedStateId!!)
            val refreshed = sa.runReported(false,dir)
            assertEquals(offer,journal.reviewImport(source,refreshed.verifiedStateId!!))
            val imported = a.importSharedProfile(offer,source,null)
            assertEquals(before.profileId,a.initializeProfileState().profileId)
            assertEquals(before.stateId,a.initializeProfileState().parentStateId)
            assertEquals(export.backupId,a.initializeProfileState().lastBackupId)
            assertTrue(a.initializeProfileState().needsBackup)
            assertEquals(offer.replicaId,imported.enrollment.replicaId)
            assertEquals(listOf(offer.appliedCommitId),imported.applied.parents)
            assertEquals(setOf(imported.applied.id),imported.pendingIds)
            val row = a.snapshot(id)!!
            assertTrue(row.cards.any { it.id == kept }); assertFalse(row.cards.any { it.id == removed })
            val restored = row.cards.single { it.id != kept }
            assertNotEquals(entry.id,DateEntryMetadataCodec.decode(row.values.single { it.cardId == restored.id && it.fieldId == dates }.dateEntryMetadata!!).single().id)
            assertEquals("Original",row.values.single { it.cardId == kept }.textValue)
            assertTrue(original.contentEquals(aStore.requireOriginal(hash).readBytes()))
            // The import is already durable locally when its first publication fails.
            drive.failAfterName = target.commitName(imported.applied.id)
            assertTrue(runCatching { sa.run(false,dir) }.isFailure)
            assertEquals(imported.applied,journal.read()!!.applied)
            drive.failAfterName = null
            assertEquals(SyncManualResult.CURRENT,sa.run(false,dir)); assertEquals(SyncManualResult.CURRENT,sb.run(false,dir))
            assertEquals(journal.read()!!.applied,SyncJournal(second).read()!!.applied)
            assertEquals(row.cards.map { it.id }.toSet(),b.snapshot(id)!!.cards.map { it.id }.toSet())
            assertTrue(original.contentEquals(bStore.requireOriginal(hash).readBytes()))
        } } }
    }

    @Test fun manualSharedImportRequiresVerifiedUnchangedFrontierAndRejectsChangedSourceOrOpenEditor() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir,aStore,bStore ->
            val a=CollectionRepository(first,images=aStore); val b=CollectionRepository(second,images=bStore)
            val id=seed(a,"Films"); val source=a.exportProfile(AppPreferences())
            val target=SyncRemoteTarget("synthetic-account","debug",manualSyncOrigin(a.initializeProfileState().profileId))
            val drive=ReadDrive(target)
            val sa=SyncManualSession(first,aStore,drive,target.accountId,target.namespace){target.accountId}
            val sb=SyncManualSession(second,bStore,drive,target.accountId,target.namespace){target.accountId}
            assertEquals(SyncManualResult.CURRENT,sa.run(true,dir)); assertEquals(SyncManualResult.CURRENT,sb.run(true,dir))
            val journal=SyncJournal(first)
            val offer=journal.reviewImport(source,sa.runReported(false,dir).verifiedStateId!!)
            b.renameCollection(id,"Remote edit")
            assertEquals(SyncManualResult.CURRENT,sb.run(false,dir)); assertEquals(SyncManualResult.CURRENT,sa.run(false,dir))
            val fresh=journal.reviewImport(source,sa.runReported(false,dir).verifiedStateId!!)
            assertNotEquals(offer,fresh)
            val state=a.initializeProfileState(); val before=journal.read()
            assertTrue(failure(runCatching { a.importSharedProfile(offer,source,null) }) is SyncJournalStale)
            assertTrue(failure(runCatching { a.importSharedProfile(fresh,source.copy(collections=emptyList()),null) }) is SyncJournalStale)
            a.protectSyncEditor().use {
                assertTrue(failure(runCatching { a.importSharedProfile(fresh,source,null) }) is SyncEditorOpen)
            }
            assertEquals(state,a.initializeProfileState()); assertEquals(before,journal.read())
            assertEquals("Remote edit",a.snapshot(id)!!.collection.name)
            a.renameCollection(id,"Local pending")
            assertTrue(runCatching { journal.reviewImport(source,state.stateId) }.isFailure)
            assertTrue(runCatching { a.importSharedProfile(fresh,source,null) }.isFailure)
            assertEquals("Local pending",a.snapshot(id)!!.collection.name)
            val newReview=journal.reviewImport(source,sa.runReported(false,dir).verifiedStateId!!)
            drive.failListing=true
            assertTrue(runCatching { sa.run(false,dir) }.isFailure)
            // The runtime refuses confirmation on the failed fresh exchange.
            assertEquals("Local pending",a.snapshot(id)!!.collection.name)
            drive.failListing=false
            val verified=journal.reviewImport(source,sa.runReported(false,dir).verifiedStateId!!)
            assertEquals(newReview,verified)
            assertEquals(setOf(a.importSharedProfile(verified,source,null).applied.id),journal.read()!!.pendingIds)
            assertEquals(SyncManualResult.CURRENT,sa.run(false,dir)); assertEquals(SyncManualResult.CURRENT,sb.run(false,dir))
            assertEquals("Films",b.snapshot(id)!!.collection.name)
        } } }
    }

    @Test fun manualSharedImportOfUnrelatedProfileInstallsNewOriginalAndPreservesCurrentSharedLineage() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir,aStore,bStore ->
            val a=CollectionRepository(first,images=aStore); val b=CollectionRepository(second,images=bStore)
            val old=seed(a,"Old shared")
            val independent=b.createCollection("Independent",listOf(FieldDraft("Title",FieldType.TEXT,isPrimary=true),FieldDraft("Images",FieldType.IMAGES)))
            val fields=b.snapshot(independent)!!.fields
            val bytes=byteArrayOf(43,54,67,81); val draft=Rules.newId(); val hash=bStore.stage(draft,bytes.inputStream())
            b.createCard(independent,mapOf(fields.single{it.isPrimary}.id to FieldValue.Text("Imported"),
                fields.single{it.type==FieldType.IMAGES.name}.id to FieldValue.Images(listOf(hash))),imageDraftId=draft)
            bStore.discard(draft)
            val source=b.exportProfile(AppPreferences())
            val target=SyncRemoteTarget("synthetic-account","debug",manualSyncOrigin(a.initializeProfileState().profileId))
            val drive=ReadDrive(target)
            val sa=SyncManualSession(first,aStore,drive,target.accountId,target.namespace){target.accountId}
            val sb=SyncManualSession(second,bStore,drive,target.accountId,target.namespace){target.accountId}
            assertEquals(SyncManualResult.CURRENT,sa.run(true,dir))
            val join=sb.runReported(true,dir).joinOffer!!
            val newDraft=Rules.newId(); assertEquals(hash,aStore.stage(newDraft,bytes.inputStream()))
            assertEquals(SyncManualResult.CURRENT,sb.runReported(true,dir,replacement=join).result)
            val journal=SyncJournal(first)
            val offer=journal.reviewImport(source,sa.runReported(false,dir).verifiedStateId!!)
            val before=journal.read()
            assertTrue(runCatching { a.importSharedProfile(offer,source,null) }.isFailure)
            assertEquals(before,journal.read()); assertNotNull(a.snapshot(old))
            val imported=a.importSharedProfile(offer,source,newDraft)
            aStore.discard(newDraft)
            assertNull(a.snapshot(old)); assertNull(a.snapshot(independent))
            assertEquals(target.scope.profileId,a.initializeProfileState().profileId)
            assertNull(a.initializeProfileState().lastBackupId)
            val id=imported.applied.content.collections.single().collection.id
            assertNotEquals(independent,id)
            assertEquals(SyncManualResult.CURRENT,sa.run(false,dir)); assertEquals(SyncManualResult.CURRENT,sb.run(false,dir))
            assertNull(b.snapshot(old)); assertEquals("Independent",b.snapshot(id)!!.collection.name)
            assertTrue(bytes.contentEquals(bStore.requireOriginal(hash).readBytes()))
            // An exact re-import of the current same-lineage snapshot does not invent a commit or state.
            val same=a.exportProfile(AppPreferences()); val state=a.initializeProfileState()
            val sameOffer=journal.reviewImport(same,sa.runReported(false,dir).verifiedStateId!!)
            val unchanged=a.importSharedProfile(sameOffer,same,null)
            assertEquals(state,a.initializeProfileState()); assertTrue(unchanged.pendingIds.isEmpty())
            assertEquals(imported.applied,unchanged.applied)
        } } }
    }


    @Test fun manualStorageMaintenanceCompactsAndRemovesOnlyVerifiedCopiesThenNewDeviceRecovers() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared maintenance", listOf(FieldDraft("Notes", FieldType.LONG_TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields
            val bytes = byteArrayOf(21, 54, 91)
            val draft = Rules.newId(); val hash = aStore.stage(draft, bytes.inputStream())
            val card = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Historical note\n".repeat(10000)),
                fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            a.deleteCard(card)
            val report = sa.runReported(false, dir)
            assertEquals(SyncManualResult.CURRENT, report.result)
            val journal = SyncJournal(first); val before = journal.read()!!
            val pins = first.syncJournalDao().allPinnedImages()
            val size = first.syncJournalDao().contents(100).sumOf { it.byteCount }
            drive.commit(before.commits.single { it.kind == SyncCommitKind.ROOT }, before.commits)
            drive.original(hash, bytes)
            val orphan = orphanOriginal(aStore, byteArrayOf(76, 77, 78))
            assertEquals(2, sa.maintainCurrent(report))
            assertEquals(before, journal.read()); assertEquals(pins, first.syncJournalDao().allPinnedImages())
            assertTrue(first.syncJournalDao().contents(100).sumOf { it.byteCount } < size / 10)
            assertNull(aStore.find(orphan)); assertTrue(bytes.contentEquals(aStore.requireOriginal(hash).readBytes()))
            assertEquals(1, drive.records.keys.count { it.name == target.imageName(hash) })
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            assertEquals(before.applied, SyncJournal(second).read()!!.applied)
            assertTrue(b.snapshot(id)!!.cards.isEmpty())
            assertTrue(bytes.contentEquals(bStore.requireOriginal(hash).readBytes()))
            assertEquals(0, sa.maintainCurrent(report))
        } } }
    }

    @Test fun manualStorageMaintenanceRefusesStaleOrConflictedExchangeReports() = runBlocking<Unit> {
        withDb { first -> withManualStores { dir, aStore, _ ->
            val a = CollectionRepository(first, images = aStore)
            val id = seed(a)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace) { target.accountId }
            val report = sa.runReported(true, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            val before = SyncJournal(first).read()!!
            drive.commit(before.applied, before.commits)
            val names = drive.records.keys.toSet()
            a.renameCollection(id, "Unpublished local edit")
            assertEquals(0, sa.maintainCurrent(report))
            assertEquals(0, sa.maintainCurrent(SyncManualReport(SyncManualResult.CONFLICT)))
            assertEquals(names, drive.records.keys.toSet())
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
        } }
    }

    private class DeviceMemory : SyncDeviceMemory {
        override val installationId = Rules.newId()
        private var value: SyncDeviceFence? = null
        override fun fence() = value
        override fun remember(fence: SyncDeviceFence) { value = fence }
        private var pending: String? = null
        override fun pendingDisconnection() = pending
        override fun beginDisconnection(replicaId: String) { pending = replicaId }
    }
    private fun ReadDrive.registry(memory: DeviceMemory = DeviceMemory()) = SyncDeviceRegistry(this,
        target.accountId, target.namespace, memory, { requireNotNull(serverMillis) }) { target.accountId }

    @Test fun manualOnlineDisconnectKeepsSharedProfileRecoverableWithNoActiveDevices() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields; val draft = Rules.newId(); val bytes = byteArrayOf(21, 22, 23)
            val hash = aStore.stage(draft, bytes.inputStream())
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Card"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val ra = devices.registry(); val rb = devices.registry()
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace, ra) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace, rb) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val ab = SyncJournal(first).binding()!!; val bb = SyncJournal(second).binding()!!
            assertTrue(ra.registration(ab).acknowledgement!!.event.matches(ab))
            assertTrue(rb.registration(bb).acknowledgement!!.event.matches(bb))
            a.renameCollection(id, "Final shared name")
            var intent = false
            sa.disconnectOnline(dir) { intent = true }
            assertTrue(intent); assertNull(SyncJournal(first).binding())
            assertEquals(SyncDeviceStatus.DISCONNECTED, ra.registration(ab).status)
            assertEquals(SyncDeviceStatus.ACTIVE, rb.registration(bb).status)
            assertEquals("Final shared name", a.snapshot(id)!!.collection.name)
            assertTrue(bytes.contentEquals(aStore.requireOriginal(hash).readBytes()))
            sb.disconnectOnline(dir)
            assertNull(SyncJournal(second).binding()); assertEquals("Final shared name", b.snapshot(id)!!.collection.name)
            assertTrue(ra.inventory(ab.profileId).devices.values.all { it.status == SyncDeviceStatus.DISCONNECTED })
            val sharedRecords = drive.records.keys.toSet()
            withDb { third ->
                val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
                val c = CollectionRepository(third, images = cStore); val rc = devices.registry()
                val sc = SyncManualSession(third, cStore, drive, target.accountId, target.namespace, rc) { target.accountId }
                assertEquals(SyncManualResult.CURRENT, sc.run(true, dir))
                assertEquals("Final shared name", c.snapshot(id)!!.collection.name)
                assertTrue(bytes.contentEquals(cStore.requireOriginal(hash).readBytes()))
                assertEquals(sharedRecords, drive.records.keys.toSet())
            }
        } } }
    }

    @Test fun manualExpiredDeviceCannotPublishAndExplicitUnlinkPreservesOfflineEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a); val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val ra = devices.registry(); val rb = devices.registry()
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace, ra) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace, rb) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val old = SyncJournal(first).binding()!!
            devices.serverMillis = devices.serverMillis!! + 300 * SyncDeviceRegistry.DAY_MS
            b.renameCollection(id, "Remote newer"); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            a.renameCollection(id, "Offline local edit")
            val local = SyncJournal(first).read()!!; assertTrue(local.pendingIds.isNotEmpty())
            devices.serverMillis = devices.serverMillis!! + 66 * SyncDeviceRegistry.DAY_MS
            val remote = drive.records.keys.toSet()
            assertEquals(SyncDeviceStatus.EXPIRED, ra.registration(old).status)
            assertEquals(SyncDeviceStatus.ACTIVE, rb.registration(SyncJournal(second).binding()!!).status)
            assertEquals(SyncManualResult.DEVICE_INACTIVE, sa.run(false, dir))
            assertEquals(local, SyncJournal(first).read()); assertEquals(remote, drive.records.keys.toSet())
            sa.disconnectOnline(dir)
            assertNull(SyncJournal(first).binding()); assertEquals("Offline local edit", a.snapshot(id)!!.collection.name)
            assertEquals("Remote newer", b.snapshot(id)!!.collection.name); assertEquals(remote, drive.records.keys.toSet())
            assertEquals(SyncDeviceStatus.DISCONNECTED, ra.registration(old).status)
            assertEquals(SyncManualResult.JOIN_MISMATCH, sa.run(true, dir))
            assertEquals("Offline local edit", a.snapshot(id)!!.collection.name)
        } } }
    }

    @Test fun manualLostUnlinkResponseCannotResumeUploadsAndRetryKeepsLaterLocalEdit() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store); val id = seed(repo)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val memory = DeviceMemory(); val registry = devices.registry(memory)
            val session = SyncManualSession(db, store, drive, target.accountId, target.namespace, registry) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
            val binding = SyncJournal(db).binding()!!
            devices.failListing = true
            var intent = false
            assertTrue(runCatching { session.disconnectOnline(dir) { intent = true } }.isFailure)
            assertFalse(intent); assertNotNull(SyncJournal(db).binding())
            devices.failListing = false; devices.failAfterEvent = SyncDeviceEventKind.DISCONNECTED.name
            assertTrue(runCatching { session.disconnectOnline(dir) { intent = true } }.isFailure)
            assertTrue(intent); assertNotNull(SyncJournal(db).binding())
            devices.failAfterEvent = null
            repo.renameCollection(id, "Edit after unlink started")
            val remote = drive.records.keys.toSet()
            val reopened = SyncManualSession(db, store, drive, target.accountId, target.namespace, devices.registry(memory)) { target.accountId }
            assertEquals(SyncManualResult.DEVICE_INACTIVE, reopened.run(false, dir))
            reopened.disconnectOnline(dir, resuming = true)
            assertNull(SyncJournal(db).binding()); assertEquals("Edit after unlink started", repo.snapshot(id)!!.collection.name)
            assertEquals(remote, drive.records.keys.toSet())
            assertEquals(SyncDeviceStatus.DISCONNECTED, registry.registration(binding).status)
        } }
    }

    @Test fun deviceRegistryMemoryRetainsInstallationAndFenceAcrossReopen() = runBlocking<Unit> {
        val dir = File(context.cacheDir, "device-memory-${Rules.newId()}")
        check(dir.mkdir())
        try {
            val file = File(dir, "registry")
            val first = com.valenting.ratinglist.data.cloud.SyncDeviceLocalMemory(file)
            val fence = SyncDeviceFence(Rules.newId(), "a".repeat(64),
                SyncAuthorityWitness("root-id", "b".repeat(64), 7, "next-slot", "c".repeat(64)))
            first.remember(fence)
            first.beginDisconnection(fence.replicaId)
            val second = com.valenting.ratinglist.data.cloud.SyncDeviceLocalMemory(file)
            assertEquals(first.installationId, second.installationId); assertEquals(fence, second.fence())
            assertEquals(fence.replicaId, second.pendingDisconnection())
        } finally { dir.deleteRecursively() }
    }

    @Test fun obsoleteDeviceMemoryLayoutIsRejectedWithoutReplacingInstallation() = runBlocking<Unit> {
        val dir = File(context.cacheDir, "device-memory-${Rules.newId()}")
        check(dir.mkdir())
        try {
            val file = File(dir, "registry")
            val bytes = listOf("1", Rules.newId(), "-", "-", "-").joinToString("\n", postfix = "\n").toByteArray()
            file.writeBytes(bytes)
            assertTrue(runCatching { com.valenting.ratinglist.data.cloud.SyncDeviceLocalMemory(file) }.isFailure)
            assertArrayEquals(bytes, file.readBytes())
            assertTrue(file.delete())
            val fresh = com.valenting.ratinglist.data.cloud.SyncDeviceLocalMemory(file)
            assertNull(fresh.fence())
            assertEquals(fresh.installationId, com.valenting.ratinglist.data.cloud.SyncDeviceLocalMemory(file).installationId)
        } finally { dir.deleteRecursively() }
    }

    @Test fun manualFirstRootFailureDoesNotLeaveARegistryOnlyPhantomProfile() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store); seed(repo)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val failing = object : CloudFiles by drive {
                override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile = error("Interrupted before root publication")
            }
            val memory = DeviceMemory()
            val first = SyncManualSession(db, store, failing, target.accountId, target.namespace, devices.registry(memory)) { target.accountId }
            assertTrue(runCatching { first.run(true, dir) }.isFailure)
            assertTrue(drive.records.isEmpty()); assertTrue(devices.records.isEmpty())
            assertNotNull(SyncJournal(db).binding())
            val session = SyncManualSession(db, store, drive, target.accountId, target.namespace, devices.registry(memory)) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            assertTrue(devices.records.isNotEmpty()); assertTrue(drive.records.isNotEmpty())
        } }
    }

    @Test fun manualCompactRetirementPreflightRequiresEveryActiveDeviceAndRejectsStaleLocalState() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields; val draft = Rules.newId(); val bytes = byteArrayOf(21, 22, 23)
            val hash = aStore.stage(draft, bytes.inputStream())
            val card = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Card"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val sa = SyncManualSession(first, aStore, drive, target.accountId, target.namespace, devices.registry()) { target.accountId }
            val sb = SyncManualSession(second, bStore, drive, target.accountId, target.namespace, devices.registry()) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.deleteCard(card)
            val report = sa.runReported(false, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            val remote = drive.records.keys.toSet(); val registry = devices.records.keys.toSet()
            assertNull(sa.prepareCurrentRetirement(report))
            assertEquals(remote, drive.records.keys.toSet()); assertEquals(registry, devices.records.keys.toSet())
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            val plan = sa.prepareCurrentRetirement(report)!!
            val local = SyncJournal(first).read()!!
            assertEquals(local.applied.content, plan.checkpoint.root.content)
            assertEquals(setOf(hash), plan.historicalOnlyImages); assertTrue(plan.checkpoint.currentImages.isEmpty())
            assertEquals(local.commits.map { it.id }.toSet(), plan.coveredCommitIds)
            assertEquals(2, plan.checkpoint.acknowledgements.size)
            assertEquals(plan.checkpoint.root, SyncCompactCheckpoint.decode(target, plan.checkpoint.encode()).root)
            assertEquals(remote, drive.records.keys.toSet())
            assertTrue(bytes.contentEquals(aStore.requireOriginal(hash).readBytes()))
            assertTrue(bytes.contentEquals(bStore.requireOriginal(hash).readBytes()))
            assertTrue(b.snapshot(id)!!.cards.isEmpty())
            a.renameCollection(id, "Unpublished local edit")
            assertNull(sa.prepareCurrentRetirement(report)); assertTrue(SyncJournal(first).read()!!.pendingIds.isNotEmpty())
            assertEquals(remote, drive.records.keys.toSet())
        } } }
    }


    private class AuthorityMemory : SyncAuthorityMemory {
        private var saved: SyncAuthorityWitness? = null
        override fun witness() = saved
        override fun remember(value: SyncAuthorityWitness) { saved = value }
    }

    @Test fun manualFencedPublicationAndRegistryConvergeThenRecoverAfterAllDevicesDisconnect() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withDb { third -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val other = seed(a, "Series"); val fields = a.snapshot(id)!!.fields
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            fun session(db: RatingListDatabase, store: ImageBlobStore): Pair<SyncManualSession, SyncPublicationAuthority> {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId } to authority
            }
            val (sa, aa) = session(first, aStore); val (sb, ab) = session(second, bStore)
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val raw = drive.records.keys.toSet()
            val draft = Rules.newId(); val bytes = byteArrayOf(21, 22, 23)
            val hash = aStore.stage(draft, bytes.inputStream())
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Film"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            a.renameCollection(id, "Films A"); b.renameCollection(other, "Series B")
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals("Films A", b.snapshot(id)!!.collection.name); assertEquals("Series B", a.snapshot(other)!!.collection.name)
            assertEquals(drive.records.keys.toSet(), raw); assertTrue(devices.records.isEmpty())
            assertArrayEquals(bytes, bStore.requireOriginal(hash).readBytes())
            assertTrue(aa.current()!!.cursor.sequence > 4); assertEquals(aa.current()!!.cursor, ab.current()!!.cursor)
            sa.disconnectOnline(dir); sb.disconnectOnline(dir)
            assertNull(SyncJournal(first).binding()); assertNull(SyncJournal(second).binding())
            val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
            val (sc, _) = session(third, cStore)
            assertEquals(SyncManualResult.CURRENT, sc.run(true, dir))
            val c = CollectionRepository(third, images = cStore)
            assertEquals("Films A", c.snapshot(id)!!.collection.name); assertEquals("Series B", c.snapshot(other)!!.collection.name)
            assertEquals(1, c.snapshot(id)!!.cards.size); assertArrayEquals(bytes, cStore.requireOriginal(hash).readBytes())
        } } } }
    }

    @Test fun manualFencedLostPublicationResponseDoesNotAcknowledgeStagedDataAndRetryConverges() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a); val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            val memory = AuthorityMemory(); val deviceMemory = DeviceMemory()
            fun session(db: RatingListDatabase, store: ImageBlobStore, m: AuthorityMemory, dm: DeviceMemory): SyncManualSession {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, m) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, dm,
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId }
            }
            var sa = session(first, aStore, memory, deviceMemory)
            val sb = session(second, bStore, AuthorityMemory(), DeviceMemory())
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Saved despite lost response")
            val pending = SyncJournal(first).read()!!.pendingIds; assertTrue(pending.isNotEmpty())
            control.loseAcceptedSlot = true
            assertTrue(runCatching { sa.run(false, dir) }.isFailure)
            assertEquals(pending, SyncJournal(first).read()!!.pendingIds)
            control.loseAcceptedSlot = false
            sa = session(first, aStore, memory, deviceMemory)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertTrue(SyncJournal(first).read()!!.pendingIds.isEmpty())
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir)); assertEquals("Saved despite lost response", b.snapshot(id)!!.collection.name)
        } } }
    }

    @Test fun manualFencedAdoptionPreservesPreviouslyRegisteredR48ProfileAndPendingChanges() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = seed(a); val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target, "registry-").apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            val ma = DeviceMemory(); val mb = DeviceMemory()
            val oldA = SyncManualSession(first, aStore, drive, target.accountId, target.namespace, devices.registry(ma)) { target.accountId }
            val oldB = SyncManualSession(second, bStore, drive, target.accountId, target.namespace, devices.registry(mb)) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, oldA.run(true, dir)); assertEquals(SyncManualResult.CURRENT, oldB.run(true, dir))
            val raw = drive.records.keys.toSet(); val registryRaw = devices.records.keys.toSet()
            val before = SyncJournal(first).binding()!!
            a.renameCollection(id, "Pending across upgrade")
            fun upgraded(db: RatingListDatabase, store: ImageBlobStore, memory: DeviceMemory): SyncManualSession {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, memory,
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId }
            }
            val sa = upgraded(first, aStore, ma); val sb = upgraded(second, bStore, mb)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(before.replicaId, SyncJournal(first).binding()!!.replicaId)
            assertEquals("Pending across upgrade", b.snapshot(id)!!.collection.name)
            assertEquals(raw, drive.records.keys.toSet()); assertEquals(registryRaw, devices.records.keys.toSet())
            assertEquals(1, control.records.keys.count { it.properties["syncAuthority"] == "1" })
        } } }
    }

    @Test fun publicationAuthorityWitnessSurvivesReopenAndCannotRegress() = runBlocking<Unit> {
        val dir = File(context.cacheDir, "authority-memory-${Rules.newId()}")
        check(dir.mkdir())
        try {
            val file = File(dir, "authority")
            val pending = SyncAuthorityWitness("reserved-root", "a".repeat(64), 0, "reserved-first", "a".repeat(64), true)
            com.valenting.ratinglist.data.cloud.SyncAuthorityLocalMemory(file).remember(pending)
            val reopened = com.valenting.ratinglist.data.cloud.SyncAuthorityLocalMemory(file)
            assertEquals(pending, reopened.witness()); reopened.remember(pending.copy(pending = false))
            val advanced = SyncAuthorityWitness(pending.rootId, pending.rootHash, 1, "reserved-next", "b".repeat(64))
            reopened.remember(advanced)
            val final = com.valenting.ratinglist.data.cloud.SyncAuthorityLocalMemory(file)
            assertEquals(advanced, final.witness())
            assertTrue(runCatching { final.remember(pending) }.isFailure)
            assertTrue(runCatching { final.remember(advanced.copy(previousHash = "c".repeat(64))) }.isFailure)
            assertEquals(advanced, final.witness())
        } finally { dir.deleteRecursively() }
    }

    @Test fun manualCompactRetirementAndAutomaticImageCleanupPreservePendingEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withDb { third -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val other = seed(a, "Other"); val fields = a.snapshot(id)!!.fields
            val draft = Rules.newId(); val obsolete = byteArrayOf(21, 22, 23); val kept = byteArrayOf(24, 25, 26)
            val oldHash = aStore.stage(draft, obsolete.inputStream()); val keepHash = aStore.stage(draft, kept.inputStream())
            val oldCard = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Old"), fields.last().id to FieldValue.Images(listOf(oldHash))), imageDraftId = draft)
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Kept"), fields.last().id to FieldValue.Images(listOf(keepHash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }; val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis; allowDuplicateCleanup = true }
            suspend fun originals(db: RatingListDatabase, expected: Set<String>, used: Set<String>) {
                assertEquals(used, SyncJournal(db).read()!!.applied.content.imageHashes)
                assertEquals(expected, syncObservedImageHashes(target, (drive.records.keys + control.records.keys).asSequence(), used))
            }
            fun session(db: RatingListDatabase, store: ImageBlobStore): Pair<SyncManualSession, SyncPublicationAuthority> {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId } to authority
            }
            val (sa, aa) = session(first, aStore); val (sb, ab) = session(second, bStore)
            val initial = sa.runReported(true, dir)
            assertEquals(SyncManualResult.CURRENT, initial.result)
            originals(first, setOf(oldHash, keepHash), setOf(oldHash, keepHash))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.deleteCard(oldCard)
            val report = sa.runReported(false, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            originals(first, setOf(oldHash, keepHash), setOf(keepHash))
            val originalRefs = aa.current()!!.refs.filter { it.logicalName == target.imageName(oldHash) }
            assertTrue(originalRefs.isNotEmpty()); assertNull(sa.retireCurrent(report, dir, minimumCommits = 2))
            assertTrue(originalRefs.all { ref -> (drive.records.keys + control.records.keys).any { it.id == ref.physical.id } })
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            val oldBinding = SyncJournal(second).binding()!!
            b.renameCollection(other, "Saved offline after acknowledgement")
            assertTrue(SyncJournal(second).read()!!.pendingIds.isNotEmpty())
            assertNull(sa.retireCurrent(report, dir))
            assertEquals(target.scope, aa.current()!!.cursor.target.scope)
            val retiredReport = sa.retireCurrent(report, dir, minimumCommits = 2)!!
            assertEquals(SyncManualResult.CURRENT, retiredReport.result)
            originals(first, setOf(oldHash, keepHash), setOf(keepHash))
            val compact = aa.current()!!
            assertNotEquals(target.scope, compact.cursor.target.scope)
            assertEquals(1, SyncJournal(first).read()!!.commits.size)
            val retainedOriginalIds = compact.refs.filter { it.logicalName.startsWith("${target.prefix}image-") }
                .map { it.physical.id }.toSet()
            assertTrue(originalRefs.all { it.physical.id in retainedOriginalIds })
            assertTrue(retainedOriginalIds.isNotEmpty())
            val retiredMetadata = compact.retired.filter { it.physical.id !in retainedOriginalIds }
            assertTrue(retiredMetadata.isNotEmpty())
            assertTrue(retainedOriginalIds.all { id -> (drive.records.keys + control.records.keys).any { it.id == id } })
            assertTrue(retiredMetadata.all { ref -> (drive.records.keys + control.records.keys).none { it.id == ref.physical.id } })
            assertEquals(0, aa.pruneRetiredMetadata())
            assertTrue(aa.checkpointCatalog(dir, 1)); aa.pruneControl()
            originals(first, setOf(oldHash, keepHash), setOf(keepHash))
            assertTrue(retainedOriginalIds.all { id -> (drive.records.keys + control.records.keys).any { it.id == id } })
            assertTrue(runCatching { aStore.requireOriginal(oldHash) }.isFailure)
            assertArrayEquals(kept, aStore.requireOriginal(keepHash).readBytes())
            assertTrue(runCatching { ab.dataFilesFor(target.scope).list() }.exceptionOrNull() is SyncAuthorityChanged)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(oldBinding.replicaId, SyncJournal(second).binding()!!.replicaId)
            assertEquals(compact.cursor.target.scope.epochId, SyncJournal(second).binding()!!.epochId)
            assertEquals("Saved offline after acknowledgement", a.snapshot(other)!!.collection.name)
            assertTrue(runCatching { bStore.requireOriginal(oldHash) }.isFailure)
            // Normal disconnect also attempts eligible automatic image cleanup.
            sa.disconnectOnline(dir); sb.disconnectOnline(dir)
            assertTrue(originalRefs.all { ref -> (drive.records.keys + control.records.keys).none { it.id == ref.physical.id } })
            val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
            val (sc, _) = session(third, cStore)
            val recovered = sc.runReported(true, dir)
            assertEquals(SyncManualResult.CURRENT, recovered.result)
            originals(third, setOf(keepHash), setOf(keepHash))
            val c = CollectionRepository(third, images = cStore)
            assertEquals("Saved offline after acknowledgement", c.snapshot(other)!!.collection.name)
            assertEquals(1, c.snapshot(id)!!.cards.size); assertArrayEquals(kept, cStore.requireOriginal(keepHash).readBytes())
            assertTrue(runCatching { cStore.requireOriginal(oldHash) }.isFailure)
            // After automatic cleanup, a later deliberate re-add uploads a
            // new exact original instead of resurrecting a retired physical ID.
            val readdDraft = Rules.newId()
            assertEquals(oldHash, cStore.stage(readdDraft, obsolete.inputStream()))
            c.createCard(id, mapOf(fields.first().id to FieldValue.Text("Re-added"),
                fields.last().id to FieldValue.Images(listOf(oldHash))), imageDraftId = readdDraft)
            cStore.discard(readdDraft)
            val reused = sc.runReported(false, dir)
            assertEquals(SyncManualResult.CURRENT, reused.result)
            originals(third, setOf(oldHash, keepHash), setOf(oldHash, keepHash))
            val reusedRefs = aa.current()!!.refs.filter { it.logicalName == target.imageName(oldHash) }
            assertEquals(1, reusedRefs.size)
            assertTrue(reusedRefs.none { ref -> originalRefs.any { it.physical.id == ref.physical.id } })
            assertArrayEquals(obsolete, cStore.requireOriginal(oldHash).readBytes())
        } } } }
    }

    @Test fun automaticUnusedImageRemovalPreservesOfflineEditsAndRecoversCurrentProfileWithoutHistoricalBytes() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withDb { third -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields
            val draft = Rules.newId(); val oldBytes = byteArrayOf(12, 14, 16); val keepBytes = byteArrayOf(21, 23, 25)
            val old = aStore.stage(draft, oldBytes.inputStream()); val keep = aStore.stage(draft, keepBytes.inputStream())
            val oldCard = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Old"), fields.last().id to FieldValue.Images(listOf(old))), imageDraftId = draft)
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Keep"), fields.last().id to FieldValue.Images(listOf(keep))), imageDraftId = draft)
            aStore.discard(draft)
            val other = a.createCollection("Independent", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true)))
            val target = SyncRemoteTarget("synthetic-account", "release", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            suspend fun originals(db: RatingListDatabase, expected: Set<String>, used: Set<String>) {
                assertEquals(used, SyncJournal(db).read()!!.applied.content.imageHashes)
                assertEquals(expected, syncObservedImageHashes(target, (drive.records.keys + control.records.keys).asSequence(), used))
            }
            drive.allowDuplicateCleanup = true; control.allowDuplicateCleanup = true
            fun session(db: RatingListDatabase, store: ImageBlobStore): Pair<SyncManualSession, SyncPublicationAuthority> {
                val owner = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(owner.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, owner.dataFiles, target.accountId, target.namespace, registry, owner) { target.accountId } to owner
            }
            val (sa, aa) = session(first, aStore); val (sb, _) = session(second, bStore)
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val oldRef = aa.current()!!.refs.single { it.logicalName == target.imageName(old) }
            b.renameCollection(other, "Offline edit")
            val offlineCard = b.createCard(id, mapOf(fields.first().id to FieldValue.Text("Offline reuse"),
                fields.last().id to FieldValue.Images(listOf(old))))
            a.deleteCard(oldCard)
            val report = sa.runReported(false, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            originals(first, setOf(old, keep), setOf(keep))
            assertEquals(SyncManualReport(SyncManualResult.CONFLICT),
                sa.maintainUnusedDriveImages(SyncManualReport(SyncManualResult.CONFLICT), dir))
            assertTrue((drive.records.keys + control.records.keys).any { it.id == oldRef.physical.id })
            val after = sa.maintainUnusedDriveImages(report, dir)
            assertEquals(SyncManualResult.CURRENT, after.result)
            assertTrue((drive.records.keys + control.records.keys).none { it.id == oldRef.physical.id })
            originals(first, setOf(keep), setOf(keep))
            assertEquals(target.scope.epochId, SyncJournal(first).binding()!!.epochId)
            val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
            val (sc, _) = session(third, cStore)
            assertEquals(SyncManualResult.CURRENT, sc.run(true, dir))
            assertTrue(runCatching { cStore.requireOriginal(old) }.isFailure)
            assertArrayEquals(keepBytes, cStore.requireOriginal(keep).readBytes())
            val c = CollectionRepository(third, images = cStore)
            assertEquals(1, c.snapshot(id)!!.cards.size)
            val checked = sc.runReported(false, dir)
            assertEquals(SyncManualResult.CURRENT, checked.result)
            assertTrue(old in checked.permittedMissingOriginals)
            val same = c.exportProfile(AppPreferences())
            val offer = SyncJournal(third).reviewImport(same, checked.verifiedStateId!!)
            assertTrue(runCatching { c.importSharedProfile(offer, same, null) }.isFailure)
            assertTrue(c.importSharedProfile(offer, same, null, checked.permittedMissingOriginals).pendingIds.isEmpty())
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sc.run(false, dir))
            assertEquals("Offline edit", a.snapshot(other)!!.collection.name)
            assertEquals("Offline edit", CollectionRepository(third, images = cStore).snapshot(other)!!.collection.name)
            assertEquals(2, a.snapshot(id)!!.cards.size); assertArrayEquals(keepBytes, aStore.requireOriginal(keep).readBytes())
            assertArrayEquals(oldBytes, aStore.requireOriginal(old).readBytes())
            val reintroduced = aa.current()!!.refs.single { it.logicalName == target.imageName(old) }
            assertNotEquals(oldRef.physical.id, reintroduced.physical.id)
            // Delete the last newly added live reference, this time on B.
            b.deleteCard(offlineCard)
            val secondRemoval = sb.maintainUnusedDriveImages(sb.runReported(false, dir), dir)
            assertEquals(SyncManualResult.CURRENT, secondRemoval.result)
            originals(second, setOf(keep), setOf(keep))
            assertTrue((drive.records.keys + control.records.keys).none { it.id == reintroduced.physical.id })
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(1, a.snapshot(id)!!.cards.size)
        } } } }
    }

    @Test fun automaticImageCleanupProtectsSharedAndArchivedReferencesAndSkipsIdleExchanges() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(db, images = store)
            val fields = listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Images", FieldType.IMAGES))
            val active = repo.createCollection("Active", fields)
            val archived = repo.createCollection("Archived", fields)
            val af = repo.snapshot(active)!!.fields; val bf = repo.snapshot(archived)!!.fields
            val draft = Rules.newId(); val bytes = byteArrayOf(2, 7, 18)
            val hash = store.stage(draft, bytes.inputStream())
            val first = repo.createCard(active, mapOf(af.first().id to FieldValue.Text("Visible"),
                af.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            repo.createCard(active, mapOf(af.first().id to FieldValue.Text("Archived field"),
                af.last().id to FieldValue.Images(listOf(hash))))
            repo.createCard(archived, mapOf(bf.first().id to FieldValue.Text("Archived collection"),
                bf.last().id to FieldValue.Images(listOf(hash))))
            store.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "release", manualSyncOrigin(repo.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }
            val devices = ReadDrive(target, "registry-").apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis; allowDuplicateCleanup = true }
            suspend fun originals(db: RatingListDatabase, expected: Set<String>, used: Set<String>) {
                assertEquals(used, SyncJournal(db).read()!!.applied.content.imageHashes)
                assertEquals(expected, syncObservedImageHashes(target, (drive.records.keys + control.records.keys).asSequence(), used))
            }
            val owner = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
            val registry = SyncDeviceRegistry(owner.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                { requireNotNull(devices.serverMillis) }) { target.accountId }
            val session = SyncManualSession(db, store, owner.dataFiles, target.accountId, target.namespace, registry, owner) { target.accountId }
            fun calls() = listOf(drive, devices, control).sumOf { it.listCalls + it.mediaReads + it.lookupCalls }
            val start = session.runReported(true, dir)
            assertEquals(SyncManualResult.CURRENT, start.result)
            val original = owner.current()!!.refs.single { it.logicalName == target.imageName(hash) }
            fun present() = (drive.records.keys + control.records.keys).any { it.id == original.physical.id }
            var beforeCalls = calls()
            assertEquals(start, session.maintainUnusedDriveImages(start, dir)); assertEquals(beforeCalls, calls())
            repo.deleteCard(first)
            repo.setCollectionArchived(archived, true)
            repo.setFieldArchived(active, af.last().id, true)
            val onlyArchives = session.runReported(false, dir)
            assertEquals(SyncManualResult.CURRENT, onlyArchives.result)
            originals(db, setOf(hash), setOf(hash))
            beforeCalls = calls()
            assertEquals(onlyArchives, session.maintainUnusedDriveImages(onlyArchives, dir)); assertEquals(beforeCalls, calls())
            assertTrue(present())
            repo.deleteArchivedCollection(archived)
            val oneReference = session.runReported(false, dir)
            assertEquals(SyncManualResult.CURRENT, oneReference.result)
            originals(db, setOf(hash), setOf(hash))
            assertEquals(oneReference, session.maintainUnusedDriveImages(oneReference, dir)); assertTrue(present())
            repo.deleteField(active, af.last().id)
            val unused = session.runReported(false, dir)
            originals(db, setOf(hash), emptySet())
            // A new unshared local edit invalidates the previously checked head.
            repo.renameCollection(active, "Changed locally")
            assertEquals(unused, session.maintainUnusedDriveImages(unused, dir)); assertTrue(present())
            val cleaned = session.maintainUnusedDriveImages(session.runReported(false, dir), dir)
            assertEquals(SyncManualResult.CURRENT, cleaned.result)
            originals(db, emptySet(), emptySet())
            assertFalse(present())
            beforeCalls = calls()
            assertEquals(cleaned, session.maintainUnusedDriveImages(cleaned, dir)); assertEquals(beforeCalls, calls())
        } }
    }

    /** Release uses the same checked share, empty-device join and recovery path. */
    @Test fun releaseDirectShareAndRecoveryPreserveOriginalBytes() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withDb { third -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore)
            val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true),
                FieldDraft("Image", FieldType.IMAGES)), hidden = true)
            val fields = a.snapshot(id)!!.fields
            val draft = Rules.newId(); val bytes = byteArrayOf(21, 22, 23)
            val hash = aStore.stage(draft, bytes.inputStream())
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Original card"),
                fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "release", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            fun session(db: RatingListDatabase, store: ImageBlobStore): SyncManualSession {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace,
                    AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId }
            }
            val sa = session(first, aStore)
            val sb = session(second, bStore)
            assertEquals(SyncManualResult.NOT_ENROLLED, sa.run(false, dir))
            assertTrue(drive.records.isEmpty()); assertTrue(control.records.isEmpty())
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            assertEquals(target.scope.profileId, b.initializeProfileState().profileId)
            assertTrue(b.snapshot(id)!!.collection.hidden)
            assertArrayEquals(bytes, bStore.requireOriginal(hash).readBytes())
            assertEquals("release", SyncJournal(second).binding()!!.namespace)
            b.renameCollection(id, "Shared after join")
            b.setCollectionHidden(id, false)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals("Shared after join", a.snapshot(id)!!.collection.name)
            assertFalse(a.snapshot(id)!!.collection.hidden)
            assertArrayEquals(bytes, aStore.requireOriginal(hash).readBytes())
            a.setCollectionHidden(id, true)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            assertTrue(b.snapshot(id)!!.collection.hidden)
            assertArrayEquals(bytes, bStore.requireOriginal(hash).readBytes())
            sa.disconnectOnline(dir); sb.disconnectOnline(dir)
            val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
            val sc = session(third, cStore)
            assertEquals(SyncManualResult.CURRENT, sc.run(true, dir))
            val c = CollectionRepository(third, images = cStore)
            assertEquals("Shared after join", c.snapshot(id)!!.collection.name)
            assertTrue(c.snapshot(id)!!.collection.hidden)
            assertEquals(1, c.snapshot(id)!!.cards.size)
            assertArrayEquals(bytes, cStore.requireOriginal(hash).readBytes())
        } } } }
    }

    @Test fun manualCompactLostAcceptanceRetainsOfflineEditsAndRetriesPhysicalCleanup() = runBlocking<Unit> {
        withDb { db -> withManualStores { dir, store, _ ->
            val a = CollectionRepository(db, images = store)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields; val draft = Rules.newId()
            val hash = store.stage(draft, byteArrayOf(31, 32, 33).inputStream())
            val card = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Old"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            store.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            val memory = AuthorityMemory(); val dm = DeviceMemory()
            fun session(): Pair<SyncManualSession, SyncPublicationAuthority> {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, memory) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, dm,
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId } to authority
            }
            val (sa, aa) = session(); assertEquals(SyncManualResult.CURRENT, sa.run(true, dir))
            a.deleteCard(card); val report = sa.runReported(false, dir)
            assertEquals(SyncManualResult.CURRENT, report.result)
            val before = aa.current()!!.refs
            control.loseAcceptedSlot = true
            assertTrue(runCatching { sa.retireCurrent(report, dir, minimumCommits = 2) }.isFailure)
            assertEquals(target.scope.epochId, SyncJournal(db).binding()!!.epochId)
            assertTrue(before.all { ref -> (drive.records.keys + control.records.keys).any { it.id == ref.physical.id } })
            control.loseAcceptedSlot = false
            a.renameCollection(id, "Edited after lost response")
            val (retry, owner) = session()
            assertEquals(SyncManualResult.CURRENT, retry.run(false, dir))
            assertEquals("Edited after lost response", a.snapshot(id)!!.collection.name)
            assertNotEquals(target.scope.epochId, SyncJournal(db).binding()!!.epochId)
            assertTrue(runCatching { owner.pruneRetiredMetadata() }.isFailure)
            drive.allowDuplicateCleanup = true; control.allowDuplicateCleanup = true
            assertTrue(owner.pruneRetiredMetadata() > 0); assertEquals(0, owner.pruneRetiredMetadata())
            val retired = owner.current()!!.retired
            val retained = owner.current()!!.refs.filter { it.logicalName == target.imageName(hash) }
            assertTrue(retained.isNotEmpty())
            assertTrue(retained.all { ref -> (drive.records.keys + control.records.keys).any { it.id == ref.physical.id } })
            assertTrue((retired - retained.toSet()).all { ref -> (drive.records.keys + control.records.keys).none { it.id == ref.physical.id } })
            assertEquals(SyncManualResult.CURRENT, retry.run(false, dir))
        } }
    }

    @Test fun manualCompactExpiredReplicaCannotResurrectOldHistoryAndKeepsOfflineEdits() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields; val draft = Rules.newId(); val bytes = byteArrayOf(41, 42, 43)
            val hash = aStore.stage(draft, bytes.inputStream())
            val card = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Old"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }; val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis; allowDuplicateCleanup = true }
            fun session(db: RatingListDatabase, store: ImageBlobStore): Pair<SyncManualSession, SyncPublicationAuthority> {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId } to authority
            }
            val (sa, _) = session(first, aStore); val (sb, ab) = session(second, bStore)
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.renameCollection(id, "Offline edit of expired replica")
            fun advance(days: Long) { devices.serverMillis = requireNotNull(devices.serverMillis) + days * 86_400_000L; control.serverMillis = devices.serverMillis }
            advance(300); assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            advance(66); b.deleteCard(card)
            val report = sb.runReported(false, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            assertEquals(SyncManualResult.CURRENT, sb.retireCurrent(report, dir, minimumCommits = 2)!!.result)
            val expiredId = SyncJournal(first).binding()!!.replicaId
            assertTrue(ab.current()!!.refs.none { it.physical.properties["replica"] == expiredId })
            assertTrue(ab.checkpointCatalog(dir, 1)); ab.pruneControl()
            val current = ab.current()!!.cursor
            assertEquals(SyncManualResult.DEVICE_INACTIVE, sa.run(false, dir))
            assertEquals(current, ab.current()!!.cursor)
            assertEquals("Offline edit of expired replica", a.snapshot(id)!!.collection.name)
            assertArrayEquals(bytes, aStore.requireOriginal(hash).readBytes())
            sa.disconnectOnline(dir)
            assertNull(SyncJournal(first).binding())
            assertEquals("Offline edit of expired replica", a.snapshot(id)!!.collection.name)
            assertEquals(1, a.snapshot(id)!!.cards.size); assertArrayEquals(bytes, aStore.requireOriginal(hash).readBytes())
            assertEquals("Shared", b.snapshot(id)!!.collection.name); assertTrue(b.snapshot(id)!!.cards.isEmpty())
        } } }
    }

    @Test fun manualCatalogCheckpointReopensRetiredGenerationWithOfflineEditsAndTerminalDevices() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withDb { third -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Shared", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val other = seed(a, "Other"); val fields = a.snapshot(id)!!.fields
            val draft = Rules.newId(); val obsolete = byteArrayOf(21, 22, 23); val kept = byteArrayOf(24, 25, 26)
            val oldHash = aStore.stage(draft, obsolete.inputStream()); val keepHash = aStore.stage(draft, kept.inputStream())
            val oldCard = a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Old"), fields.last().id to FieldValue.Images(listOf(oldHash))), imageDraftId = draft)
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Kept"), fields.last().id to FieldValue.Images(listOf(keepHash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }; val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis; allowDuplicateCleanup = true }
            val am = AuthorityMemory(); val bm = AuthorityMemory(); val ad = DeviceMemory(); val bd = DeviceMemory()
            fun session(db: RatingListDatabase, store: ImageBlobStore, memory: AuthorityMemory, dm: DeviceMemory): Pair<SyncManualSession, SyncPublicationAuthority> {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, memory,
                    deviceWitness = { dm.fence()?.authorityWitness }) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, dm,
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId } to authority
            }
            val (sa, aa) = session(first, aStore, am, ad); val (sb, _) = session(second, bStore, bm, bd)
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            a.deleteCard(oldCard)
            val report = sa.runReported(false, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir))
            val oldBinding = SyncJournal(second).binding()!!
            b.renameCollection(other, "Unpublished offline edit")
            assertEquals(SyncManualResult.CURRENT, sa.retireCurrent(report, dir, minimumCommits = 2)!!.result)
            val compact = aa.current()!!; val olderPayloads = compact.records.map { it.action.payload.fileId }.toSet()
            val oldReceipts = compact.refs.filter { it.logicalName.startsWith(deviceRegistryPrefix(target.namespace)) }.map { it.physical.id }.toSet()
            assertTrue(oldReceipts.isNotEmpty()); assertTrue(aa.checkpointCatalog(dir, 1)); assertTrue(aa.pruneControl() > 0)
            assertTrue(control.records.keys.none { it.id in olderPayloads || it.id in oldReceipts })
            assertTrue(compact.records.all { r -> control.records.keys.any { it.id == r.cursor.slotId } })
            val checkpoint = aa.current()!!
            val firstSlot = checkpoint.firstRecord!!.cursor.slotId
            assertTrue(aa.sealCatalog(dir, 1)); assertTrue(aa.pruneControl() > 0)
            assertTrue(aa.current()!!.records.isEmpty())
            assertEquals(setOf(firstSlot), control.records.keys.filter { it.properties["syncSlotRecord"] == "1" }.map { it.id }.toSet())
            val firstCatalogCopy = aa.current()!!.seals.single().seal.catalog.fileId
            // Recreate both authority and registry from the previous durable witnesses.
            val (resumed, ab) = session(second, bStore, bm, bd)
            assertEquals(SyncManualResult.CURRENT, resumed.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals(oldBinding.replicaId, SyncJournal(second).binding()!!.replicaId)
            assertEquals(compact.cursor.target.scope.epochId, SyncJournal(second).binding()!!.epochId)
            assertEquals("Unpublished offline edit", a.snapshot(other)!!.collection.name)
            assertTrue(runCatching { bStore.requireOriginal(oldHash) }.isFailure)
            sa.disconnectOnline(dir); resumed.disconnectOnline(dir)
            assertTrue(ab.checkpointCatalog(dir, 1)); assertTrue(ab.sealCatalog(dir, 1)); assertTrue(ab.pruneControl() > 0)
            assertTrue(control.records.keys.none { it.id == firstCatalogCopy })
            assertEquals(setOf(firstSlot), control.records.keys.filter { it.properties["syncSlotRecord"] == "1" }.map { it.id }.toSet())
            assertNull(SyncJournal(first).binding()); assertNull(SyncJournal(second).binding())
            val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
            val (sc, ac) = session(third, cStore, AuthorityMemory(), DeviceMemory())
            assertEquals(SyncManualResult.CURRENT, sc.run(true, dir))
            val c = CollectionRepository(third, images = cStore)
            assertEquals("Unpublished offline edit", c.snapshot(other)!!.collection.name)
            assertEquals(1, c.snapshot(id)!!.cards.size); assertArrayEquals(kept, cStore.requireOriginal(keepHash).readBytes())
            assertTrue(runCatching { cStore.requireOriginal(oldHash) }.isFailure)
            val current = ac.current()!!
            assertEquals(2, current.seals.size)
            assertTrue(current.records.all { r -> control.records.keys.any { it.id == r.cursor.slotId } })
        } } } }
    }


    @Test fun registryPressureCompactsSingleRootAndReclaimsTerminalRegistrations() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withDb { third -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val id = seed(a, "Shared")
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target).apply { allowDuplicateCleanup = true }
            val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis; allowDuplicateCleanup = true }
            fun session(db: RatingListDatabase, store: ImageBlobStore): Pair<SyncManualSession, SyncPublicationAuthority> {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId } to authority
            }
            val (sa, aa) = session(first, aStore); val (sb, _) = session(second, bStore)
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            val terminal = SyncJournal(second).binding()!!.replicaId
            sb.disconnectOnline(dir)
            val report = sa.runReported(false, dir); assertEquals(SyncManualResult.CURRENT, report.result)
            assertEquals(1, SyncJournal(first).read()!!.commits.size)
            val before = aa.current()!!
            val retired = before.refs.filter { it.physical.properties["replica"] == terminal }.map { it.physical.id }.toSet()
            assertTrue(retired.isNotEmpty())
            assertNull(sa.retireCurrent(report, dir))
            assertEquals(SyncManualResult.CURRENT, sa.retireCurrent(report, dir, minimumRegistryDevices = 2)!!.result)
            val after = aa.current()!!
            assertNotEquals(before.cursor.target.scope, after.cursor.target.scope)
            assertTrue(after.refs.none { it.physical.properties["replica"] == terminal })
            assertEquals("Shared", a.snapshot(id)!!.collection.name)
            assertTrue(aa.checkpointCatalog(dir, 1)); aa.pruneControl()
            assertTrue(control.records.keys.none { it.id in retired })
            sa.disconnectOnline(dir)
            val cStore = ImageBlobStore(File(dir, "c-originals"), File(dir, "c-drafts")) { }
            val (sc, _) = session(third, cStore)
            assertEquals(SyncManualResult.CURRENT, sc.run(true, dir))
            assertEquals("Shared", CollectionRepository(third, images = cStore).snapshot(id)!!.collection.name)
        } } } }
    }

    @Test fun manualFastPollUsesFreshInventoryAndNoMediaReadsThenReceivesNewContent() = runBlocking<Unit> {
        withDb { first -> withDb { second -> withManualStores { dir, aStore, bStore ->
            val a = CollectionRepository(first, images = aStore); val b = CollectionRepository(second, images = bStore)
            val id = a.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Image", FieldType.IMAGES)))
            val fields = a.snapshot(id)!!.fields
            val draft = Rules.newId(); val bytes = byteArrayOf(21, 22, 23); val hash = aStore.stage(draft, bytes.inputStream())
            a.createCard(id, mapOf(fields.first().id to FieldValue.Text("Film"), fields.last().id to FieldValue.Images(listOf(hash))), imageDraftId = draft)
            aStore.discard(draft)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(a.initializeProfileState().profileId))
            val drive = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            var inventories = 0; var clockCalls = 0
            fun session(db: RatingListDatabase, store: ImageBlobStore): SyncManualSession {
                val authority = SyncPublicationAuthority(drive, devices, control, target.accountId, target.namespace, AuthorityMemory(),
                    inventoryTogether = {
                        inventories++
                        drive.records.keys.toList() + devices.records.keys + control.records.keys
                    }) { target.accountId }
                val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                    { clockCalls++; requireNotNull(devices.serverMillis) }) { target.accountId }
                return SyncManualSession(db, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId }
            }
            val sa = session(first, aStore); val sb = session(second, bStore)
            assertEquals(SyncManualResult.CURRENT, sa.run(true, dir)); assertEquals(SyncManualResult.CURRENT, sb.run(true, dir))
            // Observe the other device's last acknowledgement before measuring a stable poll.
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            val before = SyncJournal(first).read()!!
            val previousFiles = control.records.keys.toSet()
            val counts = listOf(inventories, clockCalls, control.lookupCalls, drive.mediaReads + control.mediaReads + devices.mediaReads,
                drive.listCalls + control.listCalls + devices.listCalls)
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            val after = listOf(inventories, clockCalls, control.lookupCalls, drive.mediaReads + control.mediaReads + devices.mediaReads,
                drive.listCalls + control.listCalls + devices.listCalls)
            val delta = after.zip(counts) { x, y -> x - y }
            println("Fast idle poll [combined inventory, clock, direct lookup, media reads, separate inventories]: $delta")
            // The directory reservation adds one exact lookup, even on an unchanged poll.
            assertEquals(listOf(1, 1, 2, 0, 0), delta)
            assertEquals(before, SyncJournal(first).read()); assertEquals(previousFiles, control.records.keys.toSet())
            b.renameCollection(id, "Edited on B")
            assertEquals(SyncManualResult.CURRENT, sb.run(false, dir)); assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertEquals("Edited on B", a.snapshot(id)!!.collection.name)
            // Unchanged remote history cannot hide a missing local original.
            assertTrue(aStore.requireOriginal(hash).delete())
            assertEquals(SyncManualResult.CURRENT, sa.run(false, dir))
            assertArrayEquals(bytes, aStore.requireOriginal(hash).readBytes())
            // A warm cache must not mask missing accepted content or its fence.
            val rootFile = drive.records.keys.single { it.name.contains("-commit-") }
            drive.records.remove(rootFile)
            assertEquals(SyncManualResult.RECOVERY_REQUIRED, sa.run(false, dir))
            assertEquals("Edited on B", a.snapshot(id)!!.collection.name)
        } } }
    }

    @Test fun manualFastPollStillRenewsAndRejectsExpiredRegistration() = runBlocking<Unit> {
        withDb { first -> withManualStores { dir, store, _ ->
            val repo = CollectionRepository(first, images = store); seed(repo)
            val target = SyncRemoteTarget("synthetic-account", "debug", manualSyncOrigin(repo.initializeProfileState().profileId))
            val data = ReadDrive(target); val devices = ReadDrive(target).apply { serverMillis = 1_800_000_000_000L }
            val control = ReadDrive(target, "control-").apply { serverMillis = devices.serverMillis }
            val authority = SyncPublicationAuthority(data, devices, control, target.accountId, target.namespace, AuthorityMemory()) { target.accountId }
            val registry = SyncDeviceRegistry(authority.registryFiles, target.accountId, target.namespace, DeviceMemory(),
                { requireNotNull(devices.serverMillis) }) { target.accountId }
            val session = SyncManualSession(first, store, authority.dataFiles, target.accountId, target.namespace, registry, authority) { target.accountId }
            assertEquals(SyncManualResult.CURRENT, session.run(true, dir))
            val initial = authority.current()!!.cursor.sequence
            devices.serverMillis = devices.serverMillis!! + SyncDeviceRegistry.DAY_MS
            control.serverMillis = devices.serverMillis
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            val renewed = authority.current()!!.cursor.sequence
            assertTrue(renewed > initial)
            assertEquals(SyncManualResult.CURRENT, session.run(false, dir))
            assertEquals(renewed, authority.current()!!.cursor.sequence)
            devices.serverMillis = devices.serverMillis!! + SyncDeviceRegistry.EXPIRY_MS
            control.serverMillis = devices.serverMillis
            assertEquals(SyncManualResult.DEVICE_INACTIVE, session.run(false, dir))
            assertEquals(renewed, authority.current()!!.cursor.sequence)
            assertNotNull(SyncJournal(first).binding())
        } }
    }
}
