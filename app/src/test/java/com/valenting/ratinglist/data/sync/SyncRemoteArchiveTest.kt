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

    private suspend fun chainReader(fake: FakeDrive, known: SyncChainManifest? = null) =
        SyncRemoteChain.open(target, target.namespace, fake, known) { target.accountId }

    private fun FakeDrive.addCommit(commit: SyncCommit, history: List<SyncCommit>) =
        add(target.copy(scope = commit.scope).commitName(commit.id), SyncWireCommit.encode(commit, history.associateBy { it.id }))

    private suspend fun SyncRemoteChain.sendActive(dir: File, local: List<SyncCommit>, verified: Set<String>) =
        publishActive(local.first().scope, local, verified, dir) { File(dir, it) }

    @Test fun activeChainRejectsOrphanGenerationAndObsoleteMarkersBeforeWrites() = runBlocking<Unit> { withDirectory { dir, store ->
        val fake = FakeDrive(); fake.addCommit(root, listOf(root))
        val next = SyncCommit.create(SyncEpochLink.from(root).successor, emptyList(), root.content)
        val orphan = fake.addCommit(next, listOf(next))
        val edit = child(shared(fixture.rename("Local")))
        assertTrue(runCatching { chainReader(fake).receiveForJoin(store) }.isFailure)
        assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(root, edit), setOf(root.id)) }.isFailure)
        fake.remove(orphan.name)
        for (kind in listOf("checkpoint", "recovery", "stale-acceptance")) {
            val name = "${target.prefix}${scope.profileId}-${scope.epochId}-$kind-${root.id}.bin"
            fake.add(name, byteArrayOf(1))
            assertTrue(runCatching { chainReader(fake).observe() }.isFailure)
            assertTrue(runCatching { chainReader(fake).receiveForJoin(store) }.isFailure)
            assertTrue(runCatching { chainReader(fake).sendActive(dir, listOf(root, edit), setOf(root.id)) }.isFailure)
            fake.remove(name)
        }
        assertTrue(fake.uploads.isEmpty())
        assertEquals(root, chainReader(fake).observe().chain.readyHead())
    } }

    @Test fun activeChainRejectsMissingKnownHistoryAndChangedListing() = runBlocking<Unit> { withDirectory { _, store ->
        val fake = FakeDrive(); fake.addCommit(root, listOf(root))
        val later = child(shared(fixture.rename("Later")))
        fake.afterList = { n -> if (n == 1) fake.addCommit(later, listOf(root, later)) }
        assertTrue(runCatching { chainReader(fake).receiveForJoin(store) }.isFailure)
        fake.afterList = { }
        val observed = chainReader(fake).observe().chain
        assertEquals(later, observed.readyHead())
        val known = SyncChainManifest.from(observed)
        fake.remove(target.commitName(later.id))
        assertTrue(runCatching { chainReader(fake, known).observe() }.isFailure)
        assertTrue(fake.uploads.isEmpty())
    } }

    @Test fun activeChainRechecksAccountAndKnownOriginBeforeReturningObservation() = runBlocking<Unit> { withDirectory { _, _ ->
        val fake = FakeDrive(); fake.addCommit(root, listOf(root))
        val known = SyncChainManifest.from(chainReader(fake).observe().chain)
        val otherScope = SyncEpochLink.from(root).successor
        assertTrue(runCatching { SyncRemoteChain.open(target.copy(scope = otherScope), "debug", fake, known) { target.accountId } }.isFailure)
        assertTrue(runCatching { SyncRemoteChain.open(target, "release", fake) { target.accountId } }.isFailure)
        var account = target.accountId
        val remote = SyncRemoteChain.open(target, "debug", fake, known) { account }
        val initial = fake.listCount.get()
        fake.afterList = { n -> if (n == initial + 2) account = "other" }
        assertTrue(runCatching { remote.observe() }.isFailure)
        assertTrue(fake.uploads.isEmpty())
    } }

    @Test fun activeChainRequiresUnretiredHistoricalImagesAndUploadsOriginalBeforeEdit() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); val start = imageRoot(dir, byteArrayOf(1, 2))
        archive(fake).send(dir, listOf(start))
        val cleared = SyncCommit.create(scope, listOf(start.id), shared(start.content.collections.single().copy(values = listOf(fixture.values.first()))))
        fake.addCommit(cleared, listOf(start, cleared))
        val newContent = imageRoot(dir, byteArrayOf(3, 4)).content
        val edit = SyncCommit.create(scope, listOf(cleared.id), newContent)
        val oldHash = start.content.imageHashes.single(); val newHash = newContent.imageHashes.single()
        fake.hide = { it.name == target.imageName(oldHash) }
        val count = fake.uploads.size
        val writer = chainReader(fake)
        assertTrue(runCatching { writer.sendActive(dir, listOf(start, cleared, edit), setOf(start.id, cleared.id)) }.isFailure)
        assertEquals(count, fake.uploads.size)
        fake.hide = { false }
        val receipt = writer.sendActive(dir, listOf(start, cleared, edit), setOf(start.id, cleared.id))
        assertEquals(setOf(oldHash, newHash), receipt.observation.chain.requiredImageHashes)
        assertEquals(listOf(target.imageName(newHash), target.commitName(edit.id)), fake.uploads.drop(count))
    } }

    @Test fun activeChainPublicationKeepsConflictingRemoteAndLocalValuesWithoutChoosing() = runBlocking<Unit> { withDirectory { dir, _ ->
        val fake = FakeDrive(); fake.addCommit(root, listOf(root))
        val a = child(shared(fixture.rename("A")))
        val b = child(shared(fixture.rename("B")))
        fake.addCommit(a, listOf(root, a))
        val result = chainReader(fake).sendActive(dir, listOf(root, b), setOf(root.id))
        assertEquals(setOf(root, a, b), result.observation.chain.activeHistory.toSet())
        assertTrue(SyncHistory.plan(scope, result.observation.chain.activeHistory) is SyncPlan.Conflict)
        assertNull(result.observation.chain.readyHead())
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
            target.commitName(root.id), anotherEpoch.commitName(root.id), target.imageName(image))))
        assertTrue(runCatching { manualSharedProfileId("debug", listOf("${target.prefix}stale-proposal-${scope.profileId}-${root.id}.bin")) }.exceptionOrNull() is SyncManualAccountBlocked)
    }

    @Test fun manualDiscoveryRefusesCompetingOrUnrecognizedReservedProfiles() {
        val other = target.copy(scope = SyncScope(syncId(98), syncId(97)))
        assertTrue(runCatching { manualSharedProfileId("debug", listOf(target.commitName(root.id), other.commitName(root.id))) }
            .exceptionOrNull() is SyncManualAccountBlocked)
        assertTrue(runCatching { manualSharedProfileId("debug", listOf(target.commitName(root.id), "${other.prefix}history-archive-${other.scope.profileId}-${other.scope.epochId}-${root.id}.bin")) }
            .exceptionOrNull() is SyncManualAccountBlocked)
        val unsupported = "${target.prefix}history-archive-${target.scope.profileId}-${target.scope.epochId}-${root.id}.bin"
        assertTrue(runCatching { manualSharedProfileId("debug", listOf(unsupported)) }.exceptionOrNull() is SyncManualAccountBlocked)
        assertTrue(runCatching { manualSharedProfileId("debug", listOf(target.commitName(root.id), unsupported)) }.exceptionOrNull() is SyncManualAccountBlocked)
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
