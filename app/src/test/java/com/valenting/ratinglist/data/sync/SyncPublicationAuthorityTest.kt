package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.CloudReservedFiles
import com.valenting.ratinglist.data.cloud.CloudSlotOccupied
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class SyncPublicationAuthorityTest {
    private val profile = syncId(1)
    private val target = SyncRemoteTarget("account-A", "debug", manualSyncOrigin(profile))
    private val root = SyncCommit.create(target.scope, emptyList(), shared(syncCollection()))
    private fun edit(name: String) = SyncCommit.create(target.scope, listOf(root.id), shared(syncCollection().let {
        it.copy(collection = it.collection.copy(name = name, nameKey = name.lowercase()))
    }))
    private class Memory : SyncAuthorityMemory {
        var saved: SyncAuthorityWitness? = null
        override fun witness() = saved
        override fun remember(value: SyncAuthorityWitness) { saved = value }
    }
    private class Drive {
        val entries = ConcurrentHashMap<String, Pair<CloudFile, ByteArray>>()
        val reservations = ConcurrentHashMap.newKeySet<String>()
        val serial = AtomicInteger()
        var account = "account-A"
        var now = 1_800_000_000_000L
        var loseRoot = false
        var loseSlot = false
        var loseSeal = false
        var hidden: String? = null
        val hiddenIds = ConcurrentHashMap.newKeySet<String>()
        val mediaReads = ConcurrentHashMap<String, AtomicInteger>()
        var allowCleanup = false
        var failAfterDelete = false
        var beforeSlot: suspend () -> Unit = {}
        var beforeSeal: suspend () -> Unit = {}
        fun namespace(prefix: String): CloudReservedFiles = object : CloudReservedFiles {
            override suspend fun list() = entries.values.map { it.first }.filter { it.name.startsWith(prefix) && it.id != hidden && it.id !in hiddenIds }
            override suspend fun reserveId() = "reserved-${serial.incrementAndGet()}".also { reservations.add(it) }
            override suspend fun findReserved(id: String) = entries[id]?.first?.also { require(it.name.startsWith(prefix)) }
            override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile =
                add("file-${serial.incrementAndGet()}", name, file.readBytes(), properties)
            override suspend fun createReserved(id: String, name: String, file: File, properties: Map<String, String>): CloudFile {
                require(id in reservations && name.startsWith(prefix))
                if (properties["syncSlotRecord"] == "1") beforeSlot()
                if (properties["syncAuthoritySeal"] == "1") beforeSeal()
                val saved = add(id, name, file.readBytes(), properties)
                if (loseRoot && properties["syncAuthority"] == "1" || loseSlot && properties["syncSlotRecord"] == "1" ||
                    loseSeal && properties["syncAuthoritySeal"] == "1") throw IOException("Lost response")
                return saved
            }
            override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
                mediaReads.computeIfAbsent(id) { AtomicInteger() }.incrementAndGet()
                return entries.getValue(id).second.inputStream().use(read)
            }
            override suspend fun delete(id: String) {
                check(allowCleanup) { "Unexpected authority deletion" }
                entries.remove(id)
                if (failAfterDelete) throw IOException("Lost delete response")
            }
        }
        fun add(id: String, name: String, bytes: ByteArray, properties: Map<String, String>): CloudFile {
            val file = CloudFile(id, name, bytes.size.toLong(), syncBytesHash(bytes), properties, now)
            if (entries.putIfAbsent(id, file to bytes) != null) throw CloudSlotOccupied()
            return file
        }
    }
    private fun authority(drive: Drive, memory: Memory = Memory(), account: String = target.accountId,
        deviceWitness: () -> SyncAuthorityWitness? = { null }) = SyncPublicationAuthority(
        drive.namespace(target.prefix), drive.namespace(deviceRegistryPrefix(target.namespace)),
        drive.namespace(syncSlotPrefix(target.namespace)), account, target.namespace, memory,
        deviceWitness = deviceWitness) { drive.account }
    private fun seed(drive: Drive) {
        val bytes = SyncWireCommit.encode(root, emptyMap())
        drive.add("raw-root", target.commitName(root.id), bytes, mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to syncBytesHash(bytes)))
    }
    private suspend fun scratch(block: suspend (File) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("authority-test-").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
    private suspend fun publish(a: SyncPublicationAuthority, c: SyncCommit, dir: File) = a.publishData(dir) { staged, expected ->
        SyncRemoteChain.open(target, target.namespace, staged) { target.accountId }
            .publishActive(target.scope, listOf(root, c), setOf(root.id), dir, expected) { error("No originals") }.observation
    }
    private suspend fun verify(a: SyncPublicationAuthority): SyncChainObservation {
        val observed = SyncRemoteChain.open(target, target.namespace, a.dataFiles) { target.accountId }.observe()
        a.requireAccepted(observed); return observed
    }
    private fun binding() = SyncEnrollmentRow(accountId = target.accountId, namespace = target.namespace,
        profileId = profile, epochId = target.scope.epochId, replicaId = syncId(10), appliedCommitId = root.id,
        appliedStateId = syncId(11), journalRevision = 1, protocolVersion = SyncCommit.VERSION)
    private suspend fun event(files: CloudFiles, dir: File, kind: SyncDeviceEventKind = SyncDeviceEventKind.ACKNOWLEDGED): CloudFile {
        val event = SyncDeviceEvent.from(binding(), syncId(12), kind)
        val temp = File.createTempFile("registry-", ".bin", dir)
        try { temp.writeBytes(event.encode()); return files.create(syncDeviceEventName(event), temp, syncDeviceEventProperties(event)) }
        finally { temp.delete() }
    }
    @Test fun imageCleanupUsesVerifiedInventoryAndExactLookupWhenListingMissesAcceptedOriginal() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive)
        val unusedBytes = byteArrayOf(21, 22, 23)
        val unused = syncBytesHash(unusedBytes)
        drive.add("raw-unused", target.imageName(unused), unusedBytes,
            mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to unused))
        val a = authority(drive); a.ensure(profile, dir) {}
        val bytes = byteArrayOf(31, 32, 33); val hash = syncBytesHash(bytes)
        val sample = syncCollection().let { row ->
            val image = row.fields.last().copy(id = syncId(104), name = "Image", nameKey = "image", type = "IMAGES", position = 2)
            row.copy(fields = row.fields + image, values = row.values +
                com.valenting.ratinglist.data.local.FieldValueEntity(row.cards.single().id, image.id, row.collection.id, textValue = hash))
        }
        val next = SyncCommit.create(target.scope, listOf(root.id), shared(sample))
        val temp = File(dir, "original").apply { writeBytes(bytes) }
        a.publishData(dir) { staged, expected ->
            SyncRemoteChain.open(target, target.namespace, staged) { target.accountId }
                .publishActive(target.scope, listOf(root, next), setOf(root.id), dir, expected) { h ->
                    assertEquals(hash, h); temp
                }.observation
        }
        val observed = verify(a)
        val state = a.current()!!
        val head = observed.chain.readyHead()!!
        assertEquals(next, head)
        assertTrue(a.hasImageCleanup(target, state.cursor.historyHash, head.content.imageHashes))
        assertFalse(a.hasImageCleanup(target, "f".repeat(64), head.content.imageHashes))
        assertFalse(a.hasImageCleanup(target.copy(accountId = "other"), state.cursor.historyHash, head.content.imageHashes))
        val imageRef = state.refs.single { it.logicalName == target.imageName(hash) }
        drive.hidden = imageRef.physical.id
        a.current()
        assertTrue(a.hasImageCleanup(target, state.cursor.historyHash, head.content.imageHashes))
        drive.hidden = null
        val missing = drive.entries.remove(imageRef.physical.id)!!
        assertTrue(runCatching { a.current() }.isFailure)
        assertFalse(a.hasImageCleanup(target, state.cursor.historyHash, head.content.imageHashes))
        drive.entries[imageRef.physical.id] = missing
        assertNotNull(a.current())
        drive.allowCleanup = true
        assertTrue(a.checkpointCatalog(dir, 1))
        a.pruneControl()
        assertTrue(a.hasImageCleanup(target, state.cursor.historyHash, head.content.imageHashes))
    } }

    private fun imageContent(hashes: List<String>, title: String = "Original"): SyncContent {
        val row = syncCollection()
        val image = row.fields.last().copy(id = syncId(104), name = "Image", nameKey = "image", type = "IMAGES", position = 2)
        val renamed = row.collection.copy(name = title, nameKey = title.lowercase())
        val values = if (hashes.isEmpty()) row.values else row.values +
            com.valenting.ratinglist.data.local.FieldValueEntity(row.cards.single().id, image.id, row.collection.id,
                textValue = com.valenting.ratinglist.domain.ImageValues.encode(hashes))
        return shared(row.copy(collection = renamed, fields = row.fields + image, values = values))
    }

    private fun seedImages(drive: Drive, dir: File, hashes: Map<String, ByteArray>): SyncCommit {
        val commit = SyncCommit.create(target.scope, emptyList(), imageContent(hashes.keys.toList()))
        val wire = SyncWireCommit.encode(commit, emptyMap())
        drive.add("raw-image-root", target.commitName(commit.id), wire,
            mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to syncBytesHash(wire)))
        for ((hash, bytes) in hashes) {
            File(dir, hash).writeBytes(bytes)
            drive.add("original-$hash", target.imageName(hash), bytes,
                mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash))
        }
        return commit
    }

    private suspend fun publishHistory(a: SyncPublicationAuthority, history: List<SyncCommit>, known: Set<String>, dir: File) =
        a.publishData(dir) { staged, expected ->
            SyncRemoteChain.open(target, target.namespace, staged) { target.accountId }
                .publishActive(target.scope, history, known, dir, expected) { hash -> File(dir, hash) }.observation
        }

    @Test fun automaticRemovalRetiresOnlyUnusedOriginalsWithoutChangingHistoryOrWaitingForDevices() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive()
        val oldBytes = byteArrayOf(1, 5, 9); val keepBytes = byteArrayOf(2, 6, 10)
        val old = syncBytesHash(oldBytes); val keep = syncBytesHash(keepBytes)
        val first = seedImages(drive, dir, linkedMapOf(old to oldBytes, keep to keepBytes))
        val a = authority(drive); a.ensure(profile, dir) {}
        val ack = SyncDeviceEvent.from(binding().copy(appliedCommitId = first.id), syncId(12), SyncDeviceEventKind.ACKNOWLEDGED)
        val tmp = File(dir, "ack").apply { writeBytes(ack.encode()) }; a.registryFiles.list()
        a.registryFiles.create(syncDeviceEventName(ack), tmp, syncDeviceEventProperties(ack))
        val head = SyncCommit.create(target.scope, listOf(first.id), imageContent(listOf(keep)))
        publishHistory(a, listOf(first, head), setOf(first.id), dir)
        val before = verify(a); val state = a.current()!!
        assertEquals(head, before.chain.readyHead())
        assertTrue(a.hasImageCleanup(target, state.cursor.historyHash, head.content.imageHashes))
        val orphanBytes = byteArrayOf(4, 8, 12); val orphan = syncBytesHash(orphanBytes)
        drive.add("abandoned-original", syncPreparedName(target.namespace, "data", state.cursor.previousHash,
            syncBytesHash(target.imageName(orphan).toByteArray(Charsets.UTF_8))), orphanBytes,
            mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to orphan))
        drive.allowCleanup = true
        assertTrue(a.hasImageCleanup(target, state.cursor.historyHash, head.content.imageHashes))
        assertEquals(1, a.removeUnusedImages(target, state.cursor.historyHash, head.id, dir).removedFiles)
        assertFalse(drive.entries.containsKey("original-$old"))
        // An open-slot preparation was not eligible when cleanup started.
        assertTrue(drive.entries.containsKey("abandoned-original"))
        assertArrayEquals(keepBytes, drive.entries.getValue("original-$keep").second)
        val fresh = authority(drive); verify(fresh); val spent = fresh.current()!!
        assertTrue(fresh.hasImageCleanup(target, spent.cursor.historyHash, head.content.imageHashes))
        assertEquals(1, fresh.removeUnusedImages(target, spent.cursor.historyHash, head.id, dir).removedFiles)
        assertFalse(drive.entries.containsKey("abandoned-original"))
        val after = verify(fresh); val current = fresh.current()!!
        assertEquals(spent.cursor, current.cursor) // no empty removal slot
        assertFalse(fresh.hasImageCleanup(target, current.cursor.historyHash, head.content.imageHashes))
        assertEquals(state.cursor.historyHash, current.cursor.historyHash)
        assertEquals(state.cursor.registryHash, current.cursor.registryHash)
        assertEquals(target.scope, current.cursor.target.scope)
        assertEquals(setOf(first, head), after.chain.activeHistory.toSet())
        assertEquals(setOf(old), after.omittedImages); assertEquals(setOf(keep), after.requiredImages)
        assertEquals(setOf(keep), head.content.imageHashes)
        assertTrue(fresh.checkpointCatalog(dir, 1)); fresh.pruneControl()
        val restarted = authority(drive); assertEquals(setOf(old), verify(restarted).omittedImages)
        val late = SyncCommit.create(target.scope, listOf(first.id), imageContent(listOf(old, keep), "Offline rename"))
        publishHistory(restarted, listOf(first, late), setOf(first.id), dir)
        val merged = verify(restarted)
        val plan = SyncHistory.plan(target.scope, merged.chain.activeHistory) as SyncPlan.Ready
        assertTrue(plan.newCommit); assertEquals(setOf(keep), plan.commit.content.imageHashes)
        assertEquals("Offline rename", plan.commit.content.collections.single().collection.name)
        val reuploaded = restarted.current()!!.refs.single { it.logicalName == target.imageName(old) }
        assertNotEquals("original-$old", reuploaded.physical.id)
        assertArrayEquals(oldBytes, drive.entries.getValue(reuploaded.physical.id).second)
        val damaged = drive.entries.remove(reuploaded.physical.id)!!
        assertTrue(runCatching { restarted.current() }.isFailure)
        drive.entries[reuploaded.physical.id] = damaged
        assertTrue(runCatching { verify(restarted) }.isSuccess)
    } }

    @Test fun automaticRemovalStaleHeadAndLosingSlotNeverDelete() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val bytes = byteArrayOf(9, 4, 2); val hash = syncBytesHash(bytes)
        val first = seedImages(drive, dir, mapOf(hash to bytes))
        val a = authority(drive); val b = authority(drive); a.ensure(profile, dir) {}
        val head = SyncCommit.create(target.scope, listOf(first.id), imageContent(emptyList()))
        publishHistory(a, listOf(first, head), setOf(first.id), dir)
        val state = a.current()!!; drive.allowCleanup = true
        assertTrue(runCatching { a.removeUnusedImages(target, "f".repeat(64), head.id, dir) }.isFailure)
        assertTrue(runCatching { a.removeUnusedImages(target, state.cursor.historyHash, first.id, dir) }.isFailure)
        assertTrue(drive.entries.containsKey("original-$hash"))
        val next = SyncCommit.create(target.scope, listOf(head.id), imageContent(listOf(hash)))
        val reached = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        drive.beforeSlot = { if (count.incrementAndGet() == 1) { reached.complete(Unit); release.await() } }
        val removal = coroutineScope {
            val p = async { runCatching { a.removeUnusedImages(target, state.cursor.historyHash, head.id, dir) } }
            withTimeout(20_000) { reached.await() }
            try { publishHistory(b, listOf(first, head, next), setOf(first.id, head.id), dir) }
            finally { release.complete(Unit) }
            p.await()
        }
        drive.beforeSlot = {}
        assertTrue(removal.exceptionOrNull() is SyncAuthorityChanged)
        assertArrayEquals(bytes, drive.entries.getValue("original-$hash").second)
        assertEquals(next, verify(authority(drive)).chain.readyHead())
    } }

    @Test fun interruptedAutomaticRemovalCanRetryAfterAcceptedFenceAndColdRecovery() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val bytes = byteArrayOf(9, 8, 7); val hash = syncBytesHash(bytes)
        val otherBytes = byteArrayOf(1, 3, 5); val other = syncBytesHash(otherBytes)
        val first = seedImages(drive, dir, linkedMapOf(hash to bytes, other to otherBytes))
        val a = authority(drive); a.ensure(profile, dir) {}
        val head = SyncCommit.create(target.scope, listOf(first.id), imageContent(emptyList()))
        publishHistory(a, listOf(first, head), setOf(first.id), dir)
        val state = a.current()!!; drive.allowCleanup = true
        drive.failAfterDelete = true
        assertTrue(runCatching { a.removeUnusedImages(target, state.cursor.historyHash, head.id, dir) }.isFailure)
        assertEquals(1, listOf(hash, other).count { drive.entries.containsKey("original-$it") })
        drive.failAfterDelete = false
        val recovered = authority(drive)
        assertEquals(setOf(hash, other), verify(recovered).omittedImages)
        val fenced = recovered.current()!!
        assertTrue(recovered.hasImageCleanup(target, fenced.cursor.historyHash, emptySet()))
        assertEquals(1, recovered.removeUnusedImages(target, fenced.cursor.historyHash, head.id, dir).removedFiles)
        assertTrue(listOf(hash, other).none { drive.entries.containsKey("original-$it") })
        assertEquals(fenced.cursor, recovered.current()!!.cursor)
        assertEquals(head, verify(recovered).chain.readyHead())
        assertFalse(recovered.hasImageCleanup(target, fenced.cursor.historyHash, emptySet()))
    } }

    @Test fun openSlotImagesDoNotTriggerAutomaticCleanup() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive)
        val a = authority(drive); a.ensure(profile, dir) {}
        val base = a.current()!!
        val bytes = byteArrayOf(11, 12, 13); val hash = syncBytesHash(bytes)
        drive.add("in-flight-original", syncPreparedName(target.namespace, "data", base.cursor.previousHash,
            syncBytesHash(target.imageName(hash).toByteArray(Charsets.UTF_8))), bytes,
            mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash))
        verify(a)
        assertEquals(setOf(hash), syncObservedImageHashes(target, drive.entries.values.asSequence().map { it.first }, emptySet()))
        assertFalse(a.hasImageCleanup(target, base.cursor.historyHash, emptySet()))
        assertEquals(0, a.removeUnusedImages(target, base.cursor.historyHash, root.id, dir).removedFiles)
        assertEquals(base.cursor, a.current()!!.cursor)
        assertArrayEquals(bytes, drive.entries.getValue("in-flight-original").second)
    } }

    @Test fun retiredPhysicalCopyCanBeReclaimedAfterHashIsUsedAgain() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val bytes = byteArrayOf(3, 7, 11); val hash = syncBytesHash(bytes)
        val first = seedImages(drive, dir, mapOf(hash to bytes))
        val a = authority(drive); a.ensure(profile, dir) {}
        val head = SyncCommit.create(target.scope, listOf(first.id), imageContent(emptyList()))
        publishHistory(a, listOf(first, head), setOf(first.id), dir)
        val base = a.current()!!
        // Deletion fails before changing physical storage, after exclusion.
        assertTrue(runCatching { a.removeUnusedImages(target, base.cursor.historyHash, head.id, dir) }.isFailure)
        assertTrue(drive.entries.containsKey("original-$hash"))
        val next = SyncCommit.create(target.scope, listOf(head.id), imageContent(listOf(hash)))
        publishHistory(a, listOf(first, head, next), setOf(first.id, head.id), dir)
        val observed = verify(a); val updated = a.current()!!
        val active = updated.refs.single { it.logicalName == target.imageName(hash) }
        assertNotEquals("original-$hash", active.physical.id)
        assertEquals(next, observed.chain.readyHead())
        assertEquals(setOf(hash), observed.chain.readyHead()!!.content.imageHashes)
        assertTrue(a.hasImageCleanup(target, updated.cursor.historyHash, setOf(hash)))
        drive.allowCleanup = true
        assertEquals(1, a.removeUnusedImages(target, updated.cursor.historyHash, next.id, dir).removedFiles)
        assertEquals(updated.cursor, a.current()!!.cursor)
        assertFalse(drive.entries.containsKey("original-$hash"))
        assertArrayEquals(bytes, drive.entries.getValue(active.physical.id).second)
        assertEquals(next, verify(a).chain.readyHead())
    } }

    @Test fun retiredBaseImageDoesNotPreventConflictReviewOfNewOriginals() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val beforeBytes = byteArrayOf(2, 4, 8); val before = syncBytesHash(beforeBytes)
        val first = seedImages(drive, dir, mapOf(before to beforeBytes))
        val a = authority(drive); a.ensure(profile, dir) {}
        val leftBytes = byteArrayOf(3, 6, 9); val left = syncBytesHash(leftBytes)
        val rightBytes = byteArrayOf(5, 10, 15); val right = syncBytesHash(rightBytes)
        File(dir, left).writeBytes(leftBytes); File(dir, right).writeBytes(rightBytes)
        val head = SyncCommit.create(target.scope, listOf(first.id), imageContent(listOf(left)))
        publishHistory(a, listOf(first, head), setOf(first.id), dir)
        val base = a.current()!!; drive.allowCleanup = true
        assertEquals(1, a.removeUnusedImages(target, base.cursor.historyHash, head.id, dir).removedFiles)
        assertFalse(drive.entries.containsKey("original-$before"))
        // Both actual alternatives have replaced the base image; there is no
        // reason to retrieve its original just to inspect the conflict.
        val late = SyncCommit.create(target.scope, listOf(first.id), imageContent(listOf(right)))
        File(dir, before).delete()
        publishHistory(a, listOf(first, late), setOf(first.id), dir)
        val observed = verify(a)
        val conflict = SyncHistory.plan(target.scope, observed.chain.activeHistory) as SyncPlan.Conflicted
        assertEquals(setOf(before), observed.omittedImages)
        assertEquals(setOf(left, right), observed.requiredImages)
        val review = SyncResolutionReview(target.accountId, target.namespace, "replica", "commit", "state",
            conflict.conflictId, conflict.reviewItems()!!)
        assertEquals(setOf(before, left, right), review.imageHashes)
        assertEquals(setOf(left, right), review.requiredImageHashes(setOf(left, right)))
        val state = a.current()!!
        assertTrue(runCatching { a.removeUnusedImages(target, state.cursor.historyHash, head.id, dir) }.isFailure)
        assertEquals(setOf(left, right), state.refs.mapNotNull { syncLogicalImageHash(target, it.logical) }.toSet())
    } }

    @Test fun acceptedBatchIsVisibleThroughExistingTransportButNotRawNames() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val memory = Memory(); val a = authority(drive, memory)
        a.ensure(profile, dir) {}; val c = edit("Updated")
        publish(a, c, dir)
        val next = authority(drive)
        assertEquals(c, verify(next).chain.readyHead())
        assertEquals(1L, next.current()!!.cursor.sequence)
        assertEquals(setOf(root.id, c.id), verify(a).chain.activeHistory.map { it.id }.toSet())
        assertEquals(listOf(target.commitName(root.id)), drive.namespace(target.prefix).list().map { it.name })
        assertEquals(1L, memory.saved!!.sequence)
    } }
    @Test fun simultaneousBatchesHaveOneWinnerAndLoserCanRetryWithoutLeakingStagedNames() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); val b = authority(drive)
        a.ensure(profile, dir) {}; b.current()
        val count = AtomicInteger(); val both = CompletableDeferred<Unit>()
        drive.beforeSlot = { if (count.incrementAndGet() == 2) both.complete(Unit); both.await() }
        val c = edit("A"); val d = edit("B")
        val outcomes = coroutineScope { val p = async { runCatching { publish(a, c, dir) } }; val q = async { runCatching { publish(b, d, dir) } }; listOf(p.await(), q.await()) }
        assertEquals(1, outcomes.count { it.isSuccess }); assertEquals(1, outcomes.count { it.exceptionOrNull() is SyncAuthorityChanged })
        val visible = verify(authority(drive)).chain.activeHistory.map { it.id }.toSet()
        assertEquals(2, visible.size); assertTrue(root.id in visible)
        drive.beforeSlot = {}
        publish(if (outcomes[0].isFailure) a else b, if (outcomes[0].isFailure) c else d, dir)
        assertEquals(setOf(root.id, c.id, d.id), verify(authority(drive)).chain.activeHistory.map { it.id }.toSet())
    } }
    @Test fun registryAndDataPublicationUseSameSlotAndDoNotAcknowledgeLosingRegistryEvent() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); val b = authority(drive)
        a.ensure(profile, dir) {}; assertTrue(b.registryFiles.list().isEmpty())
        publish(a, edit("Changed"), dir)
        assertTrue(runCatching { event(b.registryFiles, dir) }.exceptionOrNull() is SyncAuthorityChanged)
        assertTrue(b.registryFiles.list().isEmpty())
        val accepted = event(b.registryFiles, dir)
        assertEquals(listOf(accepted), a.registryFiles.list())
        assertEquals(2L, a.current()!!.cursor.sequence)
        assertEquals("Changed", verify(a).chain.readyHead()!!.content.collections.single().collection.name)
    } }
    @Test fun lostGenesisResponseReusesReservedIdentityAndLostSlotResponseReadsAcceptedHistory() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val memory = Memory(); var a = authority(drive, memory)
        drive.loseRoot = true
        assertTrue(runCatching { a.ensure(profile, dir) {} }.isFailure)
        val pending = memory.saved!!; assertTrue(pending.pending)
        drive.loseRoot = false; a = authority(drive, memory); a.ensure(profile, dir) {}
        assertFalse(memory.saved!!.pending); assertEquals(pending.rootId, memory.saved!!.rootId)
        val c = edit("Committed despite timeout"); drive.loseSlot = true
        assertTrue(runCatching { publish(a, c, dir) }.isFailure)
        drive.loseSlot = false; a = authority(drive, memory)
        assertEquals(c, verify(a).chain.readyHead()); assertEquals(1L, memory.saved!!.sequence)
        publish(a, c, dir); assertEquals(1L, a.current()!!.cursor.sequence)
        assertEquals(1, drive.entries.values.count { it.first.properties["syncAuthority"] == "1" })
    } }
    @Test fun legacyRawWriteCompetingAuthorityOrMissingAcceptedFileBlocksRatherThanHidingData() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); a.ensure(profile, dir) {}
        val c = edit("New"); publish(a, c, dir)
        val stage = a.current()!!.refs.single { !it.raw }
        val removed = drive.entries.remove(stage.physical.id)!!
        assertTrue(runCatching { a.current() }.exceptionOrNull() is SyncAuthorityBlocked)
        drive.entries[stage.physical.id] = removed
        val legacy = edit("Legacy raw write"); val bytes = SyncWireCommit.encode(legacy, mapOf(root.id to root))
        drive.add("legacy-edit", target.commitName(legacy.id), bytes, mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to syncBytesHash(bytes)))
        assertTrue(runCatching { a.dataFiles.list() }.exceptionOrNull() is SyncAuthorityBlocked)
        assertTrue(drive.entries.containsKey("legacy-edit"))
        drive.entries.remove("legacy-edit")
        val rootFile = a.current()!!.rootFile; val raw = drive.entries.getValue(rootFile.id).second
        drive.add("second-authority", rootFile.name, raw, rootFile.properties)
        assertTrue(runCatching { authority(drive).current() }.exceptionOrNull() is SyncAuthorityBlocked)
    } }
    @Test fun durableWitnessRefusesMissingRootOrTruncatedSlotChainAndWrongAccount() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val memory = Memory(); val a = authority(drive, memory)
        a.ensure(profile, dir) {}; publish(a, edit("New"), dir)
        val witness = memory.saved!!
        val rootEntry = drive.entries.remove(witness.rootId)!!
        assertTrue(runCatching { authority(drive, memory).current() }.exceptionOrNull() is SyncAuthorityBlocked)
        drive.entries[witness.rootId] = rootEntry
        val slot = drive.entries.values.single { it.first.properties["syncSlotRecord"] == "1" }.first.id
        drive.entries.remove(slot)
        assertTrue(runCatching { authority(drive, memory).current() }.exceptionOrNull() is SyncAuthorityBlocked)
        drive.account = "account-B"
        assertTrue(runCatching { authority(drive, memory).current() }.isFailure)
    } }
    @Test fun checksumEnrichmentIsNotAWriteButCachedStateCannotHideLostControlEvidence() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive)
        val raw = drive.entries.getValue("raw-root")
        drive.entries["raw-root"] = raw.first.copy(checksum = null) to raw.second
        val a = authority(drive); a.ensure(profile, dir) {}; publish(a, edit("New"), dir)
        drive.entries["raw-root"] = raw
        assertEquals("New", verify(a).chain.readyHead()!!.content.collections.single().collection.name)
        val slot = drive.entries.values.single { it.first.properties["syncSlotRecord"] == "1" }.first.id
        drive.entries.remove(slot)
        assertTrue(runCatching { a.current() }.exceptionOrNull() is SyncAuthorityBlocked)
    } }

    @Test fun compactionAndConcurrentPublicationContendForTheSameSlot() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); val b = authority(drive)
        a.ensure(profile, dir) {}; val c = edit("Acknowledged"); publish(a, c, dir)
        val ack = SyncDeviceEvent.from(binding().copy(appliedCommitId = c.id), syncId(12), SyncDeviceEventKind.ACKNOWLEDGED)
        val tmp = File.createTempFile("registry-", ".bin", dir)
        tmp.writeBytes(ack.encode()); a.registryFiles.list()
        val file = a.registryFiles.create(syncDeviceEventName(ack), tmp, syncDeviceEventProperties(ack)); tmp.delete()
        val inventory = syncRegistryInventory(profile, requireNotNull(file.createdAtMillis), listOf(SyncDeviceReceipt(ack, requireNotNull(file.createdAtMillis))))
        val observed = verify(a)
        val plan = SyncCompactCheckpoint.prepare(target, observed.chain, inventory)!!
        val cursor = a.current()!!.cursor
        b.current()
        val count = AtomicInteger(); val both = CompletableDeferred<Unit>()
        drive.beforeSlot = { if (count.incrementAndGet() == 2) both.complete(Unit); both.await() }
        val d = SyncCommit.create(target.scope, listOf(c.id), shared(syncCollection().let {
            it.copy(collection = it.collection.copy(name = "Concurrent", nameKey = "concurrent"))
        }))
        val outcomes = coroutineScope {
            val p = async { runCatching { a.compact(cursor, plan, dir) } }
            val q = async { runCatching { b.publishData(dir) { staged, expected ->
                SyncRemoteChain.open(target, target.namespace, staged) { target.accountId }
                    .publishActive(target.scope, listOf(root, c, d), setOf(root.id, c.id), dir, expected) { error("No originals") }.observation
            } } }
            listOf(p.await(), q.await())
        }
        assertEquals(1, outcomes.count { it.isSuccess }); assertEquals(1, outcomes.count { it.exceptionOrNull() is SyncAuthorityChanged })
        drive.beforeSlot = {}
        val next = authority(drive); val state = next.current()!!
        if (outcomes[0].isSuccess) {
            assertEquals(plan.checkpoint.root.scope, state.cursor.target.scope)
            assertEquals(plan.checkpoint.root, SyncRemoteChain.open(state.cursor.target, target.namespace, next.dataFiles) { target.accountId }.observe().chain.readyHead())
            assertTrue(runCatching { next.dataFilesFor(target.scope).list() }.exceptionOrNull() is SyncAuthorityChanged)
        } else {
            assertEquals(d, verify(next).chain.readyHead()); assertTrue(state.retired.isEmpty())
            assertTrue(runCatching { a.compact(cursor, plan, dir) }.exceptionOrNull() is SyncAuthorityChanged)
        }
        // Acceptance alone never deletes old objects; deletion is a separately verified operation.
        assertTrue(drive.entries.containsKey("raw-root"))
    } }

    @Test fun catalogCheckpointRetiresOldPayloadsAndReceiptCopiesWithoutLosingWitnesses() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive)
        val a = authority(drive); a.ensure(profile, dir) {}; val c = edit("Updated"); publish(a, c, dir)
        a.registryFiles.list(); val receipt = event(a.registryFiles, dir)
        val receiptBytes = a.registryFiles.read(receipt.id) { it.readBytes() }
        val oldMemory = Memory(); val oldReader = authority(drive, oldMemory); val before = oldReader.current()!!
        assertFalse(a.checkpointCatalog(dir)) // not yet at the automatic threshold
        assertTrue(a.checkpointCatalog(dir, 1))
        val checkpoint = a.current()!!; assertEquals(before.cursor.historyHash, checkpoint.cursor.historyHash)
        assertEquals(before.cursor.registryHash, checkpoint.cursor.registryHash)
        assertEquals(before.cursor.sequence, checkpoint.catalogSequence)
        assertEquals(before.refs.toSet(), checkpoint.refs.toSet())
        val oldPayloads = before.records.map { it.action.payload.fileId }.toSet()
        assertTrue(oldPayloads.all { it in drive.entries.keys }); assertTrue(receipt.id in drive.entries.keys)
        drive.allowCleanup = true; assertEquals(oldPayloads.size + 1, a.pruneControl())
        assertTrue(oldPayloads.none { it in drive.entries.keys }); assertFalse(receipt.id in drive.entries.keys)
        assertTrue(before.records.all { it.cursor.slotId in drive.entries.keys })
        assertEquals(0, a.pruneControl())
        // The old process's cache and old persistent witness are both valid.
        assertEquals(checkpoint.cursor, oldReader.current()!!.cursor)
        val fresh = authority(drive, oldMemory); assertEquals(c, verify(fresh).chain.readyHead())
        assertEquals(listOf(receipt), fresh.registryFiles.list())
        assertTrue(receiptBytes.contentEquals(fresh.registryFiles.read(receipt.id) { it.readBytes() }))
        val previousCheckpointPayload = checkpoint.records.last().action.payload.fileId
        fresh.registryFiles.list(); val terminal = event(fresh.registryFiles, dir, SyncDeviceEventKind.DISCONNECTED)
        assertTrue(fresh.checkpointCatalog(dir, 1)); assertTrue(fresh.pruneControl() > 0)
        assertFalse(previousCheckpointPayload in drive.entries.keys)
        val recovered = authority(drive); assertEquals(c, verify(recovered).chain.readyHead())
        assertEquals(setOf(receipt, terminal), recovered.registryFiles.list().toSet())
        assertEquals(SyncDeviceEventKind.DISCONNECTED, recovered.registryFiles.read(terminal.id) { SyncDeviceEvent.decode(it.readBytes()).kind })
        assertTrue(recovered.current()!!.records.all { it.cursor.slotId in drive.entries.keys })
    } }

    @Test fun losingPreparedUploadsAreRemovedOnlyAfterTheirSlotIsSpent() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); val b = authority(drive); a.ensure(profile, dir) {}
        val initial = a.current()!!; val count = AtomicInteger(); val both = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        drive.beforeSlot = { if (count.incrementAndGet() == 2) both.complete(Unit); release.await() }
        val c = edit("A"); val d = edit("B"); drive.allowCleanup = true
        val results = withTimeout(20_000) { coroutineScope {
            val p = async { runCatching { publish(a, c, dir) } }; val q = async { runCatching { publish(b, d, dir) } }
            both.await()
            val prepared = drive.entries.values.map { it.first }.filter { syncParsePreparedName(target.namespace, it.name) != null }
            assertEquals(4, prepared.size)
            assertEquals(0, authority(drive).pruneControl())
            assertTrue(prepared.all { it.id in drive.entries.keys })
            release.complete(Unit)
            listOf(p.await(), q.await())
        } }
        assertEquals(1, results.count { it.isSuccess }); drive.beforeSlot = {}
        val next = authority(drive); val accepted = next.current()!!
        val openName = syncPreparedName(target.namespace, "data", accepted.cursor.previousHash, "a".repeat(64))
        val bytes = byteArrayOf(1, 2, 3); val hash = syncBytesHash(bytes)
        val props = mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash)
        drive.add("open-stage", openName, bytes, props)
        drive.add("legacy-unbound", "${syncSlotPrefix(target.namespace)}staged-unknown", bytes, props)
        // An upload finishing after its writer lost the slot is also reclaimable.
        drive.add("late-loser", syncPreparedName(target.namespace, "data", initial.cursor.previousHash, "b".repeat(64)), bytes, props)
        assertEquals(3, next.pruneControl()) // losing data, losing payload, late loser
        assertTrue("open-stage" in drive.entries.keys && "legacy-unbound" in drive.entries.keys)
        assertTrue(accepted.refs.all { it.physical.id in drive.entries.keys })
        assertTrue(accepted.records.all { it.action.payload.fileId in drive.entries.keys && it.cursor.slotId in drive.entries.keys })
        assertEquals(0, next.pruneControl())
        val loser = if (results[0].isFailure) c else d
        publish(next, loser, dir)
        assertEquals(setOf(root.id, c.id, d.id), verify(authority(drive)).chain.activeHistory.map { it.id }.toSet())
        // The previously open slot is now spent, making its unused object eligible.
        assertEquals(1, next.pruneControl()); assertFalse("open-stage" in drive.entries.keys)
        assertTrue("legacy-unbound" in drive.entries.keys)
    } }

    @Test fun catalogLostAcceptanceAndInterruptedCleanupRemainRecoverable() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); a.ensure(profile, dir) {}
        val c = edit("Retained"); publish(a, c, dir); a.registryFiles.list(); val receipt = event(a.registryFiles, dir)
        val before = a.current()!!; drive.loseSlot = true
        assertTrue(runCatching { a.checkpointCatalog(dir, 1) }.isFailure)
        assertTrue(before.records.all { it.action.payload.fileId in drive.entries.keys }); assertTrue(receipt.id in drive.entries.keys)
        drive.loseSlot = false; val resumed = authority(drive); val accepted = resumed.current()!!
        assertEquals(before.cursor.sequence, accepted.catalogSequence)
        drive.allowCleanup = true; drive.failAfterDelete = true
        assertTrue(runCatching { resumed.pruneControl() }.isFailure)
        drive.failAfterDelete = false; assertEquals(c, verify(authority(drive)).chain.readyHead())
        assertTrue(resumed.pruneControl() > 0); assertEquals(0, resumed.pruneControl())
        assertEquals(c, verify(authority(drive)).chain.readyHead())
        // Covered payloads can disappear, but the latest checkpoint and all
        // spent slots cannot; even a warm cache must detect either loss.
        val checkpointPayload = accepted.records.last().action.payload.fileId
        val saved = drive.entries.remove(checkpointPayload)!!
        assertTrue(runCatching { resumed.current() }.isFailure)
        assertTrue(runCatching { authority(drive).current() }.isFailure)
        drive.entries[checkpointPayload] = saved
        val slot = accepted.records.first().cursor.slotId; drive.entries.remove(slot)
        assertTrue(runCatching { resumed.current() }.isFailure)
    } }

    @Test fun catalogCheckpointAndOrdinaryPublicationCompeteForTheSameReservation() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); val a = authority(drive); val b = authority(drive); a.ensure(profile, dir) {}
        val c = edit("Base"); publish(a, c, dir)
        val count = AtomicInteger(); val both = CompletableDeferred<Unit>()
        drive.beforeSlot = { if (count.incrementAndGet() == 2) both.complete(Unit); both.await() }
        val d = edit("Other device")
        val results = withTimeout(20_000) { coroutineScope {
            val p = async { runCatching { a.checkpointCatalog(dir, 1) } }; val q = async { runCatching { publish(b, d, dir) } }
            listOf(p.await(), q.await())
        } }
        assertEquals(1, results.count { it.isSuccess }); assertEquals(1, results.count { it.exceptionOrNull() is SyncAuthorityChanged })
        drive.beforeSlot = {}; drive.allowCleanup = true
        val next = authority(drive)
        if (results[1].isFailure) { assertTrue(next.pruneControl() > 0); publish(next, d, dir) }
        else { assertTrue(next.checkpointCatalog(dir, 1)); assertTrue(next.pruneControl() > 0) }
        assertEquals(setOf(root.id, c.id, d.id), verify(authority(drive)).chain.activeHistory.map { it.id }.toSet())
        assertTrue(next.current()!!.records.all { it.cursor.slotId in drive.entries.keys })
    } }


    /** Use the actual accepted active scope, including after a compact handoff. */
    private suspend fun activeObservation(a: SyncPublicationAuthority): SyncChainObservation {
        val state = a.current()!!
        val observed = SyncRemoteChain.open(state.cursor.target, target.namespace, a.dataFiles) { target.accountId }.observe()
        a.requireAccepted(observed)
        return observed
    }

    private suspend fun publishActiveHistory(a: SyncPublicationAuthority, history: List<SyncCommit>,
        known: Set<String>, dir: File) {
        val active = a.current()!!.cursor.target
        a.publishData(dir) { staged, expected ->
            SyncRemoteChain.open(active, active.namespace, staged) { target.accountId }
                .publishActive(active.scope, history, known, dir, expected) { hash -> File(dir, hash) }.observation
        }
    }

    private suspend fun acknowledgeAndCompact(a: SyncPublicationAuthority, head: SyncCommit, revision: Long, dir: File): SyncCommit {
        val active = a.current()!!.cursor.target
        val ack = SyncDeviceEvent.from(binding().copy(epochId = active.scope.epochId, appliedCommitId = head.id,
            journalRevision = revision), syncId(12), SyncDeviceEventKind.ACKNOWLEDGED)
        val file = File.createTempFile("compact-ack-", ".bin", dir)
        try {
            file.writeBytes(ack.encode()); a.registryFiles.list()
            val saved = a.registryFiles.create(syncDeviceEventName(ack), file, syncDeviceEventProperties(ack))
            val observed = activeObservation(a)
            assertEquals(head, observed.chain.readyHead())
            val inventory = syncRegistryInventory(profile, requireNotNull(saved.createdAtMillis), listOf(SyncDeviceReceipt(ack, requireNotNull(saved.createdAtMillis))))
            val plan = SyncCompactCheckpoint.prepare(active, observed.chain, inventory)!!
            a.compact(a.current()!!.cursor, plan, dir)
            return plan.checkpoint.root
        } finally { file.delete() }
    }

    @Test fun repeatedCatalogsForgetReclaimedOldGenerationsButKeepActiveOmissionAndLatestHandoff() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val a = authority(drive); a.ensure(profile, dir) {}
        val remembered = Memory(); authority(drive, remembered).current()
        var first = root
        val oldEpochs = mutableSetOf<SyncScope>()
        val retiredPhysical = mutableSetOf<String>()
        repeat(5) { generation ->
            val bytes = byteArrayOf(70, generation.toByte(), 90)
            val hash = syncBytesHash(bytes); File(dir, hash).writeBytes(bytes)
            val withImage = SyncCommit.create(first.scope, listOf(first.id), imageContent(listOf(hash), "Generation $generation"))
            publishActiveHistory(a, listOf(first, withImage), setOf(first.id), dir)
            val head = SyncCommit.create(first.scope, listOf(withImage.id), imageContent(emptyList(), "Generation $generation"))
            publishActiveHistory(a, listOf(first, withImage, head), setOf(first.id, withImage.id), dir)
            val before = activeObservation(a); assertEquals(head, before.chain.readyHead())
            val base = a.current()!!
            val image = base.refs.single { it.logicalName == base.cursor.target.imageName(hash) }
            retiredPhysical += image.physical.id
            assertEquals(1, a.removeUnusedImages(base.cursor.target, base.cursor.historyHash, head.id, dir).removedFiles)
            assertTrue(a.checkpointCatalog(dir, 1)); a.pruneControl()
            // Old image bytes are absent, but the live causal graph still
            // mentions this hash. The checkpoint must preserve its omission.
            val cold = authority(drive)
            assertEquals(setOf(hash), activeObservation(cold).omittedImages)
            assertTrue(cold.current()!!.retired.any { it.physical.id == image.physical.id })
            oldEpochs += first.scope
            first = acknowledgeAndCompact(a, head, generation.toLong() + 2, dir)
            assertEquals(first, activeObservation(a).chain.readyHead())
            assertTrue(a.pruneRetiredMetadata() > 0)
            assertTrue(a.checkpointCatalog(dir, 1)); a.pruneControl()
            val reopened = authority(drive); val after = reopened.current()!!
            assertEquals(first, activeObservation(reopened).chain.readyHead())
            assertEquals(setOf("raw-root"), after.retired.map { it.physical.id }.toSet())
            assertEquals(1, after.retirements.size)
            assertEquals(first.scope, after.retirements.single().proof.link.successor)
            assertTrue(after.retirements.single().proof.link.source in oldEpochs)
            assertFalse(hash in after.retiredImageHashes)
            assertTrue(retiredPhysical.none { it in drive.entries.keys })
            assertEquals(first, activeObservation(authority(drive, remembered)).chain.readyHead())
        }
        val final = authority(drive).current()!!
        // Slot fences remain; only the selected registry receipt survives.
        assertEquals(5, final.records.count { it.action is SyncSlotAction.Compact })
        assertEquals(1, final.refs.count { it.logicalName.startsWith(deviceRegistryPrefix(target.namespace)) })
        assertEquals(1, final.retirements.size)
    } }

    @Test fun checkpointDoesNotForgetRetiredObjectOmittedFromListingOrInterruptedCleanup() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val a = authority(drive); a.ensure(profile, dir) {}
        val head = edit("Checkpoint cleanup"); publish(a, head, dir)
        val successor = acknowledgeAndCompact(a, head, 2, dir)
        val pending = a.current()!!.retired.single { !it.raw }
        drive.hidden = pending.physical.id
        assertTrue(a.checkpointCatalog(dir, 1)); a.pruneControl()
        val fresh = authority(drive)
        assertTrue(fresh.current()!!.retired.contains(pending))
        assertTrue(pending.physical.id in drive.entries.keys)
        assertEquals(successor, activeObservation(fresh).chain.readyHead())
        drive.hidden = null
        drive.failAfterDelete = true
        assertTrue(runCatching { fresh.pruneRetiredMetadata() }.isFailure)
        drive.failAfterDelete = false
        val resumed = authority(drive)
        resumed.pruneRetiredMetadata()
        assertFalse(pending.physical.id in drive.entries.keys)
        assertEquals(successor, activeObservation(resumed).chain.readyHead())
        // A subsequent accepted checkpoint may forget the confirmed-absent
        // staged commit without forgetting its immediate adoption proof.
        resumed.registryFiles.list(); event(resumed.registryFiles, dir, SyncDeviceEventKind.CONTACT)
        assertTrue(resumed.checkpointCatalog(dir, 1)); resumed.pruneControl()
        val final = authority(drive).current()!!
        val (retiredReceipts, retiredData) = final.retired.partition { it.logicalName.startsWith(deviceRegistryPrefix(target.namespace)) }
        assertEquals(setOf("raw-root"), retiredData.map { it.physical.id }.toSet())
        // Newly superseded receipts remain deletion obligations until a
        // subsequent catalog confirms their absence, not retained files.
        assertTrue(retiredReceipts.none { it.physical.id in drive.entries.keys })
        assertEquals(1, final.retirements.size)
        assertEquals(successor, activeObservation(authority(drive)).chain.readyHead())
    } }

    private class RegistryMemory(override val installationId: String) : SyncDeviceMemory {
        var saved: SyncDeviceFence? = null
        private var pending: String? = null
        override fun fence() = saved
        override fun remember(fence: SyncDeviceFence) { saved = fence }
        override fun pendingDisconnection() = pending
        override fun beginDisconnection(replicaId: String) { pending = replicaId }
    }
    private fun registry(a: SyncPublicationAuthority, drive: Drive, memory: RegistryMemory) =
        SyncDeviceRegistry(a.registryFiles, target.accountId, target.namespace, memory, { drive.now }) { drive.account }

    @Test fun catalogBoundsRepeatedRegistryReceiptsAndRequiresCoveredSupersededFence() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val a = authority(drive); a.ensure(profile, dir) {}
        val memory = RegistryMemory(syncId(12)); val registry = registry(a, drive, memory)
        var binding = binding()
        registry.contact(binding, dir); registry.acknowledge(binding, dir)
        val original = checkNotNull(memory.saved)
        assertNotNull(original.authorityWitness)
        repeat(12) { day ->
            drive.now += SyncDeviceRegistry.DAY_MS
            binding = binding.copy(journalRevision = day + 2L, appliedStateId = syncId(1000L + day))
            registry.contact(binding, dir); registry.acknowledge(binding, dir)
        }
        val before = registry.inventory(profile)
        val oldRefs = a.current()!!.refs.filter { it.logicalName.startsWith(deviceRegistryPrefix(target.namespace)) }
        assertTrue(oldRefs.size > 20)
        assertTrue(a.checkpointCatalog(dir, 1)); a.pruneControl()
        val reopened = authority(drive); val resumed = registry(reopened, drive, memory)
        assertEquals(before, resumed.inventory(profile))
        assertTrue(reopened.current()!!.refs.count { it.logicalName.startsWith(deviceRegistryPrefix(target.namespace)) } <= 2)
        assertTrue(oldRefs.none { it.physical.id in drive.entries.keys })
        memory.saved = original.copy(authorityWitness = original.authorityWitness!!.copy(previousHash = "f".repeat(64)))
        assertTrue(runCatching { resumed.registration(binding) }.isFailure)
        memory.saved = original.copy(authorityWitness = null)
        assertTrue(runCatching { resumed.registration(binding) }.isFailure)
        memory.saved = original
        assertEquals(SyncDeviceStatus.ACTIVE, resumed.registration(binding).status)
        assertNotEquals(original.recordId, memory.saved!!.recordId)
        resumed.disconnect(binding, dir)
        assertTrue(reopened.checkpointCatalog(dir, 1)); reopened.pruneControl()
        assertEquals(SyncDeviceStatus.DISCONNECTED, resumed.registration(binding).status)
        assertTrue(runCatching { resumed.contact(binding, dir) }.isFailure)
    } }

    @Test fun compactSingleRootRetiresInactiveIdentitiesWithoutRevivingThem() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val a = authority(drive); a.ensure(profile, dir) {}
        val expired = binding().copy(replicaId = syncId(21))
        val terminal = binding().copy(replicaId = syncId(31))
        val em = RegistryMemory(syncId(22)); val tm = RegistryMemory(syncId(32)); val am = RegistryMemory(syncId(12))
        registry(a, drive, em).contact(expired, dir)
        val tr = registry(a, drive, tm); tr.contact(terminal, dir); tr.disconnect(terminal, dir)
        drive.now += SyncDeviceRegistry.EXPIRY_MS
        val ar = registry(a, drive, am); ar.contact(binding(), dir); ar.acknowledge(binding(), dir)
        val inventory = ar.inventory(profile)
        assertEquals(SyncDeviceStatus.EXPIRED, inventory.devices.getValue(expired.replicaId).status)
        assertEquals(SyncDeviceStatus.DISCONNECTED, inventory.devices.getValue(terminal.replicaId).status)
        val oldRefs = a.current()!!.refs.filter { it.logicalName.startsWith(deviceRegistryPrefix(target.namespace)) &&
            it.physical.properties["replica"] != binding().replicaId }
        val observed = activeObservation(a); assertEquals(root, observed.chain.readyHead())
        assertTrue(a.registryRetentionPressure(2))
        val plan = SyncCompactCheckpoint.prepare(target, observed.chain, inventory)!!
        a.compact(a.current()!!.cursor, plan, dir)
        a.pruneRetiredMetadata(); assertTrue(a.checkpointCatalog(dir, 1)); a.pruneControl()
        val reopened = authority(drive); val after = reopened.current()!!
        assertEquals(plan.checkpoint.root, activeObservation(reopened).chain.readyHead())
        assertEquals(setOf(binding().replicaId), registry(reopened, drive, am).inventory(profile).devices.keys)
        assertTrue(oldRefs.none { it.physical.id in drive.entries.keys })
        val returning = registry(reopened, drive, em)
        assertEquals(SyncDeviceStatus.EXPIRED, returning.registration(expired).status)
        assertEquals(SyncDeviceStatus.EXPIRED, registry(reopened, drive, RegistryMemory(syncId(32))).registration(terminal).status)
        assertTrue(runCatching { returning.contact(expired, dir) }.isFailure)
        assertTrue(runCatching { returning.requireBootstrapAllowed(expired) }.isFailure)
        assertEquals(after.cursor, reopened.current()!!.cursor)
        returning.disconnect(expired, dir)
        assertEquals(SyncDeviceStatus.DISCONNECTED, returning.registration(expired).status)
        assertEquals(plan.checkpoint.root, activeObservation(reopened).chain.readyHead())
    } }

    @Test fun sealedDirectoryReclaimsOrdinarySlotsAndLoadsOnlyRequestedHistoricalWitnesses() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val memory = Memory(); val dm = RegistryMemory(syncId(12))
        val a = authority(drive, memory, deviceWitness = { dm.saved?.authorityWitness }); a.ensure(profile, dir) {}
        val c = edit("Current after seals"); publish(a, c, dir)
        val first = a.current()!!.firstRecord!!; assertNotNull(first.firstSealId)
        val reg = registry(a, drive, dm)
        reg.contact(binding(), dir); reg.acknowledge(binding(), dir)
        val oldFence = checkNotNull(dm.saved)
        val oldWitness = a.current()!!.witness()
        assertTrue(oldWitness.sequence > 1)
        val reclaimed = mutableSetOf<String>()
        repeat(5) { generation ->
            // Four accepted registry publications plus a Catalog per segment.
            repeat(4) {
                drive.now += 1000
                a.registryFiles.list(); event(a.registryFiles, dir)
            }
            assertTrue(a.checkpointCatalog(dir, 1))
            val before = a.current()!!
            reclaimed += before.records.filter { it.cursor.sequence > 0L }.map { it.cursor.slotId }
            assertTrue(a.sealDue(1)); assertTrue(a.sealCatalog(dir, 1))
            val sealed = a.current()!!
            assertEquals(generation + 1, sealed.seals.size); assertTrue(sealed.records.isEmpty())
            assertTrue(sealed.archivedPhysicalSlots.isNotEmpty())
            assertTrue(a.pruneControl() > 0)
            val after = a.current()!!
            assertEquals(sealed.cursor, after.cursor); assertTrue(after.archivedPhysicalSlots.isEmpty())
            assertTrue(reclaimed.none { it in drive.entries.keys })
            assertEquals(setOf(first.cursor.slotId), drive.entries.values.filter { it.first.properties["syncSlotRecord"] == "1" }.map { it.first.id }.toSet())
            assertEquals(1, drive.entries.values.count { it.first.properties["syncAuthoritySealObject"] == "catalog" })
        }
        val current = a.current()!!
        val proofIds = current.seals.map { it.seal.proof.fileId }.toSet()
        assertEquals(5, proofIds.size); assertEquals(5, drive.entries.values.count { it.first.properties["syncAuthoritySeal"] == "1" })
        val proofBytes = current.seals.sumOf { it.seal.proof.size }
        assertEquals(reclaimed.size * 64, proofBytes)
        println("Seal lifecycle: ${reclaimed.size} ordinary slot files reclaimed, ${current.seals.size} permanent seals, $proofBytes cursor-proof bytes")
        drive.mediaReads.clear()
        val fresh = authority(drive)
        assertEquals(c, verify(fresh).chain.readyHead())
        assertTrue(proofIds.none { (drive.mediaReads[it]?.get() ?: 0) > 0 })
        assertTrue(current.seals.dropLast(1).none { it.seal.catalog.fileId in drive.entries.keys })
        // Both independently persisted local fences can require the old table.
        drive.mediaReads.clear(); dm.saved = oldFence
        val returning = authority(drive, Memory().apply { saved = oldWitness }, deviceWitness = { dm.saved?.authorityWitness })
        val restored = returning.current()!!
        assertTrue(restored.covers(oldWitness)); assertTrue(restored.covers(oldFence.authorityWitness!!))
        assertTrue(restored.covers(current.witness()))
        assertEquals(1, proofIds.count { (drive.mediaReads[it]?.get() ?: 0) > 0 })
        assertFalse(restored.covers(oldWitness.copy(previousHash = "f".repeat(64))))
        assertEquals(SyncDeviceStatus.ACTIVE, registry(returning, drive, dm).registration(binding()).status)
        val forged = authority(drive, Memory().apply { saved = oldWitness.copy(previousHash = "f".repeat(64)) })
        assertTrue(runCatching { forged.current() }.isFailure)
        assertEquals(c, verify(returning).chain.readyHead())
        // Missing permanent evidence must block even a warm verified cache.
        val missing = current.seals.first().seal.proof.fileId
        val removed = drive.entries.remove(missing)!!
        assertTrue(runCatching { returning.current() }.isFailure)
        drive.entries[missing] = removed
        assertEquals(c, verify(returning).chain.readyHead())
    } }

    @Test fun staleWriterCanRecreatePhysicalSlotButCannotReviveItsBranchAfterSeal() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val a = authority(drive); val b = authority(drive); a.ensure(profile, dir) {}
        val c = edit("First"); publish(a, c, dir)
        val old = a.current()!!.cursor
        val paused = CompletableDeferred<Unit>(); val resume = CompletableDeferred<Unit>(); val count = AtomicInteger()
        drive.beforeSlot = { if (count.incrementAndGet() == 1) { paused.complete(Unit); resume.await() } }
        val loser = edit("Must not appear")
        withTimeout(30_000) { coroutineScope {
            val task = async { runCatching { publish(b, loser, dir) } }
            paused.await()
            // A transfer can be absent from a paginated listing at retirement.
            // Keep the stale author's staged data/payload physically present
            // so its resumed reserved create really can succeed.
            val staleObjects = drive.entries.values.map { it.first }.filter {
                syncParsePreparedName(target.namespace, it.name)?.predecessor == old.previousHash
            }.map { it.id }.toSet()
            assertTrue(staleObjects.size >= 2); drive.hiddenIds.addAll(staleObjects)
            try {
                a.registryFiles.list(); event(a.registryFiles, dir)
                assertTrue(a.checkpointCatalog(dir, 1)); assertTrue(a.sealCatalog(dir, 1)); a.pruneControl()
                assertFalse(old.slotId in drive.entries.keys)
                assertTrue(staleObjects.all { it in drive.entries.keys })
            } finally { drive.hiddenIds.clear(); resume.complete(Unit) }
            assertTrue(task.await().isFailure)
            // The fake provider intentionally allows re-creating deleted IDs.
            assertTrue(old.slotId in drive.entries.keys)
            val staleRecord = SyncSlotRecord.decode(old, drive.entries.getValue(old.slotId).second)
            assertTrue(staleRecord.action is SyncSlotAction.Publish)
            val fresh = authority(drive); val state = fresh.current()!!
            assertTrue(old.slotId in state.archivedPhysicalSlots)
            assertEquals(c, verify(fresh).chain.readyHead())
            assertFalse(verify(fresh).chain.activeHistory.any { it.id == loser.id })
            assertTrue(runCatching { authority(drive, Memory().apply {
                saved = state.witness().copy(sequence = staleRecord.next.sequence, nextSlotId = staleRecord.next.slotId,
                    previousHash = staleRecord.next.previousHash)
            }).current() }.isFailure)
            assertTrue(fresh.pruneControl() > 0)
            assertFalse(old.slotId in drive.entries.keys)
            assertTrue(staleObjects.none { it in drive.entries.keys })
            assertEquals(c, verify(authority(drive)).chain.readyHead())
        } }
    } }

    @Test fun sealOwnsExactCatalogDespiteNewerCheckpointAndUnknownAcceptance() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); seed(drive); drive.allowCleanup = true
        val a = authority(drive); val b = authority(drive); a.ensure(profile, dir) {}
        val c = edit("Retained"); publish(a, c, dir)
        a.registryFiles.list(); event(a.registryFiles, dir); assertTrue(a.checkpointCatalog(dir, 1))
        val before = a.current()!!; val older = before.records.last(); val id = before.nextSealId!!
        val paused = CompletableDeferred<Unit>(); val resume = CompletableDeferred<Unit>()
        drive.beforeSeal = { paused.complete(Unit); resume.await() }
        drive.loseSeal = true
        withTimeout(30_000) { coroutineScope {
            val task = async { runCatching { a.sealCatalog(dir, 1) } }
            paused.await()
            try {
                b.registryFiles.list(); event(b.registryFiles, dir); assertTrue(b.checkpointCatalog(dir, 1)); b.pruneControl()
                assertFalse(older.action.payload.fileId in drive.entries.keys)
            } finally { resume.complete(Unit) }
            assertTrue(task.await().isFailure)
        } }
        drive.beforeSeal = {}; drive.loseSeal = false
        // Delayed listing of the seal must not hide the exact reserved object.
        drive.hidden = id
        val resumed = authority(drive); val state = resumed.current()!!
        assertEquals(1, state.seals.size); assertEquals(id, state.seals.single().seal.sealId)
        assertTrue(state.records.isNotEmpty()); assertEquals(c, verify(resumed).chain.readyHead())
        val firstCopy = state.seals.single().seal.catalog.fileId
        assertTrue(firstCopy in drive.entries.keys)
        drive.hidden = null; drive.failAfterDelete = true
        assertTrue(runCatching { resumed.pruneControl() }.isFailure)
        drive.failAfterDelete = false
        assertEquals(c, verify(authority(drive)).chain.readyHead())
        assertTrue(resumed.sealCatalog(dir, 1)); resumed.pruneControl()
        val fresh = authority(drive); assertEquals(c, verify(fresh).chain.readyHead())
        assertEquals(2, fresh.current()!!.seals.size)
        assertFalse(firstCopy in drive.entries.keys)
        assertEquals(1, drive.entries.values.count { it.first.properties["syncAuthoritySealObject"] == "catalog" })
    } }

}
