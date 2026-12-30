package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.data.local.FieldValueEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class SyncRemoteArchiveTest {
    private val scope = SyncScope(syncId(1), syncId(2))
    private val target = SyncRemoteTarget("account-A", "debug", scope)
    private val fixture = syncCollection()
    private val root = SyncCommit.create(scope, emptyList(), shared(fixture))
    private fun child(content: SyncContent) = SyncCommit.create(scope, listOf(root.id), content)

    private class FakeDrive : CloudFiles {
        private val records = linkedMapOf<String, Pair<CloudFile, ByteArray>>()
        private val ids = AtomicInteger()
        val listCount = AtomicInteger()
        val uploads = mutableListOf<String>()
        val reads = mutableListOf<String>()
        var omitChecksums = false
        var failAfterName: String? = null
        var failBeforeName: String? = null
        var cancelReadName: String? = null
        var hide: (CloudFile) -> Boolean = { false }
        var afterList: suspend (Int) -> Unit = { }
        var beforeCreate: suspend (String) -> Unit = { }
        var afterCreate: suspend (String) -> Unit = { }
        var failList = false
        override suspend fun list(): List<CloudFile> {
            if (failList) throw IOException("Incomplete listing")
            val snapshot = synchronized(this) { records.values.map { it.first }.filterNot(hide).reversed() }
            afterList(listCount.incrementAndGet())
            return snapshot
        }
        @Synchronized fun add(name: String, bytes: ByteArray, properties: Map<String, String> = mapOf("syncWire" to "1", "hash" to syncBytesHash(bytes))): CloudFile {
            val file = CloudFile("file-${ids.incrementAndGet()}", name, bytes.size.toLong(),
                syncBytesHash(bytes).takeUnless { omitChecksums }, properties)
            records[file.id] = file to bytes.copyOf()
            return file
        }
        @Synchronized fun replace(file: CloudFile, bytes: ByteArray) { records[file.id] = file to bytes.copyOf() }
        @Synchronized fun remove(name: String) { records.entries.removeAll { it.value.first.name == name } }
        @Synchronized fun names(): List<String> = records.values.map { it.first.name }
        @Synchronized fun bytes(name: String): ByteArray = records.values.first { it.first.name == name }.second.copyOf()
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            beforeCreate(name)
            if (name == failBeforeName) throw IOException("Failed before create")
            val saved = synchronized(this) { add(name, file.readBytes(), properties).also { uploads += name } }
            afterCreate(name)
            if (name == failAfterName) throw IOException("Lost response after create")
            return saved
        }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            val bytes = synchronized(this) {
                val record = requireNotNull(records[id])
                if (record.first.name == cancelReadName) throw CancellationException("Cancelled read")
                reads += record.first.name
                record.second.copyOf()
            }
            return bytes.inputStream().use(read)
        }
        override suspend fun delete(id: String): Unit = error("Synchronization must never delete a remote file")
    }

    private suspend fun archive(fake: FakeDrive, t: SyncRemoteTarget = target) = SyncRemoteArchive.open(t, t.namespace, fake) { t.accountId }
    private suspend fun withDirectory(block: suspend (File, ImageBlobStore) -> Unit) {
        val dir = Files.createTempDirectory("rating-list-sync-test").toFile()
        try { block(dir, ImageBlobStore(File(dir, "originals"), File(dir, "drafts")) { }) }
        finally { dir.deleteRecursively() }
    }
    private suspend fun SyncRemoteArchive.send(dir: File, history: List<SyncCommit>, required: Set<String> = emptySet()) =
        publish(history, required, dir) { File(dir, it) }.let {
            assertEquals(target, it.target)
            assertEquals(history.map { commit -> commit.id }.toSet(), it.verifiedLocalIds)
            it.commits
        }
    private suspend fun SyncRemoteArchive.get(store: ImageBlobStore, required: Set<String> = emptySet()): List<SyncCommit> {
        val result = receive(required, store)
        try { assertEquals(target.scope, result.target.scope); return result.commits }
        finally { store.discard(result.draftId) }
    }

    @Test fun concurrentOfflineBranchesAndSimultaneousPublicationConverge() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val a = archive(fake); val b = archive(fake)
        a.send(dir, listOf(root))
        val left = child(shared(fixture.rename("Renamed")))
        val right = child(shared(fixture.text(fixture.fields.last().id, "Different notes")))
        val start = fake.listCount.get()
        val gate = CompletableDeferred<Unit>(); val arrived = AtomicInteger()
        fake.afterList = { n -> if (n <= start + 2) { if (arrived.incrementAndGet() == 2) gate.complete(Unit); withTimeout(10_000) { gate.await() } } }
        coroutineScope {
            val one = async { a.send(dir, listOf(root, left), setOf(root.id)) }
            val two = async { b.send(dir, listOf(root, right), setOf(root.id)) }
            one.await(); two.await()
        }
        fake.afterList = { }
        val observed = b.get(store, setOf(root.id))
        assertEquals(setOf(root.id, left.id, right.id), observed.map { it.id }.toSet())
        val merge = (SyncHistory.plan(scope, observed) as SyncPlan.Ready).commit
        assertEquals(shared(fixture.rename("Renamed").text(fixture.fields.last().id, "Different notes")), merge.content)
        a.send(dir, observed + merge, observed.map { it.id }.toSet())
        assertEquals(merge, (SyncHistory.plan(scope, b.get(store)) as SyncPlan.Ready).commit)
        assertEquals(4, fake.uploads.size)
    } }

    @Test fun simultaneousIdenticalCommitsCanCreatePhysicalDuplicatesButOneLogicalCommit() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val a = archive(fake); val b = archive(fake)
        val gate = CompletableDeferred<Unit>(); val arrived = AtomicInteger()
        fake.afterList = { n -> if (n <= 2) { if (arrived.incrementAndGet() == 2) gate.complete(Unit); withTimeout(10_000) { gate.await() } } }
        coroutineScope {
            val one = async { a.send(dir, listOf(root)) }; val two = async { b.send(dir, listOf(root)) }
            one.await(); two.await()
        }
        fake.afterList = { }
        assertEquals(2, fake.names().count { it == target.commitName(root.id) })
        assertEquals(listOf(root), a.get(store))
        a.send(dir, listOf(root), setOf(root.id))
        assertEquals(2, fake.uploads.size)
    } }

    @Test fun conflictingBranchesRemainAvailableWithoutTransportChoosingWinner() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        val a = child(shared(fixture.rename("A"))); val b = child(shared(fixture.rename("B")))
        remote.send(dir, listOf(root, a)); remote.send(dir, listOf(root, b), setOf(root.id))
        val seen = remote.get(store, setOf(a.id, b.id))
        val conflict = SyncHistory.plan(scope, seen) as SyncPlan.Conflict
        assertEquals(setOf(a, b), conflict.tips.toSet())
        assertEquals(3, fake.uploads.size)
    } }

    @Test fun lostUploadResponseIsNotReceiptAndRetryReusesVerifiedBytes() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        fake.failAfterName = target.commitName(root.id)
        assertTrue(runCatching { remote.send(dir, listOf(root)) }.isFailure)
        assertEquals(1, fake.uploads.size)
        fake.failAfterName = null
        assertEquals(listOf(root), remote.send(dir, listOf(root)))
        assertEquals(listOf(root), remote.get(store))
        assertEquals(1, fake.uploads.size)
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("sync-wire-") })
    } }

    @Test fun listingCannotHideKnownRemoteCommitOrParentOrBeTreatedAsEmptyOnFailure() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake); val edit = child(shared(fixture.rename("Changed")))
        remote.send(dir, listOf(root, edit))
        fake.hide = { it.name == target.commitName(root.id) }
        assertTrue(runCatching { remote.get(store) }.exceptionOrNull() is SyncRemoteHistoryBlocked)
        fake.hide = { it.name == target.commitName(edit.id) }
        assertTrue(runCatching { remote.get(store, setOf(edit.id)) }.exceptionOrNull() is SyncRemoteHistoryBlocked)
        assertTrue(runCatching { remote.send(dir, listOf(root, edit), setOf(edit.id)) }.isFailure)
        fake.failList = true
        assertTrue(runCatching { remote.get(store) }.isFailure)
        assertEquals(2, fake.uploads.size)
    } }

    @Test fun successfulCreateWithoutVisibleFinalListingIsNotReceipt() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val remote = archive(fake)
        fake.afterList = { n -> if (n == 1) fake.hide = { it.name == target.commitName(root.id) } }
        assertTrue(runCatching { remote.send(dir, listOf(root)) }.isFailure)
        assertEquals(1, fake.uploads.size)
        fake.afterList = { }; fake.hide = { false }
        assertEquals(listOf(root), remote.send(dir, listOf(root)))
        assertEquals(1, fake.uploads.size)
    } }

    @Test fun wrongAccountOrVariantRejectBeforeAnyFileAccessAndOtherScopesRemainSeparate() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive()
        assertTrue(runCatching { SyncRemoteArchive.open(target, "release", fake) { target.accountId } }.isFailure)
        assertTrue(runCatching { SyncRemoteArchive.open(target, "debug", fake) { "account-B" } }.isFailure)
        assertEquals(0, fake.listCount.get())
        val otherScope = SyncScope(scope.profileId, syncId(99))
        val other = target.copy(scope = otherScope)
        val otherRoot = SyncCommit.create(otherScope, emptyList(), root.content)
        archive(fake, other).send(dir, listOf(otherRoot))
        archive(fake, target.copy(namespace = "release")).send(dir, listOf(root))
        fake.add("rating-list-v1-debug-backup-legacy.json", byteArrayOf(1, 2, 3))
        val remote = archive(fake)
        assertTrue(remote.get(store).isEmpty())
        remote.send(dir, listOf(root))
        assertEquals(listOf(root), remote.get(store))
        assertEquals(4, fake.names().size)
        // Valid bytes of a different epoch under this epoch's claimed name.
        fake.add(target.commitName(otherRoot.id), SyncWireCommit.encode(otherRoot, emptyMap()))
        assertTrue(runCatching { remote.get(store) }.isFailure)
    } }

    @Test fun malformedOrInconsistentDuplicateIsRejectedEvenWithRecomputedPhysicalHash() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        remote.send(dir, listOf(root))
        val name = target.commitName(root.id)
        fake.add(name, fake.bytes(name))
        assertEquals(listOf(root), remote.get(store))
        val other = SyncCommit.create(scope, emptyList(), shared(fixture.rename("Wrong")))
        fake.add(name, SyncWireCommit.encode(other, emptyMap()))
        assertTrue(runCatching { remote.get(store) }.isFailure)
        assertEquals(1, fake.uploads.size)
    } }

    @Test fun forgedMergeIsRejectedEvenWhenWireIdentityAndChecksumAreCorrect() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        val a = child(shared(fixture.rename("A"))); val b = child(shared(fixture.text(fixture.fields.last().id, "B")))
        remote.send(dir, listOf(root, a, b))
        val forged = SyncCommit.create(scope, listOf(a.id, b.id), a.content)
        val bytes = SyncWireCommit.encode(forged, listOf(root, a, b).associateBy { it.id })
        fake.add(target.commitName(forged.id), bytes)
        val blocked = runCatching { remote.get(store) }.exceptionOrNull() as SyncRemoteHistoryBlocked
        assertEquals(SyncBlock.INVALID_MERGE, blocked.reason)
    } }

    private fun imageRoot(dir: File, vararg originals: ByteArray): SyncCommit {
        val hashes = originals.map { bytes -> syncBytesHash(bytes).also { File(dir, it).writeBytes(bytes) } }
        val field = fixture.fields.last().copy(type = "IMAGES")
        val content = shared(fixture.copy(fields = listOf(fixture.fields.first(), field), values = listOf(fixture.values.first(),
            FieldValueEntity(fixture.cards.single().id, field.id, fixture.collection.id, textValue = hashes.joinToString(",")))))
        return SyncCommit.create(scope, emptyList(), content)
    }

    @Test fun imagesPrecedeCommitAndLocalOriginalsAreReusedAcrossReceives() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        val commit = imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        val hashes = commit.content.imageHashes.sorted()
        remote.send(dir, listOf(commit))
        assertEquals(hashes.map(target::imageName) + target.commitName(commit.id), fake.uploads)
        val first = remote.receive(emptySet(), store)
        assertEquals(hashes.toSet(), first.stagedHashes)
        for (hash in hashes) {
            assertNull(store.find(hash))
            assertTrue(File(dir, hash).readBytes().contentEquals(requireNotNull(store.find(hash, first.draftId)).readBytes()))
        }
        store.exclusive { store.install(hashes.toSet(), first.draftId) }; store.discard(first.draftId)
        fake.reads.clear()
        val second = remote.receive(setOf(commit.id), store)
        assertTrue(second.stagedHashes.isEmpty())
        assertTrue(fake.reads.none { it in hashes.map(target::imageName) })
        store.discard(second.draftId)
        // An older image stays protected after the referencing value is cleared.
        val changed = SyncCommit.create(scope, listOf(commit.id), shared(commit.content.collections.single().copy(values = listOf(fixture.values.first()))))
        remote.send(dir, listOf(commit, changed), setOf(commit.id))
        assertEquals(2, fake.uploads.count { it.contains("image-") })
        assertEquals(setOf(commit, changed), remote.get(store).toSet())
    } }

    @Test fun missingOrCorruptOriginalPreventsObservationAndFailedStageDiscardsOnlyItsDraft() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val remote = archive(fake); val commit = imageRoot(dir, byteArrayOf(1, 2), byteArrayOf(3, 4))
        remote.send(dir, listOf(commit))
        val badHash = commit.content.imageHashes.sorted().last()
        val name = target.imageName(badHash)
        val file = fake.list().single { it.name == name }
        fake.replace(file, byteArrayOf(0, 0))
        assertTrue(runCatching { remote.receive(emptySet(), store) }.isFailure)
        assertTrue(File(dir, "drafts").listFiles().orEmpty().isEmpty())
        assertTrue(commit.content.imageHashes.all { store.find(it) == null })
        fake.remove(name)
        assertTrue(runCatching { remote.receive(emptySet(), store) }.isFailure)
    } }

    @Test fun missingLocalImageFailsBeforeAnyUploadAndInterruptedManifestRetryReusesBlob() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val remote = archive(fake); val original = byteArrayOf(7, 8, 9); val commit = imageRoot(dir, original)
        val hash = commit.content.imageHashes.single()
        File(dir, hash).delete()
        assertTrue(runCatching { remote.send(dir, listOf(commit)) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        File(dir, hash).writeBytes(original)
        fake.failBeforeName = target.commitName(commit.id)
        assertTrue(runCatching { remote.send(dir, listOf(commit)) }.isFailure)
        assertEquals(listOf(target.imageName(hash)), fake.uploads)
        assertTrue(remote.get(store).isEmpty())
        fake.failBeforeName = null
        remote.send(dir, listOf(commit))
        assertEquals(listOf(target.imageName(hash), target.commitName(commit.id)), fake.uploads)
        val downloaded = remote.receive(emptySet(), store)
        assertTrue(original.contentEquals(requireNotNull(store.find(hash, downloaded.draftId)).readBytes()))
        store.discard(downloaded.draftId)
    } }

    @Test fun absentServerChecksumReadsBackExistingImageAndCorruptLocalOriginalIsOnlyStaged() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val remote = archive(fake); val bytes = byteArrayOf(21, 22, 23); val commit = imageRoot(dir, bytes)
        val hash = commit.content.imageHashes.single()
        remote.send(dir, listOf(commit))
        val first = remote.receive(emptySet(), store)
        store.exclusive { store.install(first.stagedHashes, first.draftId) }; store.discard(first.draftId)
        fake.reads.clear()
        val second = remote.receive(setOf(commit.id), store)
        assertTrue(second.stagedHashes.isEmpty())
        assertTrue(target.imageName(hash) in fake.reads)
        store.discard(second.draftId)
        val original = requireNotNull(store.find(hash))
        original.writeBytes(byteArrayOf(0, 0, 0))
        val repair = remote.receive(setOf(commit.id), store)
        assertEquals(setOf(hash), repair.stagedHashes)
        // Network preparation is not allowed to install/replace the live file.
        assertTrue(byteArrayOf(0, 0, 0).contentEquals(original.readBytes()))
        store.exclusive { store.install(repair.stagedHashes, repair.draftId) }
        assertTrue(bytes.contentEquals(original.readBytes()))
        store.discard(repair.draftId)
    } }

    @Test fun cancelledImageReadCleansOnlyItsOwnUncommittedDraft() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        val commit = imageRoot(dir, byteArrayOf(10, 11), byteArrayOf(12, 13))
        remote.send(dir, listOf(commit))
        val otherDraft = syncId(1000)
        val otherHash = store.stage(otherDraft, byteArrayOf(1, 0, 1).inputStream())
        fake.cancelReadName = target.imageName(commit.content.imageHashes.sorted().last())
        assertTrue(runCatching { remote.receive(emptySet(), store) }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(otherDraft), File(dir, "drafts").listFiles().orEmpty().map { it.name })
        assertNotNull(store.find(otherHash, otherDraft))
        assertTrue(commit.content.imageHashes.all { store.find(it) == null })
        store.discard(otherDraft)
    } }

    @Test fun malformedMetadataAndOversizedDeclaredWireHistoryRejectBeforeReading() = runBlocking<Unit> { withDirectory { _, store ->
        val fake = FakeDrive(); val remote = archive(fake)
        val bytes = SyncWireCommit.encode(root, emptyMap())
        val saved = fake.add(target.commitName(root.id), bytes)
        fake.replace(saved.copy(properties = saved.properties + ("syncWire" to "99")), bytes)
        assertTrue(runCatching { remote.get(store) }.isFailure)
        assertTrue(fake.reads.isEmpty())
        fake.replace(saved.copy(size = SyncWireCommit.MAX_BYTES.toLong() + 1), bytes)
        assertTrue(runCatching { remote.get(store) }.isFailure)
        assertTrue(fake.reads.isEmpty())
    } }

    private suspend fun epochs(fake: FakeDrive) = SyncRemoteEpochs.open(target, target.namespace, fake) { target.accountId }
    private suspend fun SyncRemoteEpochs.checkpoint(dir: File, history: List<SyncCommit>, applied: String = history.last().id,
        verified: Set<String> = history.map { it.id }.toSet(), deferred: Boolean = false) =
        publish(history, applied, verified, deferred, dir, { File(dir, it) })

    @Test fun checkpointPublishesVerifiedSuccessorRootBeforeImmutableLinkAndRetriesIdempotently() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val remote = archive(fake); val epoch = epochs(fake)
        val head = child(shared(fixture.rename("Checkpoint"))); val history = listOf(root, head)
        remote.send(dir, history)
        val link = SyncEpochLink.from(head)
        val result = epoch.checkpoint(dir, history) as SyncEpochObservation.Linked
        assertEquals(link, result.transition.link)
        assertEquals(history.toSet(), result.transition.oldHistory.toSet())
        assertEquals(listOf(result.transition.checkpoint.successorRoot), result.transition.successorHistory)
        val nextTarget = target.copy(scope = link.successor)
        assertEquals(listOf(target.commitName(root.id), target.commitName(head.id), nextTarget.commitName(link.successorRootId), epoch.name(link)), fake.uploads)
        assertEquals(link, (epoch.checkpoint(dir, history) as SyncEpochObservation.Linked).transition.link)
        assertEquals(4, fake.uploads.size)
        assertEquals(link, (epoch.observe(setOf(link.id), setOf(head.id), setOf(link.successorRootId)) as SyncEpochObservation.Linked).transition.link)
    } }

    @Test fun orphanSuccessorAfterInterruptedMarkerCreateDoesNotAuthorizeJoining() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val remote = archive(fake); val epoch = epochs(fake)
        remote.send(dir, listOf(root))
        val link = SyncEpochLink.from(root)
        fake.failBeforeName = epoch.name(link)
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(root)) }.isFailure)
        assertEquals(SyncEpochObservation.NoLink, epoch.observe())
        assertTrue(target.copy(scope = link.successor).commitName(link.successorRootId) in fake.names())
        fake.failBeforeName = null; fake.failAfterName = epoch.name(link)
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(root)) }.isFailure)
        fake.failAfterName = null
        assertEquals(link, (epoch.checkpoint(dir, listOf(root)) as SyncEpochObservation.Linked).transition.link)
        assertEquals(3, fake.uploads.size)
    } }

    @Test fun incompleteOrInvalidCheckpointPreflightMakesNoRemoteWrites() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val epoch = epochs(fake); val remote = archive(fake)
        remote.send(dir, listOf(root))
        val head = child(shared(fixture.rename("Local only")))
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(root, head)) }.isFailure)
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(root), deferred = true) }.isFailure)
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(root), verified = emptySet()) }.isFailure)
        remote.send(dir, listOf(root, head), setOf(root.id))
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(root)) }.isFailure)
        assertEquals(2, fake.uploads.size)
        assertEquals(SyncEpochObservation.NoLink, epoch.observe())
    } }

    @Test fun lateOldEpochWritesRemainVisibleAlongsideNewEpochEdits() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val remote = archive(fake); val epoch = epochs(fake)
        val head = child(shared(fixture.rename("Checkpoint")))
        remote.send(dir, listOf(root, head))
        val first = epoch.checkpoint(dir, listOf(root, head)) as SyncEpochObservation.Linked
        val link = first.transition.link
        val offline = child(shared(fixture.text(fixture.fields.last().id, "Late notes")))
        remote.send(dir, listOf(root, offline), setOf(root.id))
        val newRoot = first.transition.checkpoint.successorRoot
        val newer = SyncCommit.create(link.successor, listOf(newRoot.id), shared(fixture.rename("Checkpoint").text(fixture.fields.first().id, "New title")))
        archive(fake, target.copy(scope = link.successor)).publish(listOf(newRoot, newer), setOf(newRoot.id), dir) { File(dir, it) }
        val result = epoch.observe(setOf(link.id), setOf(head.id), setOf(newRoot.id)) as SyncEpochObservation.Linked
        assertEquals(setOf(offline.id), result.transition.lateRemoteIds)
        val recovery = result.transition.preview(listOf(root, offline), offline.id) as SyncEpochRecovery.Candidate
        assertEquals(shared(fixture.rename("Checkpoint").text(fixture.fields.first().id, "New title").text(fixture.fields.last().id, "Late notes")), recovery.content)
        assertTrue(offline in recovery.evidence.oldHistory)
    } }

    @Test fun competingCanonicalMarkersNeverSelectWinnerEvenWhenOneIsOlder() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val epoch = epochs(fake); val remote = archive(fake)
        remote.send(dir, listOf(root))
        val first = (epoch.checkpoint(dir, listOf(root)) as SyncEpochObservation.Linked).transition.link
        val late = child(shared(fixture.rename("Later")))
        remote.send(dir, listOf(root, late), setOf(root.id))
        // Simulate a device that completed its different proposal concurrently
        // while it could not see the first marker. Both files are immutable.
        val second = SyncEpochLink.from(late)
        val secondRoot = SyncCommit.create(second.successor, emptyList(), late.content)
        archive(fake, target.copy(scope = second.successor)).publish(listOf(secondRoot), emptySet(), dir) { File(dir, it) }
        fake.add(epoch.name(second), second.encode(), mapOf("syncCheckpoint" to "1", "hash" to second.id))
        val before = fake.uploads.toList()
        val competing = epoch.observe(setOf(first.id), setOf(root.id)) as SyncEpochObservation.Competing
        assertEquals(setOf(first, second), competing.links.toSet())
        assertTrue(epoch.checkpoint(dir, listOf(root, late)) is SyncEpochObservation.Competing)
        assertEquals(before, fake.uploads)
    } }

    @Test fun duplicateMarkersVerifiedButMissingKnownMarkerOrRootAndCorruptionBlock() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val epoch = epochs(fake); val remote = archive(fake)
        remote.send(dir, listOf(root))
        val link = (epoch.checkpoint(dir, listOf(root)) as SyncEpochObservation.Linked).transition.link
        val name = epoch.name(link)
        val copy = fake.add(name, link.encode(), mapOf("syncCheckpoint" to "1", "hash" to link.id))
        assertTrue(epoch.observe(setOf(link.id)) is SyncEpochObservation.Linked)
        fake.hide = { it.name == name }
        assertTrue(runCatching { epoch.observe(setOf(link.id)) }.isFailure)
        fake.hide = { it.name == target.copy(scope = link.successor).commitName(link.successorRootId) }
        assertTrue(runCatching { epoch.observe(setOf(link.id)) }.isFailure)
        fake.hide = { false }
        fake.replace(copy, link.encode().also { it[0] = 0 })
        assertTrue(runCatching { epoch.observe(setOf(link.id)) }.isFailure)
        fake.replace(copy.copy(properties = copy.properties + ("syncCheckpoint" to "99")), link.encode())
        assertTrue(runCatching { epoch.observe(setOf(link.id)) }.isFailure)
    } }

    @Test fun simultaneousIdenticalCheckpointProposalsCoalesce() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val remote = archive(fake); val a = epochs(fake); val b = epochs(fake)
        remote.send(dir, listOf(root))
        val start = fake.listCount.get(); val arrived = AtomicInteger(); val gate = CompletableDeferred<Unit>()
        fake.afterList = { n -> if (n <= start + 2) { if (arrived.incrementAndGet() == 2) gate.complete(Unit); withTimeout(10_000) { gate.await() } } }
        val outcomes = coroutineScope { val one = async { a.checkpoint(dir, listOf(root)) }; val two = async { b.checkpoint(dir, listOf(root)) }; listOf(one.await(), two.await()) }
        fake.afterList = { }
        val link = SyncEpochLink.from(root)
        assertTrue(outcomes.all { it is SyncEpochObservation.Linked && it.transition.link == link })
        assertEquals(link, (a.observe() as SyncEpochObservation.Linked).transition.link)
        assertEquals(1, fake.names().filter { it.startsWith(target.prefix) && "-checkpoint-" in it }.distinct().size)
    } }

    @Test fun accountRecheckAndMissingHistoricalOriginalPreventCheckpointOrObservation() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val remote = archive(fake)
        var account = target.accountId
        val epoch = SyncRemoteEpochs.open(target, target.namespace, fake) { account }
        val withImage = imageRoot(dir, byteArrayOf(1, 2, 4))
        remote.send(dir, listOf(withImage))
        account = "other"
        assertTrue(runCatching { epoch.checkpoint(dir, listOf(withImage)) }.isFailure)
        account = target.accountId
        val link = (epoch.checkpoint(dir, listOf(withImage)) as SyncEpochObservation.Linked).transition.link
        fake.remove(target.imageName(withImage.content.imageHashes.single()))
        assertTrue(runCatching { epoch.observe(setOf(link.id)) }.isFailure)
        assertTrue(runCatching { SyncRemoteEpochs.open(target, "release", fake) { account } }.isFailure)
    } }

    private suspend fun recoveries(fake: FakeDrive, link: SyncEpochLink) =
        SyncRemoteRecoveries.open(target, link, target.namespace, fake) { target.accountId }

    private suspend fun recoverySetup(fake: FakeDrive, dir: File): Pair<SyncRemoteRecoveries, SyncCommit> {
        val remote = archive(fake)
        remote.send(dir, listOf(root))
        val link = (epochs(fake).checkpoint(dir, listOf(root)) as SyncEpochObservation.Linked).transition.link
        val late = child(shared(fixture.text(fixture.fields.last().id, "Offline")))
        remote.send(dir, listOf(root, late), setOf(root.id))
        return recoveries(fake, link) to late
    }
    private fun SyncRemoteRecoveryObservation.ledger() = (status as SyncRecoveryStatus.Complete).ledger
    private suspend fun SyncRemoteRecoveries.sendRecovery(dir: File, proposal: SyncRecoveryPreparation.Candidate,
        known: Set<String> = emptySet(), complete: Set<String> = emptySet()) =
        publish(proposal, dir, { File(dir, it) }, requiredProofIds = known, requiredCompletedProofIds = complete)

    @Test fun recoveryMarkerAndCommitBecomeTransferableProofForOtherDevice() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        val result = remote.sendRecovery(dir, proposal).ledger()
        assertEquals(setOf(root.id, late.id), result.coveredOldIds)
        assertEquals(listOf(proposal.proof), result.proofs)
        assertEquals(listOf(remote.name(proposal.proof), target.copy(scope = remote.link.successor).commitName(proposal.commit.id)), fake.uploads.takeLast(2))
        val before = fake.uploads.toList()
        val other = recoveries(fake, remote.link)
        assertEquals(proposal.commit.id, other.observe(requiredCompletedProofIds = setOf(proposal.proof.id)).ledger().successorAnchorId)
        other.sendRecovery(dir, proposal, complete = setOf(proposal.proof.id))
        assertEquals(before, fake.uploads)
    } }

    @Test fun interruptedRecoveryMarkerAndResultResponsesRetryWithoutDuplicateOrPrematureCoverage() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        val marker = remote.name(proposal.proof)
        val result = target.copy(scope = remote.link.successor).commitName(proposal.commit.id)
        fake.failAfterName = marker
        assertTrue(runCatching { remote.sendRecovery(dir, proposal) }.isFailure)
        val pending = remote.observe(setOf(proposal.proof.id)).status as SyncRecoveryStatus.Pending
        assertEquals(setOf(late.id), pending.ledger.uncoveredOldIds)
        assertTrue(result !in fake.names())
        fake.failAfterName = result
        assertTrue(runCatching { remote.sendRecovery(dir, proposal) }.isFailure)
        fake.failAfterName = null
        assertEquals(proposal.commit.id, remote.sendRecovery(dir, proposal).ledger().successorAnchorId)
        assertEquals(1, fake.names().count { it == marker })
        assertEquals(1, fake.names().count { it == result })
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("sync-recovery-") })
    } }

    @Test fun pendingHistoricalRecoveryFinishesWhileNewOldAndSuccessorEditsRemainIndependent() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        fake.failAfterName = remote.name(proposal.proof)
        assertTrue(runCatching { remote.sendRecovery(dir, proposal) }.isFailure)
        fake.failAfterName = null
        val oldLater = SyncCommit.create(scope, listOf(late.id), shared(fixture.text(fixture.fields.last().id, "Offline").rename("Later")))
        archive(fake).send(dir, listOf(root, late, oldLater), setOf(late.id))
        val nextTarget = target.copy(scope = remote.link.successor)
        val nextRoot = SyncCommit.create(remote.link.successor, emptyList(), root.content)
        val nextLater = SyncCommit.create(remote.link.successor, listOf(nextRoot.id), shared(fixture.text(fixture.fields.first().id, "Online")))
        val nextArchive = archive(fake, nextTarget)
        nextArchive.publish(listOf(nextRoot, nextLater), setOf(nextRoot.id), dir) { File(dir, it) }
        val completed = remote.sendRecovery(dir, proposal).ledger()
        assertEquals(setOf(oldLater.id), completed.uncoveredOldIds)
        assertEquals(setOf(nextRoot, nextLater, proposal.commit), completed.transition.successorHistory.toSet())
        val nextMerge = (SyncHistory.plan(remote.link.successor, completed.transition.successorHistory) as SyncPlan.Ready).commit
        nextArchive.publish(completed.transition.successorHistory + nextMerge,
            completed.transition.successorHistory.map { it.id }.toSet(), dir) { File(dir, it) }
        val second = remote.observe(requiredCompletedProofIds = setOf(proposal.proof.id)).ledger().prepare() as SyncRecoveryPreparation.Candidate
        assertEquals(proposal.proof.id, second.proof.previousProofId)
        val final = remote.sendRecovery(dir, second, complete = setOf(proposal.proof.id)).ledger()
        assertTrue(final.uncoveredOldIds.isEmpty())
        assertEquals(shared(fixture.rename("Later").text(fixture.fields.last().id, "Offline").text(fixture.fields.first().id, "Online")), second.commit.content)
    } }

    @Test fun competingRecoveryMarkersAreRetainedWithoutChoosingOrPublishingResult() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val first = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        val later = SyncCommit.create(scope, listOf(late.id), shared(fixture.rename("Later")))
        archive(fake).send(dir, listOf(root, late, later), setOf(late.id))
        val second = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        assertTrue(runCatching { remote.sendRecovery(dir, first) }.isFailure)
        for (candidate in listOf(first, second)) fake.add(remote.name(candidate.proof), candidate.proof.encode(),
            mapOf("syncRecovery" to SyncRecoveryProof.VERSION.toString(), "hash" to candidate.proof.id))
        val before = fake.uploads.toList()
        val status = remote.observe().status as SyncRecoveryStatus.Competing
        assertEquals(setOf(first.proof, second.proof), status.proofs.toSet())
        assertTrue(remote.sendRecovery(dir, second).status is SyncRecoveryStatus.Competing)
        assertEquals(before, fake.uploads)
    } }

    @Test fun duplicateProofFilesAndMissingKnownProofOrCompletedResultFailClosed() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, _) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        remote.sendRecovery(dir, proposal)
        val marker = remote.name(proposal.proof)
        val copy = fake.add(marker, proposal.proof.encode(), mapOf("syncRecovery" to SyncRecoveryProof.VERSION.toString(), "hash" to proposal.proof.id))
        assertEquals(listOf(proposal.proof), remote.observe().ledger().proofs)
        fake.hide = { it.name == marker }
        assertTrue(runCatching { remote.observe(requiredCompletedProofIds = setOf(proposal.proof.id)) }.isFailure)
        fake.hide = { it.name == target.copy(scope = remote.link.successor).commitName(proposal.commit.id) }
        assertTrue(runCatching { remote.observe(requiredCompletedProofIds = setOf(proposal.proof.id)) }.isFailure)
        fake.hide = { false }
        fake.replace(copy, proposal.proof.encode().also { it[0] = 0 })
        assertTrue(runCatching { remote.observe() }.isFailure)
        fake.replace(copy.copy(properties = copy.properties + ("syncRecovery" to "99")), proposal.proof.encode())
        assertTrue(runCatching { remote.observe() }.isFailure)
    } }

    @Test fun proofObservationRequiresAccountVariantAndLink() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, _) = recoverySetup(fake, dir)
        var account = target.accountId
        val checked = SyncRemoteRecoveries.open(target, remote.link, target.namespace, fake) { account }
        account = "other"
        assertTrue(runCatching { checked.observe() }.isFailure)
        account = target.accountId
        assertTrue(runCatching { SyncRemoteRecoveries.open(target, remote.link, "release", fake) { account } }.isFailure)
        assertTrue(runCatching { SyncRemoteRecoveries.open(target.copy(scope = remote.link.successor), remote.link, "debug", fake) { account } }.isFailure)
        fake.remove(epochs(fake).name(remote.link))
        assertTrue(runCatching { checked.observe() }.isFailure)
    } }

    @Test fun simultaneousIdenticalRecoveryProposalsCoalesce() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (a, _) = recoverySetup(fake, dir); val b = recoveries(fake, a.link)
        val proposal = a.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        val start = fake.listCount.get(); val arrived = AtomicInteger(); val gate = CompletableDeferred<Unit>()
        fake.afterList = { n -> if (n <= start + 2) { if (arrived.incrementAndGet() == 2) gate.complete(Unit); withTimeout(10_000) { gate.await() } } }
        coroutineScope { val one = async { runCatching { a.sendRecovery(dir, proposal) } }; val two = async { runCatching { b.sendRecovery(dir, proposal) } }; one.await(); two.await() }
        fake.afterList = { }
        val final = a.sendRecovery(dir, proposal).ledger()
        assertEquals(listOf(proposal.proof), final.proofs)
        assertTrue(final.uncoveredOldIds.isEmpty())
        assertEquals(1, fake.names().filter { "-recovery-" in it }.distinct().size)
    } }

    @Test fun lateImageIsReusedAcrossEpochsAndMissingHistoricalOriginalBlocksProof() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val oldArchive = archive(fake)
        val start = imageRoot(dir, byteArrayOf(1, 2, 3))
        oldArchive.send(dir, listOf(start))
        val link = (epochs(fake).checkpoint(dir, listOf(start)) as SyncEpochObservation.Linked).transition.link
        val added = imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        val late = SyncCommit.create(scope, listOf(start.id), added.content)
        oldArchive.send(dir, listOf(start, late), setOf(start.id))
        val remote = recoveries(fake, link)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        assertEquals(late.content.imageHashes, proposal.commit.content.imageHashes)
        val uploadedImages = fake.uploads.filter { "-image-" in it }
        val completed = remote.publish(proposal, dir, { error("Verified old original must be reused") }).ledger()
        assertTrue(completed.uncoveredOldIds.isEmpty())
        assertEquals(uploadedImages, fake.uploads.filter { "-image-" in it })
        fake.remove(target.imageName(late.content.imageHashes.first()))
        assertTrue(runCatching { remote.observe(requiredCompletedProofIds = setOf(proposal.proof.id)) }.isFailure)
    } }

    @Test fun changingRecoveryMarkerInventoryCannotReturnSuccessfulObservation() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, _) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        remote.sendRecovery(dir, proposal)
        val start = fake.listCount.get()
        fake.afterList = { n -> if (n == start + 1) fake.hide = { it.name == remote.name(proposal.proof) } }
        assertTrue(runCatching { remote.observe() }.isFailure)
        fake.hide = { false }; fake.afterList = { }
        assertEquals(listOf(proposal.proof), remote.observe().ledger().proofs)
    } }

    @Test fun unseenMissingRecoveryMarkerBlocksNewReplicaEvenAfterLaterOrdinaryEdit() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, _) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        val complete = remote.sendRecovery(dir, proposal).ledger()
        val later = SyncCommit.create(remote.link.successor, listOf(proposal.commit.id),
            shared(fixture.rename("Later ordinary edit")))
        val next = archive(fake, target.copy(scope = remote.link.successor))
        next.publish(complete.transition.successorHistory + later,
            complete.transition.successorHistory.map { it.id }.toSet(), dir) { File(dir, it) }
        fake.remove(remote.name(proposal.proof))
        // A new observer has no cached marker IDs. The commit itself must
        // still reveal that proof is missing, even if it is no longer a tip.
        assertTrue(runCatching { remote.observe() }.isFailure)
        assertTrue(fake.names().contains(target.copy(scope = remote.link.successor).commitName(later.id)))
    } }

    private suspend fun chainReader(fake: FakeDrive, known: SyncChainManifest? = null) =
        SyncRemoteChain.open(target, target.namespace, fake, known) { target.accountId }

    private fun FakeDrive.addCommit(commit: SyncCommit, history: List<SyncCommit>) =
        add(target.copy(scope = commit.scope).commitName(commit.id), SyncWireCommit.encode(commit, history.associateBy { it.id }))

    private fun FakeDrive.addLink(link: SyncEpochLink) = add(
        "${target.prefix}${link.source.profileId}-${link.source.epochId}-checkpoint-${link.id}.bin",
        link.encode(), mapOf("syncCheckpoint" to SyncEpochLink.VERSION.toString(), "hash" to link.id))

    private fun FakeDrive.addProof(link: SyncEpochLink, proof: SyncRecoveryProof) = add(
        "${target.prefix}${link.source.profileId}-${link.source.epochId}-recovery-${proof.id}.bin",
        proof.encode(), mapOf("syncRecovery" to SyncRecoveryProof.VERSION.toString(), "hash" to proof.id))

    private fun nextRoot(predecessor: SyncCommit) = SyncCommit.create(SyncEpochLink.from(predecessor).successor,
        emptyList(), predecessor.content)

    private suspend fun recoveredChain(fake: FakeDrive, dir: File): Pair<SyncRecoveryPreparation.Candidate, SyncCommit> {
        val (remote, _) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        remote.sendRecovery(dir, proposal)
        val next = nextRoot(proposal.commit)
        // The second checkpoint cannot use the legacy one-hop publication API.
        // Populate its canonical immutable records as another replica would.
        fake.addCommit(next, listOf(next))
        fake.addLink(SyncEpochLink.from(proposal.commit))
        return proposal to next
    }

    @Test fun chainReadsTwoGenerationsIncludingEarlierRecoveryFromOneCapturedListing() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (proposal, next) = recoveredChain(fake, dir)
        val later = SyncCommit.create(next.scope, listOf(next.id), shared(fixture.rename("Latest").text(fixture.fields.last().id, "Offline")))
        fake.addCommit(later, listOf(next, later))
        val before = fake.uploads.toList(); val lists = fake.listCount.get()
        val observation = chainReader(fake).observe()
        assertEquals(target, observation.target)
        assertEquals(later, observation.chain.readyHead())
        assertEquals(2, observation.chain.ledgers.size)
        assertEquals(listOf(proposal.proof), observation.chain.ledgers.first().proofs)
        assertEquals(lists + 2, fake.listCount.get())
        assertEquals(before, fake.uploads)
        val manifest = SyncChainManifest.from(observation.chain)
        fake.addLink(SyncEpochLink.from(proposal.commit)) // identical physical duplicate
        fake.addCommit(later, listOf(next, later))
        assertEquals(manifest, SyncChainManifest.from(chainReader(fake, manifest).observe().chain))
    } }

    @Test fun chainKnownEvidenceCannotDisappearAndEarlierLateWritesBlockLaterCheckpoint() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (proposal, _) = recoveredChain(fake, dir)
        val known = SyncChainManifest.from(chainReader(fake).observe().chain)
        val firstLink = known.links.first()
        val marker = recoveries(fake, firstLink).name(proposal.proof)
        fake.hide = { it.name == marker }
        assertTrue(runCatching { chainReader(fake, known).observe() }.isFailure)
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure) // marked RECOVERY itself reveals missing proof
        fake.hide = { false }
        val first = known.ids.first().single { it != root.id }
        fake.hide = { it.name == target.commitName(first) }
        assertTrue(runCatching { chainReader(fake, known).observe() }.isFailure)
        fake.hide = { false }
        val previous = chainReader(fake).observe().chain.histories.first().single { it.id == first }
        val late = SyncCommit.create(root.scope, listOf(previous.id), shared(fixture.rename("Uncovered").text(fixture.fields.last().id, "Offline")))
        fake.addCommit(late, listOf(root, previous, late))
        assertTrue(runCatching { chainReader(fake, known).observe() }.isFailure)
    } }

    @Test fun chainRefusesPendingCompetingAndUnlinkedRecoveryMarkers() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, _) = recoverySetup(fake, dir)
        val proposal = remote.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        fake.addProof(remote.link, proposal.proof)
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
        fake.remove(remote.name(proposal.proof))
        val other = child(shared(fixture.rename("Competing")))
        fake.addLink(SyncEpochLink.from(other))
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
        fake.remove(epochs(fake).name(SyncEpochLink.from(other)))
        fake.remove(epochs(fake).name(remote.link))
        fake.addProof(remote.link, proposal.proof)
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
    } }

    @Test fun chainUnlinkedOriginIsReadOnlyAndMissingOriginIsNotEmptyProfile() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive()
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
        archive(fake).send(dir, listOf(root))
        val orphan = nextRoot(root)
        fake.addCommit(orphan, listOf(orphan))
        val observed = chainReader(fake).observe().chain
        assertEquals(root, observed.readyHead()); assertTrue(observed.ledgers.isEmpty())
        assertTrue(runCatching { chainReader(fake).receive(store) }.isFailure)
    } }

    @Test fun chainRefreshRejectsChangedListingButIgnoresUnrelatedProfile() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        val initial = fake.listCount.get()
        val late = SyncCommit.create(next.scope, listOf(next.id), shared(fixture.rename("Later")))
        fake.afterList = { n -> if (n == initial + 1) fake.addCommit(late, listOf(next, late)) }
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
        val second = fake.listCount.get()
        fake.afterList = { n -> if (n == second + 1) {
            val other = SyncCommit.create(SyncScope(syncId(999), syncId(998)), emptyList(), shared(fixture))
            fake.addCommit(other, listOf(other))
        } }
        assertEquals(late, chainReader(fake).observe().chain.readyHead())
    } }

    @Test fun chainAccountRecheckedAndKnownOriginMustMatch() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); recoveredChain(fake, dir)
        val known = SyncChainManifest.from(chainReader(fake).observe().chain)
        assertTrue(runCatching { SyncRemoteChain.open(target.copy(scope = known.scopes.last()), "debug", fake, known) { target.accountId } }.isFailure)
        assertTrue(runCatching { SyncRemoteChain.open(target, "release", fake) { target.accountId } }.isFailure)
        var account = target.accountId
        val remote = SyncRemoteChain.open(target, "debug", fake, known) { account }
        val initial = fake.listCount.get()
        fake.afterList = { n -> if (n == initial + 2) account = "other" }
        assertTrue(runCatching { remote.observe() }.isFailure)
    } }

    @Test fun chainStagesHistoricalImagesOnceAcrossAllEpochsAndReusesLocalOriginals() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1,2), byteArrayOf(3,4))
        archive(fake).send(dir, listOf(start))
        val middle = nextRoot(start)
        fake.addCommit(middle, listOf(middle)); fake.addLink(SyncEpochLink.from(start))
        val cleared = SyncCommit.create(middle.scope, listOf(middle.id), shared(middle.content.collections.single().copy(values = listOf(fixture.values.first()))))
        fake.addCommit(cleared, listOf(middle, cleared))
        val latest = nextRoot(cleared)
        fake.addCommit(latest, listOf(latest)); fake.addLink(SyncEpochLink.from(cleared))
        fake.reads.clear()
        val received = chainReader(fake).receive(store)
        val hashes = start.content.imageHashes
        assertTrue(latest.content.imageHashes.isEmpty())
        assertEquals(hashes, received.observation.chain.requiredImageHashes)
        assertEquals(hashes, received.stagedHashes)
        assertEquals(hashes.size, fake.reads.count { it in hashes.map(target::imageName) })
        hashes.forEach { assertNull(store.find(it)); assertNotNull(store.find(it, received.draftId)) }
        store.exclusive { store.install(hashes, received.draftId) }; store.discard(received.draftId)
        fake.reads.clear()
        val again = chainReader(fake, SyncChainManifest.from(received.observation.chain)).receive(store)
        assertTrue(again.stagedHashes.isEmpty())
        assertTrue(fake.reads.none { it in hashes.map(target::imageName) })
        store.discard(again.draftId)
        fake.remove(target.imageName(hashes.first()))
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
        assertTrue(runCatching { chainReader(fake).receive(store) }.isFailure)
        hashes.forEach { assertNotNull(store.find(it)) }
    } }

    @Test fun chainChangedListingAndCancellationDiscardOnlyTheirOwnStagedImages() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(5,6), byteArrayOf(7,8))
        archive(fake).send(dir, listOf(start))
        val middle = nextRoot(start)
        fake.addCommit(middle, listOf(middle)); fake.addLink(SyncEpochLink.from(start))
        val unrelatedDraft = java.util.UUID.randomUUID().toString()
        val unrelated = store.stage(unrelatedDraft, byteArrayOf(99).inputStream())
        val first = fake.listCount.get()
        fake.afterList = { n -> if (n == first + 1) fake.addLink(SyncEpochLink.from(start)) }
        assertTrue(runCatching { chainReader(fake).receive(store) }.isFailure)
        assertEquals(listOf(unrelatedDraft), File(dir, "drafts").listFiles().orEmpty().map { it.name })
        fake.afterList = { }
        fake.cancelReadName = target.imageName(start.content.imageHashes.sorted().last())
        assertTrue(runCatching { chainReader(fake).receive(store) }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(unrelatedDraft), File(dir, "drafts").listFiles().orEmpty().map { it.name })
        assertNotNull(store.find(unrelated, unrelatedDraft))
        start.content.imageHashes.forEach { assertNull(store.find(it)) }
    } }

    private suspend fun SyncRemoteChain.sendActive(dir: File, local: List<SyncCommit>, verified: Set<String>) =
        publishActive(local.first().scope, local, verified, dir) { File(dir, it) }

    private suspend fun SyncRemoteChain.sendCheckpoint(dir: File, local: List<SyncCommit>,
        verified: Set<String> = local.map { it.id }.toSet(), deferred: Boolean = false) =
        publishCheckpoint(local.first().scope, local, local.last().id, verified, deferred, dir) { File(dir, it) }

    @Test fun chainPublicationPreservesIndependentRemoteAndLocalEditsAfterEarlierRecovery() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (proposal, next) = recoveredChain(fake, dir)
        val known = SyncChainManifest.from(chainReader(fake).observe().chain)
        val base = next.content.collections.single()
        val local = SyncCommit.create(next.scope, listOf(next.id), shared(base.rename("Local rename")))
        val other = SyncCommit.create(next.scope, listOf(next.id), shared(base.text(fixture.fields.first().id, "Remote title")))
        fake.addCommit(other, listOf(next, other))
        val writer = chainReader(fake, known)
        val receipt = writer.sendActive(dir, listOf(next, local), setOf(next.id))
        val chain = receipt.observation.chain
        assertEquals(next.scope, receipt.scope)
        assertEquals(setOf(next.id, local.id), receipt.verifiedLocalIds)
        assertEquals(setOf(next, local, other), chain.activeHistory.toSet())
        assertEquals(listOf(proposal.proof), chain.ledgers.first().proofs)
        val merge = SyncHistory.plan(next.scope, chain.activeHistory) as SyncPlan.Ready
        assertTrue(merge.newCommit)
        assertEquals(shared(base.rename("Local rename").text(fixture.fields.first().id, "Remote title")), merge.commit.content)
        val count = fake.uploads.size
        assertEquals(receipt.verifiedLocalIds, writer.sendActive(dir, listOf(next, local), setOf(next.id)).verifiedLocalIds)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainPublicationKeepsConflictingRemoteAndLocalValuesWithoutChoosing() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        val base = next.content.collections.single()
        val a = SyncCommit.create(next.scope, listOf(next.id), shared(base.rename("A")))
        val b = SyncCommit.create(next.scope, listOf(next.id), shared(base.rename("B")))
        fake.addCommit(a, listOf(next, a))
        val result = chainReader(fake).sendActive(dir, listOf(next, b), setOf(next.id))
        assertEquals(setOf(next, a, b), result.observation.chain.activeHistory.toSet())
        assertTrue(SyncHistory.plan(next.scope, result.observation.chain.activeHistory) is SyncPlan.Conflict)
        assertNull(result.observation.chain.readyHead())
    } }

    @Test fun chainPublicationRejectsMissingOriginStaleEpochUnverifiedRecoveryAndLostEvidenceBeforeWrite() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive()
        assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(root), emptySet()) }.isFailure)
        val (proposal, next) = recoveredChain(fake, dir)
        val known = SyncChainManifest.from(chainReader(fake).observe().chain)
        val writer = chainReader(fake, known)
        val count = fake.uploads.size
        assertTrue(runCatching { writer.sendActive(dir, listOf(root), setOf(root.id)) }.isFailure)
        val unproved = SyncCommit.create(next.scope, listOf(next.id), next.content, SyncCommitKind.RECOVERY, proposal.commit.resolutionOf)
        assertTrue(runCatching { writer.sendActive(dir, listOf(next, unproved), setOf(next.id)) }.isFailure)
        val unrelated = SyncCommit.create(next.scope, emptyList(), shared(fixture.rename("Unrelated")))
        assertTrue(runCatching { writer.sendActive(dir, listOf(unrelated), emptySet()) }.isFailure)
        val edit = SyncCommit.create(next.scope, listOf(next.id), shared(next.content.collections.single().rename("Edit")))
        val marker = recoveries(fake, known.links.first()).name(proposal.proof)
        fake.hide = { it.name == marker }
        assertTrue(runCatching { writer.sendActive(dir, listOf(next, edit), setOf(next.id)) }.isFailure)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainPublicationRejectsIdentityRetiredTwoEpochsEarlierBeforeAnyUpload() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val removed = child(shared())
        archive(fake).send(dir, listOf(root, removed))
        val middle = nextRoot(removed); fake.addCommit(middle, listOf(middle)); fake.addLink(SyncEpochLink.from(removed))
        val next = nextRoot(middle); fake.addCommit(next, listOf(next)); fake.addLink(SyncEpochLink.from(middle))
        val bad = SyncCommit.create(next.scope, listOf(next.id), root.content)
        val count = fake.uploads.size
        assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(next, bad), setOf(next.id)) }.isFailure)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainPublicationDefersActiveWritesAndCheckpointWhileOlderWorkIsUncovered() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (recovery, _) = recoverySetup(fake, dir)
        val before = chainReader(fake).observe().chain
        assertTrue(before.ledgers.last().uncoveredOldIds.isNotEmpty())
        val next = before.activeHistory.single()
        val edit = SyncCommit.create(next.scope, listOf(next.id), shared(fixture.rename("New")))
        val count = fake.uploads.size
        assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(next, edit), setOf(next.id)) }.isFailure)
        assertTrue(runCatching { chainReader(fake).sendCheckpoint(dir, listOf(next)) }.isFailure)
        val proposal = recovery.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        fake.addProof(recovery.link, proposal.proof)
        assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(next, edit), setOf(next.id)) }.isFailure)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainCheckpointPublishesSecondGenerationAfterVerifiedRecoveryAndRetriesExactLink() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (recovery, _) = recoverySetup(fake, dir)
        val proposal = recovery.observe().ledger().prepare() as SyncRecoveryPreparation.Candidate
        recovery.sendRecovery(dir, proposal)
        val before = chainReader(fake).observe().chain
        val local = before.activeHistory.sortedBy { if (it.id == proposal.commit.id) 1 else 0 }
        val link = SyncEpochLink.from(proposal.commit)
        val writer = chainReader(fake, SyncChainManifest.from(before))
        val count = fake.uploads.size
        val result = writer.sendCheckpoint(dir, local)
        assertEquals(link, result.link)
        assertEquals(2, result.observation.chain.ledgers.size)
        assertEquals(listOf(proposal.proof), result.observation.chain.ledgers.first().proofs)
        assertEquals(nextRoot(proposal.commit), result.observation.chain.readyHead())
        assertEquals(listOf(target.copy(scope = link.successor).commitName(link.successorRootId),
            "${target.prefix}${link.source.profileId}-${link.source.epochId}-checkpoint-${link.id}.bin"), fake.uploads.drop(count))
        assertEquals(link, writer.sendCheckpoint(dir, local).link)
        assertEquals(count + 2, fake.uploads.size)
    } }

    @Test fun chainCheckpointInterruptedBeforeOrAfterMarkerReusesExactOrphanAndLink() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        val writer = chainReader(fake)
        val link = SyncEpochLink.from(next)
        val marker = "${target.prefix}${link.source.profileId}-${link.source.epochId}-checkpoint-${link.id}.bin"
        val rootName = target.copy(scope = link.successor).commitName(link.successorRootId)
        val count = fake.uploads.size
        fake.failBeforeName = marker
        assertTrue(runCatching { writer.sendCheckpoint(dir, listOf(next)) }.isFailure)
        assertEquals(listOf(rootName), fake.uploads.drop(count))
        assertEquals(next.scope, writer.observe().chain.activeScope)
        fake.failBeforeName = null; fake.failAfterName = marker
        assertTrue(runCatching { writer.sendCheckpoint(dir, listOf(next)) }.isFailure)
        fake.failAfterName = null
        assertEquals(link, writer.sendCheckpoint(dir, listOf(next)).link)
        assertEquals(listOf(rootName, marker), fake.uploads.drop(count))
    } }

    @Test fun chainCheckpointRefusesStaleLocalHeadDeferredWorkAndNonemptyOrphanHistory() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        val writer = chainReader(fake)
        val count = fake.uploads.size
        assertTrue(runCatching { writer.sendCheckpoint(dir, listOf(next), verified = emptySet()) }.isFailure)
        assertTrue(runCatching { writer.sendCheckpoint(dir, listOf(next), deferred = true) }.isFailure)
        val unverified = SyncCommit.create(next.scope, listOf(next.id), shared(next.content.collections.single().rename("Local only")))
        assertTrue(runCatching { writer.sendCheckpoint(dir, listOf(next, unverified)) }.isFailure)
        val orphan = nextRoot(next)
        val orphanEdit = SyncCommit.create(orphan.scope, listOf(orphan.id), shared(orphan.content.collections.single().rename("Orphan edit")))
        fake.addCommit(orphan, listOf(orphan)); fake.addCommit(orphanEdit, listOf(orphan, orphanEdit))
        assertTrue(runCatching { writer.sendCheckpoint(dir, listOf(next)) }.isFailure)
        assertEquals(count, fake.uploads.size)
        assertEquals(next.scope, writer.observe().chain.activeScope)
    } }

    @Test fun chainCheckpointLateSourceWriteLeavesOrphanButDoesNotPublishMarker() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        val link = SyncEpochLink.from(next)
        val name = target.copy(scope = link.successor).commitName(link.successorRootId)
        val late = SyncCommit.create(next.scope, listOf(next.id), shared(next.content.collections.single().rename("Late")))
        var inserted = false
        fake.afterList = {
            if (!inserted && name in fake.names()) {
                inserted = true; fake.addCommit(late, listOf(next, late))
            }
        }
        val count = fake.uploads.size
        assertTrue(runCatching { chainReader(fake).sendCheckpoint(dir, listOf(next)) }.isFailure)
        assertTrue(inserted)
        assertEquals(listOf(name), fake.uploads.drop(count))
        assertEquals(late, chainReader(fake).observe().chain.readyHead())
    } }

    @Test fun chainPublicationEpochRaceRetainsUploadedEditWithoutSuccessReceipt() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        val edit = SyncCommit.create(next.scope, listOf(next.id), shared(next.content.collections.single().rename("Late edit")))
        val name = target.copy(scope = next.scope).commitName(edit.id)
        val successor = nextRoot(next)
        var inserted = false
        fake.afterList = {
            if (!inserted && name in fake.names()) {
                inserted = true; fake.addCommit(successor, listOf(successor)); fake.addLink(SyncEpochLink.from(next))
            }
        }
        assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(next, edit), setOf(next.id)) }.isFailure)
        assertTrue(inserted); assertTrue(name in fake.names())
        val after = chainReader(fake).observe().chain
        assertEquals(successor.scope, after.activeScope)
        assertEquals(setOf(edit.id), after.ledgers.last().uncoveredOldIds)
    } }

    @Test fun chainPublicationRechecksAccountBeforeFirstCreate() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, next) = recoveredChain(fake, dir)
        var account = target.accountId
        val writer = SyncRemoteChain.open(target, "debug", fake) { account }
        val initial = fake.listCount.get(); val count = fake.uploads.size
        fake.afterList = { n -> if (n == initial + 4) account = "other" }
        val edit = SyncCommit.create(next.scope, listOf(next.id), shared(next.content.collections.single().rename("Edit")))
        assertTrue(runCatching { writer.sendActive(dir, listOf(next, edit), setOf(next.id)) }.isFailure)
        assertEquals("other", account)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainPublicationRejectsMissingHistoricalOriginalAndUploadsNewOriginalBeforeEdit() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1,2))
        archive(fake).send(dir, listOf(start))
        val middle = nextRoot(start); fake.addCommit(middle, listOf(middle)); fake.addLink(SyncEpochLink.from(start))
        val cleared = SyncCommit.create(middle.scope, listOf(middle.id), shared(middle.content.collections.single().copy(values = listOf(fixture.values.first()))))
        fake.addCommit(cleared, listOf(middle, cleared))
        val next = nextRoot(cleared); fake.addCommit(next, listOf(next)); fake.addLink(SyncEpochLink.from(cleared))
        val newContent = imageRoot(dir, byteArrayOf(3,4)).content
        val edit = SyncCommit.create(next.scope, listOf(next.id), newContent)
        val oldHash = start.content.imageHashes.single()
        val newHash = newContent.imageHashes.single()
        fake.hide = { it.name == target.imageName(oldHash) }
        val count = fake.uploads.size
        val writer = chainReader(fake)
        assertTrue(runCatching { writer.sendActive(dir, listOf(next, edit), setOf(next.id)) }.isFailure)
        assertEquals(count, fake.uploads.size)
        fake.hide = { false }
        val receipt = writer.sendActive(dir, listOf(next, edit), setOf(next.id))
        assertEquals(setOf(oldHash, newHash), receipt.observation.chain.requiredImageHashes)
        assertEquals(listOf(target.imageName(newHash), target.copy(scope = next.scope).commitName(edit.id)), fake.uploads.drop(count))
    } }

    private suspend fun SyncRemoteChain.sendPredecessor(dir: File, local: List<SyncCommit>, verified: Set<String>) =
        publishPredecessor(local.first().scope, local, verified, dir) { File(dir, it) }

    private suspend fun SyncRemoteChain.sendChainRecovery(dir: File, proposal: SyncRecoveryPreparation.Candidate) =
        publishRecovery(proposal, dir) { File(dir, it) }

    @Test fun chainRecoversLatePredecessorUploadAfterEarlierVerifiedRecovery() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (earlier, next) = recoveredChain(fake, dir)
        val baseline = chainReader(fake).observe().chain
        val known = SyncChainManifest.from(baseline)
        val old = baseline.histories[1]
        val late = SyncCommit.create(earlier.commit.scope, listOf(earlier.commit.id),
            shared(earlier.commit.content.collections.single().rename("Offline rename")))
        val online = SyncCommit.create(next.scope, listOf(next.id),
            shared(next.content.collections.single().text(fixture.fields.first().id, "Online title")))
        val a = chainReader(fake, known); val b = chainReader(fake, known)
        a.sendActive(dir, listOf(next, online), setOf(next.id))
        val uploaded = b.sendPredecessor(dir, old + late, old.map { it.id }.toSet())
        assertEquals(setOf(late.id), uploaded.observation.chain.ledgers.last().uncoveredOldIds)
        assertTrue(late.id in uploaded.verifiedLocalIds)
        assertNull(uploaded.observation.chain.readyHead()) // uploaded does NOT mean recovered
        val proposal = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val final = b.sendChainRecovery(dir, proposal).observation.chain
        assertEquals(listOf(earlier.proof), final.ledgers.first().proofs)
        assertEquals(listOf(proposal.proof), final.ledgers.last().proofs)
        assertEquals(proposal.commit, final.readyHead())
        assertEquals(shared(fixture.rename("Offline rename").text(fixture.fields.first().id, "Online title")
            .text(fixture.fields.last().id, "Offline")), proposal.commit.content)
        assertEquals(SyncRecoveryPreparation.NothingToRecover, a.prepareRecovery())
        val count = fake.uploads.size
        assertEquals(proposal.proof, a.sendChainRecovery(dir, proposal).proof)
        b.sendPredecessor(dir, old + late, old.map { it.id }.toSet())
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainRecoveryInterruptedMarkerAndResultRemainRepeatSafe() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); recoverySetup(fake, dir)
        val a = chainReader(fake); val known = SyncChainManifest.from(a.observe().chain)
        val proposal = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val link = known.links.last(); val marker = recoveries(fake, link).name(proposal.proof)
        val result = target.copy(scope = proposal.commit.scope).commitName(proposal.commit.id)
        fake.failAfterName = marker
        assertTrue(runCatching { a.sendChainRecovery(dir, proposal) }.isFailure)
        val b = chainReader(fake, known)
        assertTrue(runCatching { b.observe() }.isFailure)
        assertTrue(runCatching { b.receive(store) }.isFailure)
        assertEquals(proposal, b.prepareRecovery())
        assertTrue(result !in fake.names())
        fake.failAfterName = result
        assertTrue(runCatching { b.sendChainRecovery(dir, proposal) }.isFailure)
        fake.failAfterName = null
        assertEquals(proposal.commit, b.sendChainRecovery(dir, proposal).observation.chain.readyHead())
        assertEquals(1, fake.names().count { it == marker }); assertEquals(1, fake.names().count { it == result })
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("sync-recovery-") })
    } }

    @Test fun chainPendingHistoricalRecoveryAndLaterBranchesCanMergeAndRecoverAgain() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (earlier, next) = recoveredChain(fake, dir)
        val a = chainReader(fake); val baseline = a.observe().chain
        val old = baseline.histories[1]
        val late = SyncCommit.create(earlier.commit.scope, listOf(earlier.commit.id),
            shared(earlier.commit.content.collections.single().rename("First late edit")))
        a.sendPredecessor(dir, old + late, old.map { it.id }.toSet())
        val proposal = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val link = baseline.ledgers.last().transition.link
        val marker = "${target.prefix}${link.source.profileId}-${link.source.epochId}-recovery-${proposal.proof.id}.bin"
        fake.failAfterName = marker
        assertTrue(runCatching { a.sendChainRecovery(dir, proposal) }.isFailure)
        fake.failAfterName = null
        // Another replica's in-flight old and new uploads arrive after the marker.
        val oldLater = SyncCommit.create(late.scope, listOf(late.id), shared(late.content.collections.single()
            .text(fixture.fields.last().id, "More offline notes")))
        val nextLater = SyncCommit.create(next.scope, listOf(next.id), shared(next.content.collections.single()
            .text(fixture.fields.first().id, "Online title")))
        fake.addCommit(oldLater, old + listOf(late, oldLater))
        fake.addCommit(nextLater, listOf(next, nextLater))
        assertEquals(proposal, a.prepareRecovery())
        val completed = a.sendChainRecovery(dir, proposal).observation.chain
        assertEquals(setOf(oldLater.id), completed.ledgers.last().uncoveredOldIds)
        assertEquals(setOf(next, nextLater, proposal.commit), completed.activeHistory.toSet())
        val merge = SyncHistory.plan(next.scope, completed.activeHistory) as SyncPlan.Ready
        assertTrue(merge.newCommit)
        assertTrue(runCatching { a.sendActive(dir, completed.activeHistory + merge.commit,
            completed.activeHistory.map { it.id }.toSet()) }.isFailure)
        a.publishRecoveryMerge(merge.commit, dir) { File(dir, it) }
        val second = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        assertEquals(proposal.proof.id, second.proof.previousProofId)
        val final = a.sendChainRecovery(dir, second).observation.chain
        assertEquals(listOf(earlier.proof), final.ledgers.first().proofs)
        assertEquals(listOf(proposal.proof, second.proof), final.ledgers.last().proofs)
        assertEquals(shared(fixture.rename("First late edit").text(fixture.fields.first().id, "Online title")
            .text(fixture.fields.last().id, "More offline notes")), final.readyHead()?.content)
    } }

    @Test fun chainRecoveryRefusesStaleCompetingAndEarlierPendingProposalsBeforeWriting() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val a = chainReader(fake); val first = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val later = SyncCommit.create(late.scope, listOf(late.id), shared(late.content.collections.single().rename("Later")))
        a.sendPredecessor(dir, listOf(root, late, later), setOf(root.id, late.id))
        val second = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val count = fake.uploads.size
        assertTrue(runCatching { a.sendChainRecovery(dir, first) }.isFailure)
        fake.addProof(remote.link, first.proof); fake.addProof(remote.link, second.proof)
        assertTrue(runCatching { a.prepareRecovery() }.isFailure)
        assertTrue(runCatching { a.sendChainRecovery(dir, second) }.isFailure)
        assertEquals(count, fake.uploads.size)
        fake.remove(remote.name(second.proof))
        val successor = nextRoot(root)
        val orphan = nextRoot(successor)
        fake.addCommit(orphan, listOf(orphan)); fake.addLink(SyncEpochLink.from(successor))
        assertTrue(runCatching { a.prepareRecovery() }.isFailure)
        assertTrue(runCatching { a.sendChainRecovery(dir, first) }.isFailure)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainPredecessorPublicationRejectsWrongScopeUnverifiedRecoveryAndRetiredIdentity() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val removed = child(shared())
        archive(fake).send(dir, listOf(root, removed))
        val middle = nextRoot(removed); fake.addCommit(middle, listOf(middle)); fake.addLink(SyncEpochLink.from(removed))
        val next = nextRoot(middle); fake.addCommit(next, listOf(next)); fake.addLink(SyncEpochLink.from(middle))
        val a = chainReader(fake); val count = fake.uploads.size
        val bad = SyncCommit.create(middle.scope, listOf(middle.id), root.content)
        assertTrue(runCatching { a.sendPredecessor(dir, listOf(middle, bad), setOf(middle.id)) }.isFailure)
        val old = SyncCommit.create(root.scope, listOf(removed.id), removed.content)
        assertTrue(runCatching { a.sendPredecessor(dir, listOf(root, removed, old), setOf(root.id, removed.id)) }.isFailure)
        val forged = SyncCommit.create(middle.scope, listOf(middle.id), middle.content, SyncCommitKind.RECOVERY, root.id)
        assertTrue(runCatching { a.sendPredecessor(dir, listOf(middle, forged), setOf(middle.id)) }.isFailure)
        assertTrue(runCatching { a.sendPredecessor(dir, listOf(next), setOf(next.id)) }.isFailure)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainRecoveryUploadsLateOriginalBeforeCommitAndReusesItForRecoveredHistory() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val initial = imageRoot(dir, byteArrayOf(1, 2, 3))
        archive(fake).send(dir, listOf(initial))
        val next = nextRoot(initial); fake.addCommit(next, listOf(next)); fake.addLink(SyncEpochLink.from(initial))
        val added = imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        val late = SyncCommit.create(initial.scope, listOf(initial.id), added.content)
        val a = chainReader(fake); val before = fake.uploads.size
        a.sendPredecessor(dir, listOf(initial, late), setOf(initial.id))
        val newHash = (late.content.imageHashes - initial.content.imageHashes).single()
        assertEquals(listOf(target.imageName(newHash), target.commitName(late.id)), fake.uploads.drop(before))
        val proposal = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val images = fake.uploads.filter { "-image-" in it }
        a.publishRecovery(proposal, dir) { error("Already verified remote originals must be reused") }
        assertEquals(images, fake.uploads.filter { "-image-" in it })
        val received = a.receive(store)
        try { assertEquals(late.content.imageHashes, received.stagedHashes) } finally { store.discard(received.draftId) }
        fake.remove(target.imageName(newHash))
        assertTrue(runCatching { a.prepareRecovery() }.isFailure)
    } }

    @Test fun chainRecoveryCannotForgetEarlierKnownProofOrSwitchAccountsBeforeWrite() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (earlier, _) = recoveredChain(fake, dir)
        val baseline = chainReader(fake).observe().chain
        val old = baseline.histories[1]
        val late = SyncCommit.create(earlier.commit.scope, listOf(earlier.commit.id), shared(earlier.commit.content.collections.single().rename("Late")))
        chainReader(fake).sendPredecessor(dir, old + late, old.map { it.id }.toSet())
        var account = target.accountId
        val known = SyncChainManifest.from(baseline)
        val a = SyncRemoteChain.open(target, target.namespace, fake, known) { account }
        val proposal = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val marker = recoveries(fake, known.links.first()).name(earlier.proof)
        val count = fake.uploads.size
        fake.hide = { it.name == marker }
        assertTrue(runCatching { a.sendChainRecovery(dir, proposal) }.isFailure)
        fake.hide = { false }
        account = "other"
        assertTrue(runCatching { a.sendChainRecovery(dir, proposal) }.isFailure)
        assertEquals(count, fake.uploads.size)
    } }

    @Test fun chainIdenticalConcurrentRecoveryProposalsAreIdempotent() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); recoverySetup(fake, dir)
        val a = chainReader(fake); val b = chainReader(fake)
        val proposal = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val start = fake.listCount.get(); val arrived = AtomicInteger(); val gate = CompletableDeferred<Unit>()
        fake.afterList = { n -> if (n <= start + 2) { if (arrived.incrementAndGet() == 2) gate.complete(Unit); withTimeout(10_000) { gate.await() } } }
        coroutineScope { val one = async { runCatching { a.sendChainRecovery(dir, proposal) } }; val two = async { runCatching { b.sendChainRecovery(dir, proposal) } }; one.await(); two.await() }
        fake.afterList = { }
        val final = a.sendChainRecovery(dir, proposal).observation.chain
        assertEquals(listOf(proposal.proof), final.ledgers.single().proofs)
        assertEquals(proposal.commit, final.readyHead())
        assertTrue(final.ledgers.single().uncoveredOldIds.isEmpty())
    } }

    @Test fun chainRecoveryMergeMaterializesOnlyExactAutomaticMergeAndRetainsConflicts() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (_, late) = recoverySetup(fake, dir)
        val a = chainReader(fake)
        val branch = child(shared(fixture.rename("Other old edit")))
        a.sendPredecessor(dir, listOf(root, branch), setOf(root.id))
        val observed = a.observe().chain
        val graph = observed.ledgers.last().transition.oldHistory
        val merge = SyncHistory.plan(root.scope, graph) as SyncPlan.Ready
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.OLD_NOT_MATERIALIZED), a.prepareRecovery())
        val count = fake.uploads.size
        val forged = SyncCommit.create(root.scope, listOf(late.id, branch.id), late.content)
        assertTrue(runCatching { a.publishRecoveryMerge(forged, dir) { File(dir, it) } }.isFailure)
        assertTrue(runCatching { a.publishRecoveryMerge(branch, dir) { File(dir, it) } }.isFailure)
        assertEquals(count, fake.uploads.size)
        a.publishRecoveryMerge(merge.commit, dir) { File(dir, it) }
        assertTrue(a.prepareRecovery() is SyncRecoveryPreparation.Candidate)
        val conflicting = child(shared(fixture.rename("Conflicting old edit")))
        a.sendPredecessor(dir, listOf(root, conflicting), setOf(root.id))
        assertEquals(SyncRecoveryPreparation.Blocked(SyncRecoveryBlock.OLD_NOT_MATERIALIZED), a.prepareRecovery())
        assertTrue(a.observe().chain.readyHead() == null)
    } }

    @Test fun chainRecoveryPreflightsPhysicalMarkerLimitBeforeWritingAnotherProposal() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val a = chainReader(fake)
        val first = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        a.sendChainRecovery(dir, first)
        val later = SyncCommit.create(late.scope, listOf(late.id), shared(late.content.collections.single().rename("More old work")))
        a.sendPredecessor(dir, listOf(root, late, later), setOf(root.id, late.id))
        repeat(SyncRecoveryProof.MAX_OBSERVATIONS - 1) { fake.addProof(remote.link, first.proof) }
        val second = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        val count = fake.uploads.size
        assertTrue(runCatching { a.sendChainRecovery(dir, second) }.isFailure)
        assertEquals(count, fake.uploads.size)
        assertTrue(remote.name(second.proof) !in fake.names())
        assertEquals(setOf(later.id), a.observe().chain.ledgers.single().uncoveredOldIds)
    } }

    @Test fun chainRecoveryPreflightsPhysicalCommitLimitBeforePublishingMarker() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val (remote, late) = recoverySetup(fake, dir)
        val next = nextRoot(root)
        val a = chainReader(fake)
        val candidate = a.prepareRecovery() as SyncRecoveryPreparation.Candidate
        repeat(SyncGraph.MAX_OBSERVATIONS - 1) { fake.addCommit(next, listOf(next)) }
        val count = fake.uploads.size
        assertTrue(runCatching { a.sendChainRecovery(dir, candidate) }.isFailure)
        assertEquals(count, fake.uploads.size)
        assertTrue(remote.name(candidate.proof) !in fake.names())
        assertEquals(setOf(late.id), a.observe().chain.ledgers.single().uncoveredOldIds)
    } }


    private suspend fun staleChain(fake: FakeDrive, start: SyncCommit = root): SyncEpochChain {
        fake.addCommit(start, listOf(start))
        val middle = nextRoot(start); val last = nextRoot(middle)
        fake.addCommit(middle, listOf(middle)); fake.addLink(SyncEpochLink.from(start))
        fake.addCommit(last, listOf(last)); fake.addLink(SyncEpochLink.from(middle))
        return chainReader(fake).observe().chain
    }

    private fun stalePacket(chain: SyncEpochChain, local: List<SyncCommit>): SyncStaleRecoveryPackage {
        val applied = local.last()
        val row = SyncEnrollmentRow(accountId = target.accountId, namespace = target.namespace, profileId = scope.profileId,
            epochId = scope.epochId, replicaId = syncId(3), appliedCommitId = applied.id, appliedStateId = syncId(4),
            journalRevision = 1, protocolVersion = SyncCommit.VERSION)
        val fence = SyncChainReadFence.begin(scope, syncId(5)).remember(target, chain.staleAcceptances.flatMap {
            listOf(target.staleAcceptanceName(it.proof.id), target.copy(scope = it.commit.scope).commitName(it.commit.id))
        })
        val obs = SyncChainObservation(target, chain, fence.readId)
        val snapshot = SyncJournalSnapshot(row, local, local.drop(1).map { it.id }.toSet(), SyncHistory.plan(scope, local), chainReadFence = fence)
        val review = snapshot.copy(localChain = SyncLocalChain(snapshot.chainObservationRow(obs), null, emptyList())).prepareStaleRecovery(obs)
        return SyncStaleRecoveryPackage.prepare(review)
    }

    private fun FakeDrive.addStale(packet: SyncStaleRecoveryPackage, bytes: ByteArray = packet.encode()) = add(
        target.staleProposalName(packet.id), bytes, mapOf("syncStaleProposal" to "1", "hash" to packet.id))

    private suspend fun SyncRemoteChain.sendStale(dir: File, packet: SyncStaleRecoveryPackage) =
        publishStalePackage(packet, dir) { File(dir, it) }

    @Test fun staleProposalTransferDoesNotChangeTheChainOrAcknowledgeOldCommits() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val chain = staleChain(fake); val sender = chainReader(fake); val receiver = chainReader(fake)
        val late = child(shared(fixture.rename("Offline proposal")))
        val packet = stalePacket(chain, listOf(root, late))
        val before = SyncChainManifest.from(chain)
        assertEquals(SyncStalePackagePublication(target, packet.id), sender.sendStale(dir, packet))
        assertEquals(setOf(packet.id), receiver.listStalePackages())
        val got = receiver.receiveStalePackage(packet.id, store)
        try {
            assertEquals(packet.id, got.proposal.id); assertEquals(late.content, got.proposal.content)
            assertEquals(setOf(late.id), got.proposal.coveredCandidateIds); assertTrue(got.stagedHashes.isEmpty())
            assertEquals(before, SyncChainManifest.from(receiver.observe().chain))
            assertFalse(fake.names().contains(target.commitName(late.id)))
            val fence = SyncChainReadFence.begin(scope, syncId(6)).remember(target, fake.names())
            fence.requireCovered(target, chain, fence.readId)
        } finally { store.discard(got.draftId) }
        assertEquals(listOf(target.staleProposalName(packet.id)), fake.uploads)
    } }

    @Test fun staleProposalLostResponseRetriesExactBytesWithoutAnotherUpload() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val chain = staleChain(fake); val remote = chainReader(fake)
        val packet = stalePacket(chain, listOf(root, child(shared(fixture.rename("Retry")))))
        val name = target.staleProposalName(packet.id)
        fake.failAfterName = name
        assertTrue(runCatching { remote.sendStale(dir, packet) }.isFailure)
        fake.failAfterName = null
        assertEquals(packet.id, remote.sendStale(dir, packet).packageId)
        assertEquals(listOf(name), fake.uploads)
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("sync-stale-") })
    } }

    @Test fun staleProposalIdenticalDuplicatesAreVerifiedAndTamperedDuplicatesReject() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val chain = staleChain(fake); val remote = chainReader(fake)
        val packet = stalePacket(chain, listOf(root, child(shared(fixture.rename("Duplicate")))))
        fake.omitChecksums = true
        fake.addStale(packet); fake.addStale(packet)
        val got = remote.receiveStalePackage(packet.id, store)
        store.discard(got.draftId)
        assertEquals(setOf(packet.id), remote.listStalePackages())
        fake.addStale(packet, packet.encode().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
        assertTrue(runCatching { remote.receiveStalePackage(packet.id, store) }.isFailure)
        assertTrue(runCatching { remote.sendStale(dir, packet) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        assertEquals(SyncChainManifest.from(chain), SyncChainManifest.from(remote.observe().chain))
    } }

    @Test fun staleMailboxRetainsObsoleteProposalsWithoutBlockingNewOnes() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val chain = staleChain(fake); val remote = chainReader(fake)
        val late = child(shared(fixture.rename("Offline"))); val old = stalePacket(chain, listOf(root, late))
        remote.sendStale(dir, old)
        val current = requireNotNull(chain.readyHead())
        val online = SyncCommit.create(current.scope, listOf(current.id), shared(fixture.text(fixture.fields.last().id, "Online")))
        fake.addCommit(online, chain.activeHistory + online)
        assertEquals(setOf(old.id), remote.listStalePackages())
        assertTrue(runCatching { remote.receiveStalePackage(old.id, store) }.isFailure)
        assertTrue(runCatching { remote.sendStale(dir, old) }.isFailure)
        val fresh = stalePacket(remote.observe().chain, listOf(root, late))
        assertTrue(fresh.id != old.id); remote.sendStale(dir, fresh)
        val got = remote.receiveStalePackage(fresh.id, store)
        try { assertEquals(shared(fixture.rename("Offline").text(fixture.fields.last().id, "Online")), got.proposal.content) }
        finally { store.discard(got.draftId) }
        assertEquals(setOf(old.id, fresh.id), remote.listStalePackages())
        fake.hide = { it.name == target.staleProposalName(old.id) }
        assertTrue(runCatching { remote.listStalePackages(setOf(old.id, fresh.id)) }.isFailure)
        assertEquals(online, remote.observe().chain.readyHead())
    } }

    @Test fun staleProposalUploadRequiresHistoricalOriginalsBeforeMarkerAndStagesOnlyMissing() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1, 2, 3))
        val firstHash = start.content.imageHashes.single()
        fake.add(target.imageName(firstHash), File(dir, firstHash).readBytes())
        val chain = staleChain(fake, start); val remote = chainReader(fake)
        val extra = imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(4, 5, 6))
        val added = SyncCommit.create(scope, listOf(start.id), extra.content)
        val removed = SyncCommit.create(scope, listOf(added.id), start.content)
        val packet = stalePacket(chain, listOf(start, added, removed))
        val historical = (packet.requiredImageHashes - firstHash).single()
        assertFalse(historical in packet.content.imageHashes)
        remote.sendStale(dir, packet)
        assertEquals(listOf(target.imageName(historical), target.staleProposalName(packet.id)), fake.uploads)
        val got = remote.receiveStalePackage(packet.id, store)
        try {
            assertEquals(packet.requiredImageHashes, got.stagedHashes)
            for (hash in got.stagedHashes) {
                assertNull(store.find(hash)); assertTrue(File(dir, hash).readBytes().contentEquals(requireNotNull(store.find(hash, got.draftId)).readBytes()))
            }
            store.exclusive { store.install(setOf(firstHash), got.draftId) }
        } finally { store.discard(got.draftId) }
        val again = remote.receiveStalePackage(packet.id, store)
        try { assertEquals(setOf(historical), again.stagedHashes) } finally { store.discard(again.draftId) }
        remote.publishStalePackage(packet, dir) { error("Reuse verified originals") }
        fake.remove(target.imageName(historical))
        assertTrue(runCatching { remote.receiveStalePackage(packet.id, store) }.isFailure)
        assertTrue(runCatching { remote.sendStale(dir, packet) }.isFailure)
        assertEquals(2, fake.uploads.size)
    } }

    @Test fun staleProposalMissingLocalOriginalRefusesBeforeAnyWriteAndCancelledReceiveDiscardsDraft() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1, 2, 3))
        val firstHash = start.content.imageHashes.single(); fake.add(target.imageName(firstHash), File(dir, firstHash).readBytes())
        val chain = staleChain(fake, start); val remote = chainReader(fake)
        val added = SyncCommit.create(scope, listOf(start.id), imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(7, 8, 9)).content)
        val packet = stalePacket(chain, listOf(start, added)); val extra = (packet.requiredImageHashes - firstHash).single()
        assertTrue(runCatching { remote.publishStalePackage(packet, dir) { File(dir, "missing") } }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        remote.sendStale(dir, packet)
        val unrelated = syncId(100); store.stage(unrelated, byteArrayOf(10, 11, 12).inputStream())
        fake.cancelReadName = target.imageName(extra)
        assertTrue(runCatching { remote.receiveStalePackage(packet.id, store) }.exceptionOrNull() is CancellationException)
        assertEquals(setOf(unrelated), File(dir, "drafts").listFiles().orEmpty().map { it.name }.toSet())
        assertNull(store.find(firstHash)); assertNull(store.find(extra))
    } }

    @Test fun staleProposalCannotReportSuccessWhenCurrentChainChangesAfterUpload() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val chain = staleChain(fake); val remote = chainReader(fake)
        val packet = stalePacket(chain, listOf(root, child(shared(fixture.rename("Offline")))))
        val current = requireNotNull(chain.readyHead()); val online = SyncCommit.create(current.scope, listOf(current.id), shared(fixture.rename("Online")))
        var advanced = false
        fake.afterList = { if (!advanced && target.staleProposalName(packet.id) in fake.names()) {
            advanced = true; fake.addCommit(online, chain.activeHistory + online)
        } }
        assertTrue(runCatching { remote.sendStale(dir, packet) }.isFailure)
        fake.afterList = { }
        assertTrue(advanced); assertEquals(setOf(packet.id), remote.listStalePackages())
        assertEquals(online, remote.observe().chain.readyHead())
        assertEquals(listOf(target.staleProposalName(packet.id)), fake.uploads)
    } }

    @Test fun staleMailboxCapacityRejectsAdditionalProposalBeforeWriting() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val chain = staleChain(fake); val remote = chainReader(fake)
        val packet = stalePacket(chain, listOf(root, child(shared(fixture.rename("No room")))))
        repeat(SyncRemoteStalePackages.MAX_OBSERVATIONS) { fake.addStale(packet) }
        val another = stalePacket(chain, listOf(root, child(shared(fixture.rename("Different")))))
        assertTrue(runCatching { remote.sendStale(dir, another) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        assertEquals(packet.id, remote.sendStale(dir, packet).packageId)
        assertTrue(fake.uploads.isEmpty())
    } }

    @Test fun staleProposalAccountChangeBeforeCreateRejectsPublication() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val chain = staleChain(fake)
        val packet = stalePacket(chain, listOf(root, child(shared(fixture.rename("Account guard")))))
        var account = target.accountId
        val remote = SyncRemoteChain.open(target, target.namespace, fake) { account }
        fake.afterList = { account = "different-account" }
        assertTrue(runCatching { remote.sendStale(dir, packet) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
    } }
    private fun FakeDrive.addAcceptance(plan: SyncStaleAcceptancePlan) = add(target.staleAcceptanceName(plan.proof.id),
        plan.proof.encode(), mapOf("syncStaleAcceptance" to "1", "hash" to plan.proof.id))

    @Test fun completedStaleResultRequiresExactMarkerPackageAndActualCommitBytes() = runBlocking<Unit> { withDirectory { _, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val late = child(shared(fixture.rename("Recovered")))
        val packet = stalePacket(base, listOf(root, late))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        fake.addAcceptance(plan)
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.addCommit(plan.commit, base.activeHistory + plan.commit)
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.addStale(packet); fake.addAcceptance(plan) // equivalent physical duplicate
        val complete = reader.observe().chain
        assertEquals(plan.commit, complete.readyHead()); assertEquals(plan.proof, complete.acceptedStale!!.proof)
        assertEquals(setOf(root, late), complete.retainedHistories.first().toSet())
        assertEquals(base.histories.first(), complete.histories.first())
        val known = SyncChainManifest.from(complete)
        fake.remove(target.staleAcceptanceName(plan.proof.id))
        assertTrue(runCatching { reader.observe() }.isFailure)
        assertTrue(runCatching { chainReader(fake, known).observe() }.isFailure)
        fake.addAcceptance(plan)
        fake.remove(target.staleProposalName(packet.id))
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.addStale(packet)
        assertEquals(known, SyncChainManifest.from(chainReader(fake, known).observe().chain))
    } }

    @Test fun staleResultReaderRefusesCompetingOrDamagedAcceptanceAndChangedMailboxListing() = runBlocking<Unit> { withDirectory { _, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val a = stalePacket(base, listOf(root, child(shared(fixture.rename("First")))))
        val b = stalePacket(base, listOf(root, child(shared(fixture.rename("Other")))))
        val pa = SyncStaleAcceptancePlan.prepare(target, base, a.encode())
        val pb = SyncStaleAcceptancePlan.prepare(target, base, b.encode())
        fake.addStale(a); fake.addAcceptance(pa); fake.addCommit(pa.commit, base.activeHistory + pa.commit)
        fake.addAcceptance(pb)
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.remove(target.staleAcceptanceName(pb.proof.id))
        val bad = fake.addAcceptance(pa); fake.replace(bad, byteArrayOf(1, 2, 3))
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.remove(target.staleAcceptanceName(pa.proof.id)); fake.addAcceptance(pa)
        val initial = fake.listCount.get()
        fake.afterList = { n -> if (n == initial + 1) fake.hide = { it.name == target.staleProposalName(a.id) } }
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.afterList = {}; fake.hide = { false }
        assertEquals(pa.commit, reader.observe().chain.readyHead())
    } }

    @Test fun acceptedOldImageIsStillDownloadedAfterItWasRemovedFromImportedContent() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1, 2, 3)); val firstHash = start.content.imageHashes.single()
        fake.add(target.imageName(firstHash), File(dir, firstHash).readBytes())
        val base = staleChain(fake, start)
        val added = SyncCommit.create(scope, listOf(start.id), imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(7, 8, 9)).content)
        val removed = SyncCommit.create(scope, listOf(added.id), start.content)
        val packet = stalePacket(base, listOf(start, added, removed)); val historical = (packet.requiredImageHashes - firstHash).single()
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        fake.addStale(packet); fake.addAcceptance(plan); fake.addCommit(plan.commit, base.activeHistory + plan.commit)
        val reader = chainReader(fake)
        assertTrue(runCatching { reader.observe() }.isFailure)
        fake.add(target.imageName(historical), File(dir, historical).readBytes())
        val received = reader.receive(store)
        try {
            assertEquals(plan.commit, received.observation.chain.readyHead())
            assertEquals(setOf(firstHash, historical), received.stagedHashes)
            assertFalse(historical in plan.commit.content.imageHashes)
            assertTrue(File(dir, historical).readBytes().contentEquals(requireNotNull(store.find(historical, received.draftId)).readBytes()))
            assertNull(store.find(historical))
        } finally { store.discard(received.draftId) }
    } }

    @Test fun ordinaryActivePublicationAfterVerifiedStaleRecoveryPreservesProofAndReversion() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Recovered")))))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        fake.addStale(packet); fake.addAcceptance(plan); fake.addCommit(plan.commit, base.activeHistory + plan.commit)
        val accepted = reader.observe().chain
        val reverted = SyncCommit.create(plan.commit.scope, listOf(plan.commit.id), root.content)
        val published = reader.publishActive(accepted.activeScope, accepted.activeHistory + reverted,
            accepted.activeHistory.map { it.id }.toSet(), dir) { error("No images") }
        assertEquals(reverted, published.observation.chain.readyHead())
        assertEquals(plan.proof, published.observation.chain.acceptedStale!!.proof)
        assertEquals(setOf(plan.proof.submittedIds.single()), requireNotNull(published.observation.chain.acceptedStale).packet.coveredCandidateIds)
        assertNotNull(published.observation.chain.checkpoint(reverted.id, published.observation.chain.activeHistory.map { it.id }.toSet(), false))
        assertTrue(runCatching { reader.prepareRecovery() }.isFailure)
        assertEquals(listOf(target.copy(scope = reverted.scope).commitName(reverted.id)), fake.uploads)
    } }


    @Test fun staleAcceptancePublishesExactMarkerThenResultAndRetriesWithoutWrites() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Recovered by publication")))))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        assertNull(reader.preparePendingStaleAcceptance())
        assertTrue(runCatching { reader.publishStaleAcceptance(plan, dir) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        reader.sendStale(dir, packet)
        val marker = target.staleAcceptanceName(plan.proof.id)
        val result = target.copy(scope = plan.commit.scope).commitName(plan.commit.id)
        val receipt = reader.publishStaleAcceptance(plan, dir)
        assertEquals(plan.proof, receipt.proof); assertEquals(plan.commit, receipt.observation.chain.readyHead())
        assertEquals(listOf(target.staleProposalName(packet.id), marker, result), fake.uploads)
        assertTrue(fake.bytes(marker).contentEquals(plan.proof.encode()))
        assertTrue(fake.bytes(result).contentEquals(SyncWireCommit.encode(plan.commit, (base.activeHistory + plan.commit).associateBy { it.id })))
        val reopened = chainReader(fake, SyncChainManifest.from(receipt.observation.chain))
        assertNull(reopened.preparePendingStaleAcceptance())
        assertEquals(plan.proof, reopened.publishStaleAcceptance(plan, dir).proof)
        assertEquals(3, fake.uploads.size)
    } }

    @Test fun lostStaleAcceptanceMarkerResponseCanResumeOnAnotherInstanceWithoutCachedPlan() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val writer = chainReader(fake)
        val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Offline edit")))))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        writer.sendStale(dir, packet)
        val marker = target.staleAcceptanceName(plan.proof.id)
        fake.failAfterName = marker
        assertTrue(runCatching { writer.publishStaleAcceptance(plan, dir) }.isFailure)
        assertEquals(1, fake.uploads.count { it == marker })
        assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
        fake.failAfterName = null
        val restarted = chainReader(fake, SyncChainManifest.from(base))
        val restored = requireNotNull(restarted.preparePendingStaleAcceptance())
        assertEquals(plan.proof, restored.proof); assertEquals(plan.commit, restored.commit)
        assertEquals(plan.commit, restarted.publishStaleAcceptance(restored, dir).observation.chain.readyHead())
        assertEquals(1, fake.uploads.count { it == marker })
        assertEquals(3, fake.uploads.size)
    } }

    @Test fun lostStaleAcceptanceResultResponseIsRecognizedOnlyAfterFullVerification() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val writer = chainReader(fake)
        val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Lost result reply")))))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        writer.sendStale(dir, packet)
        val result = target.copy(scope = plan.commit.scope).commitName(plan.commit.id)
        fake.failAfterName = result
        assertTrue(runCatching { writer.publishStaleAcceptance(plan, dir) }.isFailure)
        fake.failAfterName = null
        val restarted = chainReader(fake)
        assertNull(restarted.preparePendingStaleAcceptance())
        assertEquals(plan.commit, restarted.publishStaleAcceptance(plan, dir).observation.chain.readyHead())
        assertEquals(1, fake.uploads.count { it == result })
        assertEquals(3, fake.uploads.size)
    } }

    @Test fun pendingStaleAcceptancePreservesNewerIndependentBranchAndExplicitConflict() = runBlocking<Unit> { withDirectory { dir, _ ->
        for (conflicting in listOf(false, true)) {
            val fake = FakeDrive(); val base = staleChain(fake); val writer = chainReader(fake)
            val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Recovered name")))))
            val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
            writer.sendStale(dir, packet)
            val result = target.copy(scope = plan.commit.scope).commitName(plan.commit.id)
            fake.failBeforeName = result
            assertTrue(runCatching { writer.publishStaleAcceptance(plan, dir) }.isFailure)
            val head = requireNotNull(base.readyHead())
            val other = SyncCommit.create(head.scope, listOf(head.id), shared(if (conflicting) fixture.rename("Online name")
                else fixture.text(fixture.fields.last().id, "New online notes")))
            fake.addCommit(other, base.activeHistory + other)
            fake.failBeforeName = null
            val restarted = chainReader(fake)
            val pending = requireNotNull(restarted.preparePendingStaleAcceptance())
            val final = restarted.publishStaleAcceptance(pending, dir).observation.chain
            assertTrue(final.activeHistory.containsAll(listOf(other, plan.commit)))
            assertEquals(plan.proof, final.acceptedStale!!.proof)
            val merged = SyncHistory.plan(final.activeScope, final.activeHistory)
            if (conflicting) assertTrue(merged is SyncPlan.Conflict)
            else {
                val ready = merged as SyncPlan.Ready
                assertTrue(ready.newCommit)
                assertEquals(shared(fixture.rename("Recovered name").text(fixture.fields.last().id, "New online notes")), ready.commit.content)
            }
            assertEquals(1, fake.uploads.count { it == result })
        }
    } }

    @Test fun staleAcceptanceRefusesObsoleteUnmarkedProposalAndWrongAccountBeforeWriting() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val writer = chainReader(fake)
        val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Obsolete")))))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        writer.sendStale(dir, packet)
        val head = requireNotNull(base.readyHead())
        val newer = SyncCommit.create(head.scope, listOf(head.id), shared(fixture.rename("Newer")))
        fake.addCommit(newer, base.activeHistory + newer)
        assertTrue(runCatching { writer.publishStaleAcceptance(plan, dir) }.isFailure)
        assertEquals(newer, writer.observe().chain.readyHead())
        assertEquals(listOf(target.staleProposalName(packet.id)), fake.uploads)
        val otherTarget = target.copy(accountId = "other-account")
        val otherReader = SyncRemoteChain.open(otherTarget, target.namespace, fake) { otherTarget.accountId }
        assertTrue(runCatching { otherReader.publishStaleAcceptance(plan, dir) }.isFailure)
        assertEquals(1, fake.uploads.size)
    } }

    @Test fun staleAcceptanceMissingHistoricalOriginalBlocksMarkerAndPendingRetry() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1, 2, 3)); val first = start.content.imageHashes.single()
        fake.add(target.imageName(first), File(dir, first).readBytes())
        val base = staleChain(fake, start); val writer = chainReader(fake)
        val added = SyncCommit.create(scope, listOf(start.id), imageRoot(dir, byteArrayOf(1, 2, 3), byteArrayOf(7, 8, 9)).content)
        val removed = SyncCommit.create(scope, listOf(added.id), start.content)
        val packet = stalePacket(base, listOf(start, added, removed)); val historical = (packet.requiredImageHashes - first).single()
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        writer.sendStale(dir, packet)
        val name = target.imageName(historical); val bytes = fake.bytes(name)
        fake.remove(name)
        val before = fake.uploads.toList()
        assertTrue(runCatching { writer.publishStaleAcceptance(plan, dir) }.isFailure)
        assertEquals(before, fake.uploads)
        fake.addAcceptance(plan)
        assertTrue(runCatching { writer.preparePendingStaleAcceptance() }.isFailure)
        assertTrue(runCatching { writer.publishStaleAcceptance(plan, dir) }.isFailure)
        assertEquals(before, fake.uploads)
        fake.add(name, bytes)
        val final = writer.publishStaleAcceptance(requireNotNull(writer.preparePendingStaleAcceptance()), dir).observation.chain
        assertTrue(historical in final.requiredImageHashes); assertFalse(historical in plan.commit.content.imageHashes)
        assertEquals(before + target.copy(scope = plan.commit.scope).commitName(plan.commit.id), fake.uploads)
    } }

    @Test fun competingPendingStaleAcceptanceAndDisappearingMarkerCannotAuthorizeResult() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val a = stalePacket(base, listOf(root, child(shared(fixture.rename("First")))))
        val b = stalePacket(base, listOf(root, child(shared(fixture.rename("Second")))))
        val pa = SyncStaleAcceptancePlan.prepare(target, base, a.encode())
        val pb = SyncStaleAcceptancePlan.prepare(target, base, b.encode())
        fake.addStale(a); fake.addStale(b); fake.addAcceptance(pa); fake.addAcceptance(pb)
        assertTrue(runCatching { reader.preparePendingStaleAcceptance() }.isFailure)
        assertTrue(runCatching { reader.publishStaleAcceptance(pa, dir) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        fake.remove(target.staleAcceptanceName(pb.proof.id))
        val marker = target.staleAcceptanceName(pa.proof.id)
        val initial = fake.listCount.get()
        fake.afterList = { n -> if (n == initial + 2) fake.remove(marker) }
        assertTrue(runCatching { reader.publishStaleAcceptance(pa, dir) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
        assertFalse(target.copy(scope = pa.commit.scope).commitName(pa.commit.id) in fake.names())
    } }

    @Test fun staleAcceptancePhysicalCommitCapacityIsCheckedBeforeMarker() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val packet = stalePacket(base, listOf(root, child(shared(fixture.rename("Capacity")))))
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        fake.addStale(packet)
        val head = requireNotNull(base.readyHead())
        repeat(SyncGraph.MAX_OBSERVATIONS - 1) { fake.addCommit(head, base.activeHistory) }
        assertTrue(runCatching { reader.publishStaleAcceptance(plan, dir) }.isFailure)
        assertTrue(fake.uploads.isEmpty()); assertFalse(target.staleAcceptanceName(plan.proof.id) in fake.names())
    } }


    @Test fun simultaneousIdenticalStaleAcceptancesCoalesceButCompetingOnesRemainBlocked() = runBlocking<Unit> { withDirectory { dir, _ ->
        for (competing in listOf(false, true)) {
            val fake = FakeDrive(); val base = staleChain(fake)
            val a = stalePacket(base, listOf(root, child(shared(fixture.rename("First recovery")))))
            val b = if (competing) stalePacket(base, listOf(root, child(shared(fixture.rename("Second recovery"))))) else a
            val pa = SyncStaleAcceptancePlan.prepare(target, base, a.encode())
            val pb = SyncStaleAcceptancePlan.prepare(target, base, b.encode())
            fake.addStale(a); if (competing) fake.addStale(b)
            val markerA = target.staleAcceptanceName(pa.proof.id); val markerB = target.staleAcceptanceName(pb.proof.id)
            val before = CompletableDeferred<Unit>(); val after = CompletableDeferred<Unit>()
            val starting = AtomicInteger(); val written = AtomicInteger()
            // Force both writers past their preflight before either create,
            // then ensure both markers actually exist before either re-reads.
            fake.beforeCreate = { name -> if (name == markerA || name == markerB) {
                if (starting.incrementAndGet() == 2) before.complete(Unit)
                withTimeout(10_000) { before.await() }
            } }
            fake.afterCreate = { name -> if (name == markerA || name == markerB) {
                if (written.incrementAndGet() == 2) after.complete(Unit)
                withTimeout(10_000) { after.await() }
            } }
            val outcomes = coroutineScope {
                val one = async { runCatching { chainReader(fake).publishStaleAcceptance(pa, dir) } }
                val two = async { runCatching { chainReader(fake).publishStaleAcceptance(pb, dir) } }
                listOf(one.await(), two.await())
            }
            fake.beforeCreate = {}; fake.afterCreate = {}
            assertEquals(2, written.get())
            val reader = chainReader(fake)
            if (competing) {
                assertTrue(outcomes.all { it.isFailure })
                assertEquals(setOf(markerA, markerB), fake.uploads.toSet())
                assertEquals(2, fake.uploads.size)
                assertTrue(runCatching { reader.observe() }.isFailure)
                assertTrue(runCatching { reader.preparePendingStaleAcceptance() }.isFailure)
            } else {
                assertEquals(2, fake.names().count { it == markerA })
                val final = reader.publishStaleAcceptance(pa, dir).observation.chain
                assertEquals(pa.commit, final.readyHead()); assertEquals(pa.proof, final.acceptedStale!!.proof)
                assertEquals(1, final.activeHistory.count { it.id == pa.commit.id })
                val uploads = fake.uploads.toList()
                assertEquals(pa.proof, reader.publishStaleAcceptance(pa, dir).proof)
                assertEquals(uploads, fake.uploads)
            }
        }
    } }


    @Test fun successiveStalePublicationsKeepEarlierProofsAndRejectMissingPriorEvidence() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val a = child(shared(fixture.text(fixture.fields[1].id, "Earlier notes")))
        val firstPacket = stalePacket(base, listOf(root, a))
        reader.sendStale(dir, firstPacket)
        val firstPlan = SyncStaleAcceptancePlan.prepare(target, base, firstPacket.encode())
        val first = reader.publishStaleAcceptance(firstPlan, dir).observation.chain
        val reverted = SyncCommit.create(first.activeScope, listOf(firstPlan.commit.id), root.content)
        val current = reader.publishActive(first.activeScope, first.activeHistory + reverted,
            first.activeHistory.map { it.id }.toSet(), dir) { error("No images") }.observation.chain
        val b = SyncCommit.create(scope, listOf(a.id), shared(fixture.text(fixture.fields[1].id, "Earlier notes").rename("New offline name")))
        val secondPacket = stalePacket(current, listOf(root, a, b))
        reader.sendStale(dir, secondPacket)
        val secondPlan = SyncStaleAcceptancePlan.prepare(target, current, secondPacket.encode())
        val second = reader.publishStaleAcceptance(secondPlan, dir).observation.chain
        assertEquals(shared(fixture.rename("New offline name")), second.readyHead()!!.content)
        assertEquals(listOf(firstPlan.proof, secondPlan.proof), second.staleAcceptances.map { it.proof })
        assertEquals(setOf(b.id), secondPlan.proof.submittedIds)
        val count = fake.uploads.size
        assertEquals(firstPlan.proof, reader.publishStaleAcceptance(firstPlan, dir).proof)
        assertEquals(secondPlan.proof, reader.publishStaleAcceptance(secondPlan, dir).proof)
        assertEquals(count, fake.uploads.size)
        val manifest = SyncChainManifest.from(second)
        fake.remove(target.staleAcceptanceName(firstPlan.proof.id))
        assertTrue(runCatching { reader.observe() }.isFailure)
        assertTrue(runCatching { chainReader(fake, manifest).observe() }.isFailure)
        fake.addAcceptance(firstPlan)
        assertEquals(manifest, SyncChainManifest.from(reader.observe().chain))
    } }

    @Test fun pendingSecondAcceptanceCanResumeFromEarlierCompletedReceipt() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val a = child(shared(fixture.rename("First")))
        val firstPacket = stalePacket(base, listOf(root, a)); reader.sendStale(dir, firstPacket)
        val firstPlan = SyncStaleAcceptancePlan.prepare(target, base, firstPacket.encode())
        val first = reader.publishStaleAcceptance(firstPlan, dir).observation.chain
        val b = SyncCommit.create(scope, listOf(a.id), shared(fixture.rename("Second")))
        val packet = stalePacket(first, listOf(root, a, b)); reader.sendStale(dir, packet)
        val plan = SyncStaleAcceptancePlan.prepare(target, first, packet.encode())
        fake.addAcceptance(plan)
        assertTrue(runCatching { reader.observe() }.isFailure)
        val reopened = chainReader(fake, SyncChainManifest.from(first))
        val pending = requireNotNull(reopened.preparePendingStaleAcceptance())
        assertEquals(plan.proof, pending.proof)
        val final = reopened.publishStaleAcceptance(pending, dir).observation.chain
        assertEquals(plan.commit, final.readyHead())
        assertEquals(listOf(firstPlan.proof, plan.proof), final.staleAcceptances.map { it.proof })
    } }

    @Test fun checkpointAfterStaleRecoveryPublishesRootAndLinkThenReplaysHistoricalProofs() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val a = child(shared(fixture.text(fixture.fields[1].id, "Earlier notes")))
        val packet = stalePacket(base, listOf(root, a)); reader.sendStale(dir, packet)
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        val accepted = reader.publishStaleAcceptance(plan, dir).observation.chain
        val reverted = SyncCommit.create(accepted.activeScope, listOf(plan.commit.id), root.content)
        val current = reader.sendActive(dir, accepted.activeHistory + reverted, accepted.activeHistory.map { it.id }.toSet()).observation.chain
        val history = current.activeHistory.filterNot { it.id == reverted.id } + reverted
        val count = fake.uploads.size
        val checkpoint = reader.sendCheckpoint(dir, history)
        val advanced = checkpoint.observation.chain
        assertEquals(root.content, advanced.readyHead()!!.content)
        assertEquals(listOf(plan.proof), advanced.staleAcceptances.map { it.proof })
        assertEquals(current.retainedHistories, advanced.retainedHistories.dropLast(1))
        assertEquals(listOf(target.copy(scope = checkpoint.link.successor).commitName(checkpoint.link.successorRootId),
            "${target.prefix}${checkpoint.link.source.profileId}-${checkpoint.link.source.epochId}-checkpoint-${checkpoint.link.id}.bin"), fake.uploads.drop(count))
        val written = fake.uploads.toList()
        assertEquals(checkpoint.link, reader.sendCheckpoint(dir, history).link)
        assertEquals(written, fake.uploads)
        val manifest = SyncChainManifest.from(advanced)
        assertEquals(manifest, SyncChainManifest.from(chainReader(fake, manifest).observe().chain))
        val b = SyncCommit.create(scope, listOf(a.id), shared(fixture.text(fixture.fields[1].id, "Earlier notes").rename("New old edit")))
        val packet2 = stalePacket(advanced, listOf(root, a, b)); reader.sendStale(dir, packet2)
        val plan2 = SyncStaleAcceptancePlan.prepare(target, advanced, packet2.encode())
        val final = reader.publishStaleAcceptance(plan2, dir).observation.chain
        assertEquals(shared(fixture.rename("New old edit")), final.readyHead()!!.content)
        assertEquals(listOf(plan.proof, plan2.proof), final.staleAcceptances.map { it.proof })
        val finalManifest = SyncChainManifest.from(final)
        fake.remove(target.staleAcceptanceName(plan.proof.id))
        assertTrue(runCatching { reader.observe() }.isFailure)
        assertTrue(runCatching { chainReader(fake, finalManifest).observe() }.isFailure)
        fake.addAcceptance(plan)
        assertEquals(finalManifest, SyncChainManifest.from(reader.observe().chain))
    } }

    @Test fun lateWriteToClosedAcceptedEpochIsNotSilentlyAcknowledged() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val base = staleChain(fake); val reader = chainReader(fake)
        val a = child(shared(fixture.rename("Recovered")))
        val packet = stalePacket(base, listOf(root, a)); reader.sendStale(dir, packet)
        val plan = SyncStaleAcceptancePlan.prepare(target, base, packet.encode())
        val accepted = reader.publishStaleAcceptance(plan, dir).observation.chain
        val history = accepted.activeHistory.filterNot { it.id == plan.commit.id } + plan.commit
        val advanced = reader.sendCheckpoint(dir, history).observation.chain
        val manifest = SyncChainManifest.from(advanced)
        val late = SyncCommit.create(plan.commit.scope, listOf(plan.commit.id), shared(fixture.rename("Late")))
        fake.addCommit(late, accepted.activeHistory + late)
        val written = fake.uploads.toList()
        assertTrue(runCatching { reader.observe() }.isFailure)
        assertTrue(runCatching { chainReader(fake, manifest).observe() }.isFailure)
        assertEquals(written, fake.uploads)
        assertTrue(fake.names().contains(target.copy(scope = late.scope).commitName(late.id)))
    } }


    @Test fun reusedRemoteOriginalCanBeCollectedBeforeApplyWithoutAnotherDownload() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); val remote = archive(fake); val bytes = byteArrayOf(11, 12, 13)
        val commit = imageRoot(dir, bytes); val hash = commit.content.imageHashes.single()
        remote.send(dir, listOf(commit))
        val first = remote.receive(emptySet(), store)
        store.exclusive { store.install(setOf(hash), first.draftId) }; store.discard(first.draftId)
        fake.reads.clear()
        val reused = remote.receive(setOf(commit.id), store)
        try {
            assertTrue(reused.stagedHashes.isEmpty()); assertFalse(target.imageName(hash) in fake.reads)
            store.exclusive { store.collect(emptySet()) }
            assertNull(store.find(hash))
            assertTrue(bytes.contentEquals(requireNotNull(store.find(hash, reused.draftId)).readBytes()))
            store.exclusive { store.install(commit.content.imageHashes, reused.draftId) }
            assertTrue(bytes.contentEquals(store.requireOriginal(hash).readBytes()))
        } finally { store.discard(reused.draftId) }
    } }

    @Test fun cancelledReadOfReusedOriginalReleasesOnlyItsOwnDraft() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val remote = archive(fake); val commit = imageRoot(dir, byteArrayOf(17, 18, 19)); val hash = commit.content.imageHashes.single()
        remote.send(dir, listOf(commit))
        val first = remote.receive(emptySet(), store)
        store.exclusive { store.install(setOf(hash), first.draftId) }; store.discard(first.draftId)
        val other = syncId(1234); store.exclusive { store.retainOriginalInDraft(other, hash) }
        fake.cancelReadName = target.imageName(hash)
        assertTrue(runCatching { remote.receive(setOf(commit.id), store) }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(other), File(dir, "drafts").listFiles().orEmpty().map { it.name })
        assertTrue(store.requireOriginal(hash).isFile)
        store.exclusive { store.collect(emptySet()); store.install(setOf(hash), other) }
        assertTrue(store.requireOriginal(hash).isFile)
    } }

    @Test fun archiveTransferReplaysActualRecoveredHistoryAndRetriesWithoutAnotherWrite() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); recoveredChain(fake, dir); val reader = chainReader(fake)
        val base = reader.observe().chain
        val packet = SyncRetirementArchive.prepare(target, base)
        val name = target.historyArchiveName(packet.id)
        fake.failAfterName = name
        assertTrue(runCatching { reader.publishRetirementArchive(packet, dir) }.isFailure)
        fake.failAfterName = null
        assertEquals(setOf(packet.id), reader.listRetirementArchives())
        val before = fake.uploads.toList()
        assertEquals(packet.id, reader.publishRetirementArchive(packet, dir).id)
        assertEquals(before, fake.uploads)
        val read = chainReader(fake).readRetirementArchive(packet.id)
        assertEquals(packet.manifest, read.manifest)
        assertEquals(base.retainedHistories, read.chain.retainedHistories)
        assertEquals(base.readyHead(), read.head)
        assertEquals(base.retainedHistories, reader.observe().chain.retainedHistories)
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("sync-history-") })
    } }

    @Test fun archiveRetainsHistoricalImageRequirementAndDetectsDamageOrDisappearance() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); fake.omitChecksums = true
        val old = imageRoot(dir, byteArrayOf(21, 22, 23)); val hash = old.content.imageHashes.single()
        val changed = SyncCommit.create(scope, listOf(old.id), shared(old.content.collections.single().copy(values = listOf(fixture.values.first()))))
        archive(fake).send(dir, listOf(old, changed))
        val reader = chainReader(fake); val packet = SyncRetirementArchive.prepare(target, reader.observe().chain)
        val name = target.historyArchiveName(packet.id)
        assertEquals(setOf(hash), packet.historicalOnlyImageHashes)
        reader.publishRetirementArchive(packet, dir)
        val properties = mapOf("syncHistoryArchive" to "1", "hash" to packet.id)
        val bytes = packet.encode()
        fake.add(name, bytes, properties)
        assertEquals(packet.id, reader.readRetirementArchive(packet.id).id)
        val bad = bytes.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        fake.add(name, bad, properties)
        assertTrue(runCatching { reader.readRetirementArchive(packet.id) }.isFailure)
        fake.remove(name); fake.add(name, bytes, properties)
        fake.remove(target.imageName(hash))
        assertTrue(runCatching { reader.readRetirementArchive(packet.id) }.isFailure)
        assertTrue(runCatching { reader.publishRetirementArchive(packet, dir) }.isFailure)
        fake.remove(name)
        assertTrue(runCatching { reader.listRetirementArchives(setOf(packet.id)) }.isFailure)
    } }

    @Test fun archivePublicationRaceLeavesOlderArchiveButCannotAuthorizeCurrentHistory() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); fake.addCommit(root, listOf(root)); val reader = chainReader(fake)
        val packet = SyncRetirementArchive.prepare(target, reader.observe().chain)
        val name = target.historyArchiveName(packet.id)
        val newer = child(shared(fixture.rename("New concurrent edit")))
        fake.afterCreate = { if (it == name) fake.addCommit(newer, listOf(root, newer)) }
        assertTrue(runCatching { reader.publishRetirementArchive(packet, dir) }.isFailure)
        fake.afterCreate = { }
        assertEquals(newer, reader.observe().chain.readyHead())
        assertEquals(root, reader.readRetirementArchive(packet.id).head)
        assertTrue(runCatching { reader.publishRetirementArchive(packet, dir) }.isFailure)
        // An archival copy must never substitute for a missing live commit.
        fake.remove(target.commitName(root.id))
        assertTrue(runCatching { reader.observe() }.isFailure)
        assertEquals(root, reader.readRetirementArchive(packet.id).head)
    } }

    @Test fun archiveCatalogRejectsLimitsAndAccountChangesBeforeUpload() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); fake.addCommit(root, listOf(root)); val reader = chainReader(fake)
        val packet = SyncRetirementArchive.prepare(target, reader.observe().chain)
        val catalog = SyncRemoteRetirementArchives(fake, target)
        val full = List(SyncRemoteRetirementArchives.MAX_ARCHIVES) { i ->
            val id = syncBytesHash("archive-$i".toByteArray())
            CloudFile("file-$i", target.historyArchiveName(id), 140, id, mapOf("syncHistoryArchive" to "1", "hash" to id))
        }
        assertTrue(runCatching { catalog.inventory(full).requireSpace(packet) }.isFailure)
        val excessive = List(3) { i ->
            val id = syncBytesHash("large-$i".toByteArray())
            CloudFile("large-$i", target.historyArchiveName(id), SyncRetirementArchive.MAX_BYTES.toLong(), id, mapOf("syncHistoryArchive" to "1", "hash" to id))
        }
        assertTrue(runCatching { catalog.inventory(excessive) }.isFailure)
        var account = target.accountId
        val scoped = SyncRemoteChain.open(target, target.namespace, fake) { account }
        account = "different-account"
        assertTrue(runCatching { scoped.publishRetirementArchive(packet, dir) }.isFailure)
        assertTrue(fake.uploads.isEmpty())
    } }

    @Test fun explicitOriginCreationRetriesWithoutDuplicatingRoot() = runBlocking<Unit> { withDirectory { dir, store ->
        val drive = FakeDrive(); val reader = chainReader(drive)
        assertNull(reader.receiveForJoin(store))
        drive.failAfterName = target.commitName(root.id)
        assertTrue(runCatching { reader.publishInitial(root, true, dir) { error("No images") } }.isFailure)
        drive.failAfterName = null
        assertEquals(1, drive.uploads.size)
        reader.publishInitial(root, false, dir) { error("No images") }
        assertEquals(1, drive.uploads.size)
        val joined = requireNotNull(reader.receiveForJoin(store))
        try { assertEquals(root, joined.observation.chain.readyHead()) }
        finally { store.discard(joined.draftId) }
        drive.remove(target.commitName(root.id))
        assertTrue(runCatching { reader.publishInitial(root, false, dir) { error("No images") } }.isFailure)
        assertEquals(1, drive.uploads.size)
    } }

    @Test fun initialCreationCannotOverwriteDifferentRootOrUnknownProfileRecord() = runBlocking<Unit> { withDirectory { dir, store ->
        val drive = FakeDrive(); val reader = chainReader(drive)
        val different = SyncCommit.create(scope, emptyList(), shared(fixture.rename("Other")))
        drive.addCommit(different, listOf(different))
        assertTrue(runCatching { reader.publishInitial(root, true, dir) { error("No images") } }.isFailure)
        assertTrue(drive.uploads.isEmpty())
        drive.remove(target.commitName(different.id))
        val unknown = "${target.prefix}${scope.profileId}-unknown.bin"
        drive.add(unknown, byteArrayOf(1))
        assertTrue(runCatching { reader.receiveForJoin(store) }.isFailure)
        assertTrue(runCatching { reader.publishInitial(root, true, dir) { error("No images") } }.isFailure)
        assertTrue(drive.uploads.isEmpty())
    } }

    @Test fun originDiscoveryRejectsRacingHistoryAndWrongAccount() = runBlocking<Unit> { withDirectory { _, store ->
        val drive = FakeDrive(); var account = target.accountId
        val reader = SyncRemoteChain.open(target, target.namespace, drive) { account }
        drive.afterList = { count -> if (count == 1) drive.addCommit(root, listOf(root)) }
        assertTrue(runCatching { reader.receiveForJoin(store) }.isFailure)
        drive.afterList = { }
        val received = requireNotNull(reader.receiveForJoin(store))
        store.discard(received.draftId)
        account = "other"
        assertTrue(runCatching { reader.receiveForJoin(store) }.isFailure)
        assertTrue(drive.uploads.isEmpty())
    } }

    @Test fun manualDiscoveryUsesOneProfileAcrossTheAccountNotTheLocalUuid() {
        val anotherEpoch = target.copy(scope = scope.copy(epochId = syncId(99)))
        val image = "a".repeat(64)
        assertNull(manualSharedProfileId("debug", listOf(target.imageName(image), "rating-list-debug-backup.json",
            target.copy(namespace = "release").commitName(root.id))))
        assertEquals(scope.profileId, manualSharedProfileId("debug", listOf(target.commitName(root.id),
            target.commitName(root.id), anotherEpoch.commitName(root.id), target.imageName(image),
            target.staleProposalName(root.id), target.historyArchiveName(root.id))))
        assertEquals(scope.profileId, manualSharedProfileId("debug", listOf(target.staleProposalName(root.id))))
    }

    @Test fun manualDiscoveryRefusesCompetingOrUnrecognizedReservedProfiles() {
        val other = target.copy(scope = SyncScope(syncId(98), syncId(97)))
        assertTrue(runCatching { manualSharedProfileId("debug", listOf(target.commitName(root.id), other.commitName(root.id))) }
            .exceptionOrNull() is SyncManualAccountBlocked)
        assertTrue(runCatching { manualSharedProfileId("debug", listOf(target.commitName(root.id), other.historyArchiveName(root.id))) }
            .exceptionOrNull() is SyncManualAccountBlocked)
        assertTrue(runCatching { manualSharedProfileId("debug", listOf("${target.prefix}future-profile-format.bin")) }
            .exceptionOrNull() is SyncManualAccountBlocked)
        assertTrue(runCatching { manualSharedProfileId("debug", listOf("${target.prefix}image-invalid")) }
            .exceptionOrNull() is SyncManualAccountBlocked)
    }

    @Test fun runtimeDiscoveryRequiresStableAccountAndTwoConsistentListings() = runBlocking<Unit> {
        val drive = FakeDrive()
        drive.add(target.imageName("a".repeat(64)), byteArrayOf(1))
        assertNull(discoverManualSharedProfile(drive, target.accountId, target.namespace) { target.accountId })
        assertEquals(2, drive.listCount.get())
        drive.add(target.commitName(root.id), byteArrayOf(2))
        assertEquals(scope.profileId, discoverManualSharedProfile(drive, target.accountId, target.namespace) { target.accountId })
        assertEquals(4, drive.listCount.get())
        drive.afterList = { drive.remove(target.commitName(root.id)) }
        assertTrue(runCatching { discoverManualSharedProfile(drive, target.accountId, target.namespace) { target.accountId } }
            .exceptionOrNull() is SyncManualAccountBlocked)
        var checks = 0
        assertTrue(runCatching { discoverManualSharedProfile(drive, target.accountId, target.namespace) {
            if (++checks == 1) target.accountId else "changed-account"
        } }.isFailure)
        assertTrue(drive.uploads.isEmpty() && drive.reads.isEmpty())
    }

}
