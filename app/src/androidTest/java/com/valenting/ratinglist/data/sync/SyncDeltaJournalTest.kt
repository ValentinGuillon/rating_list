package com.valenting.ratinglist.data.sync

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valenting.ratinglist.data.local.*
import com.valenting.ratinglist.domain.CollectionRules as Rules
import com.valenting.ratinglist.domain.FieldDraft
import com.valenting.ratinglist.domain.FieldType
import com.valenting.ratinglist.domain.FieldValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncDeltaJournalTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun open(name: String) = Room.databaseBuilder(context, RatingListDatabase::class.java, name)
        .addMigrations(MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21).build()
    private suspend fun <T> withOpen(name: String, block: suspend (RatingListDatabase) -> T): T {
        val db = open(name)
        return try { block(db) } finally { db.close() }
    }
    private suspend fun withDb(block: suspend (RatingListDatabase) -> Unit) {
        val name = "sync-delta-${Rules.newId()}.db"
        try { withOpen(name, block) } finally { context.deleteDatabase(name) }
    }
    private suspend fun seed(db: RatingListDatabase): Pair<String, SyncJournalSnapshot> {
        val repo = CollectionRepository(db)
        val id = repo.createCollection("Films", listOf(FieldDraft("Title", FieldType.TEXT, isPrimary = true), FieldDraft("Notes", FieldType.LONG_TEXT)))
        val fields = requireNotNull(repo.snapshot(id)).fields
        repo.createCard(id, mapOf(fields.first { it.isPrimary }.id to FieldValue.Text("Title"),
            fields.first { !it.isPrimary }.id to FieldValue.Text("Été\n漢字😀\n".repeat(15_000))))
        return id to SyncJournal(db).enrollLocal("synthetic-account", "debug", repo.initializeProfileState().head)
    }
    private fun renamed(content: SyncContent, name: String) = SyncContent.capture(content.collections.map { s ->
        s.copy(collection = s.collection.copy(name = name, nameKey = Rules.nameKey(name)))
    })
    private suspend fun payload(db: RatingListDatabase, hash: String): ByteArray = db.syncJournalDao().chunks(hash, 300)
        .fold(java.io.ByteArrayOutputStream()) { out, row -> out.apply { write(row.payload) } }.toByteArray()

    @Test fun smallEditsUseDeltasWithPeriodicFullCheckpointsAndSurviveReopen() = runBlocking<Unit> {
        val name = "sync-delta-reopen-${Rules.newId()}.db"
        try {
            val expected = withOpen(name) { db ->
                val (id, root) = seed(db)
                val repo = CollectionRepository(db)
                val hashes = mutableListOf(root.applied.content.fingerprint)
                repeat(SyncJournal.MAX_DELTA_DEPTH + 2) { i ->
                    repo.renameCollection(id, "Films $i")
                    hashes += requireNotNull(SyncJournal(db).read()).applied.content.fingerprint
                }
                val dao = db.syncJournalDao()
                val sizes = dao.contents(100).associate { it.contentHash to it.byteCount }
                assertEquals(hashes.size, sizes.size)
                assertNull(SyncContentCodec.deltaBase(payload(db, hashes.first())))
                for (i in 1..SyncJournal.MAX_DELTA_DEPTH) {
                    assertEquals(hashes[i-1], SyncContentCodec.deltaBase(payload(db, hashes[i])))
                    assertTrue(sizes.getValue(hashes[i]) < 512)
                }
                val checkpoint = SyncJournal.MAX_DELTA_DEPTH + 1
                assertNull(SyncContentCodec.deltaBase(payload(db, hashes[checkpoint])))
                assertEquals(hashes[checkpoint], SyncContentCodec.deltaBase(payload(db, hashes[checkpoint+1])))
                val journal = requireNotNull(SyncJournal(db).read())
                val fullTotal = journal.commits.sumOf { SyncContentCodec.encodedSize(it.content).toLong() }
                val storedTotal = sizes.values.sumOf { it.toLong() }
                assertTrue(storedTotal < fullTotal / 5)
                assertEquals(hashes.size, journal.pendingIds.size)
                assertEquals(root.applied, journal.commits.single { it.id == root.applied.id })
                // Force a valid delta where a full checkpoint must exist. A
                // checksum and correct reconstructed fingerprint alone must
                // not permit an arbitrarily deep dependency chain.
                val byHash = journal.commits.associate { it.content.fingerprint to it.content }
                val checkpointHash = hashes[checkpoint]
                val checkpointBytes = payload(db, checkpointHash)
                replacePayload(db, checkpointHash, SyncContentCodec.encodeDelta(byHash.getValue(hashes[checkpoint-1]), byHash.getValue(checkpointHash)))
                assertTrue(runCatching { SyncJournal(db).read() }.exceptionOrNull() is SyncJournalLimit)
                replacePayload(db, checkpointHash, checkpointBytes)
                assertEquals(journal, SyncJournal(db).read())
                journal
            }
            withOpen(name) { db ->
                assertEquals(expected, SyncJournal(db).read())
                assertEquals("Films ${SyncJournal.MAX_DELTA_DEPTH+1}", expected.applied.content.collections.single().collection.name)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun unorderedObservationBatchUsesCausalParentsAndAppliesExactContent() = runBlocking<Unit> { withDb { db ->
        val (_, root) = seed(db)
        val scope = SyncScope(root.enrollment.profileId, root.enrollment.epochId)
        val a = SyncCommit.create(scope, listOf(root.applied.id), renamed(root.applied.content, "A"))
        val b = SyncCommit.create(scope, listOf(a.id), renamed(a.content, "B"))
        val journal = SyncJournal(db)
        val observed = journal.observeVerified(root.enrollment, listOf(b, a, root.applied, b))
        assertEquals(root.applied.content.fingerprint, SyncContentCodec.deltaBase(payload(db, a.content.fingerprint)))
        assertEquals(a.content.fingerprint, SyncContentCodec.deltaBase(payload(db, b.content.fingerprint)))
        assertTrue(observed.pendingIds.isEmpty())
        assertEquals(b, (observed.plan as SyncPlan.Ready).commit)
        assertEquals(root.applied, observed.applied)
        val applied = CollectionRepository(db).applySyncReady(observed.enrollment, b.id)
        assertEquals(b, applied.applied)
        assertEquals(applied, journal.read())
    } }

    private suspend fun replacePayload(db: RatingListDatabase, hash: String, bytes: ByteArray) = db.withTransaction {
        // Tests rewrite only the storage encoding, with the original content
        // identity retained. Valid full v1 and deliberately invalid delta cases.
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DELETE FROM sync_chunks WHERE contentHash = ?", arrayOf<Any?>(hash))
        sql.execSQL("UPDATE sync_contents SET byteCount = ?, payloadHash = ? WHERE contentHash = ?", arrayOf<Any?>(bytes.size, syncBytesHash(bytes), hash))
        var offset = 0; var part = 0
        while (offset < bytes.size) {
            val end = minOf(offset + SyncJournal.CHUNK_BYTES, bytes.size)
            db.syncJournalDao().insertChunk(SyncChunkRow(hash, part++, bytes.copyOfRange(offset, end)))
            offset = end
        }
    }

    @Test fun existingFullV1SnapshotsRemainReadableBesideNewDeltas() = runBlocking<Unit> { withDb { db ->
        val (id, root) = seed(db)
        val repo = CollectionRepository(db)
        repo.renameCollection(id, "Old encoding")
        val prior = requireNotNull(SyncJournal(db).read())
        replacePayload(db, prior.applied.content.fingerprint, SyncContentCodec.encode(prior.applied.content))
        assertNull(SyncContentCodec.deltaBase(payload(db, prior.applied.content.fingerprint)))
        assertEquals(prior, SyncJournal(db).read())
        repo.renameCollection(id, "New encoding")
        val next = requireNotNull(SyncJournal(db).read())
        assertEquals(prior.applied.content.fingerprint, SyncContentCodec.deltaBase(payload(db, next.applied.content.fingerprint)))
        assertEquals(root.applied, next.commits.single { it.id == root.applied.id })
        assertEquals(3, next.pendingIds.size)
    } }

    @Test fun missingCyclicAndWrongDeltaResultsFailClosedEvenWithValidPayloadHashes() = runBlocking<Unit> { withDb { db ->
        val (id, root) = seed(db)
        val repo = CollectionRepository(db)
        repo.renameCollection(id, "Changed")
        val expected = requireNotNull(SyncJournal(db).read())
        val head = repo.initializeProfileState()
        val hash = expected.applied.content.fingerprint
        val original = payload(db, hash)
        assertEquals(root.applied.content.fingerprint, SyncContentCodec.deltaBase(original))
        // Exact base header starts after magic, version and length.
        fun withBase(base: String) = original.copyOf().apply { base.toByteArray(Charsets.UTF_8).copyInto(this, 12) }
        val wrongResult = SyncContentCodec.encodeDelta(root.applied.content, renamed(root.applied.content, "Incorrect result"))
        for (bad in listOf(withBase("f".repeat(64)), withBase(hash), wrongResult)) {
            replacePayload(db, hash, bad)
            assertTrue(runCatching { SyncJournal(db).read() }.isFailure)
            assertTrue(runCatching { repo.renameCollection(id, "Must not commit") }.isFailure)
            assertEquals(head, repo.initializeProfileState())
            assertEquals("Changed", requireNotNull(repo.snapshot(id)).collection.name)
            replacePayload(db, hash, original)
            assertEquals(expected, SyncJournal(db).read())
        }
    } }

    @Test fun physicalCompactionKeepsExactSnapshotsDependenciesAndProfileHeadAcrossReopen() = runBlocking<Unit> {
        val name = "sync-packed-reopen-${Rules.newId()}.db"
        try {
            val expected = withOpen(name) { db ->
                val (id, root) = seed(db); val repo = CollectionRepository(db); val journal = SyncJournal(db)
                repo.renameCollection(id, "Small raw delta")
                val snap = requireNotNull(repo.snapshot(id)); val notes = snap.fields.single { it.type == "LONG_TEXT" }
                repo.updateCard(snap.cards.single().id, mapOf(notes.id to FieldValue.Text("Different large note\n".repeat(15000))))
                val before = requireNotNull(journal.read()); val head = repo.initializeProfileState()
                val rows = db.syncJournalDao().contents(100)
                val raw = rows.associate { it.contentHash to payload(db, it.contentHash) }
                assertTrue(runCatching { journal.compactRetainedStorage(root.enrollment) }.exceptionOrNull() is SyncJournalStale)
                val compact = journal.compactRetainedStorage(before.enrollment)
                assertEquals(rows.sumOf { it.byteCount.toLong() }, compact.beforeBytes)
                assertTrue(compact.afterBytes < compact.beforeBytes / 10)
                assertEquals(2, compact.rewrittenContents)
                for ((hash, bytes) in raw) assertTrue(bytes.contentEquals(SyncJournalPayload.unpack(payload(db, hash), bytes.size.toLong())))
                assertEquals(before, journal.read()); assertEquals(head, repo.initializeProfileState())
                val again = journal.compactRetainedStorage(before.enrollment)
                assertEquals(SyncStorageCompaction(compact.afterBytes, compact.afterBytes, 0), again)
                before to head
            }
            withOpen(name) { db ->
                val repo = CollectionRepository(db); val journal = SyncJournal(db)
                assertEquals(expected.first, journal.read()); assertEquals(expected.second, repo.initializeProfileState())
                val id = expected.first.applied.content.collections.single().collection.id
                repo.renameCollection(id, "New edit after compaction")
                val edited = requireNotNull(journal.read())
                assertEquals(listOf(expected.first.applied.id), edited.applied.parents)
                assertTrue(edited.pendingIds.containsAll(expected.first.pendingIds))
                assertEquals(edited, journal.read())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun failedSecondPhysicalRewriteRollsBackEveryChunkAndContentRow() = runBlocking<Unit> { withDb { db ->
        val (id, _) = seed(db); val repo = CollectionRepository(db); val journal = SyncJournal(db)
        val snap = requireNotNull(repo.snapshot(id)); val notes = snap.fields.single { it.type == "LONG_TEXT" }
        repo.updateCard(snap.cards.single().id, mapOf(notes.id to FieldValue.Text("Another large note\n".repeat(15000))))
        val before = requireNotNull(journal.read()); val head = repo.initializeProfileState(); val dao = db.syncJournalDao()
        val rows = dao.contents(100); assertEquals(2, rows.size)
        val raw = rows.associate { it.contentHash to payload(db, it.contentHash) }
        val last = rows.last().contentHash
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("CREATE TRIGGER reject_compaction BEFORE UPDATE ON sync_contents WHEN NEW.contentHash = '$last' BEGIN SELECT RAISE(ABORT, 'forced compaction failure'); END")
        try { assertTrue(runCatching { journal.compactRetainedStorage(before.enrollment) }.isFailure) }
        finally { sqlite.execSQL("DROP TRIGGER reject_compaction") }
        assertEquals(rows, dao.contents(100))
        for ((hash, bytes) in raw) assertTrue(bytes.contentEquals(payload(db, hash)))
        assertEquals(before, journal.read()); assertEquals(head, repo.initializeProfileState())
        assertEquals(2, journal.compactRetainedStorage(before.enrollment).rewrittenContents)
        assertEquals(before, journal.read())
    } }

    @Test fun corruptedCompressedPayloadAndForgedDecodedContentCannotAuthorizeRewritesOrEdits() = runBlocking<Unit> { withDb { db ->
        val (id, before) = seed(db); val repo = CollectionRepository(db); val journal = SyncJournal(db)
        val head = repo.initializeProfileState(); val hash = before.applied.content.fingerprint
        assertEquals(1, journal.compactRetainedStorage(before.enrollment).rewrittenContents)
        val good = payload(db, hash)
        val corrupt = good.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        val wrongContent = SyncJournalPayload.pack(SyncContentCodec.encode(renamed(before.applied.content, "Forged content")))
        for (bad in listOf(corrupt, wrongContent)) {
            replacePayload(db, hash, bad) // recompute the physical hash as well
            assertTrue(runCatching { journal.read() }.isFailure)
            assertTrue(runCatching { journal.compactRetainedStorage(before.enrollment) }.isFailure)
            assertTrue(runCatching { repo.renameCollection(id, "Must not commit") }.isFailure)
            assertTrue(bad.contentEquals(payload(db, hash))); assertEquals(head, repo.initializeProfileState())
            assertEquals("Films", requireNotNull(repo.snapshot(id)).collection.name)
            replacePayload(db, hash, good)
            assertEquals(before, journal.read())
        }
    } }

}
