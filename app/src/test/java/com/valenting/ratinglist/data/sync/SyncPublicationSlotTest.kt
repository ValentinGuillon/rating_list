package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudReservedFiles
import com.valenting.ratinglist.data.cloud.CloudSlotOccupied
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class SyncPublicationSlotTest {
    private val target = SyncRemoteTarget("account-A", "debug", SyncScope(syncId(1), syncId(2)))
    private val root = SyncCommit.create(target.scope, emptyList(), shared(syncCollection()))
    private val head = SyncCommit.create(target.scope, listOf(root.id), shared(syncCollection().let { s ->
        s.copy(collection = s.collection.copy(name = "Updated", nameKey = "updated"))
    }))
    private val chain = SyncEpochChain.verify(target.scope, listOf(root, head))
    private fun checkpoint(): SyncCompactCheckpoint {
        val binding = SyncEnrollmentRow(accountId = target.accountId, namespace = target.namespace, profileId = target.scope.profileId,
            epochId = target.scope.epochId, replicaId = syncId(10), appliedCommitId = head.id, appliedStateId = syncId(11),
            journalRevision = 1, protocolVersion = SyncCommit.VERSION)
        val ack = SyncDeviceReceipt(SyncDeviceEvent.from(binding, syncId(12), SyncDeviceEventKind.ACKNOWLEDGED), 1_800_000_000_000L)
        return SyncCompactCheckpoint.prepare(target, chain, SyncDeviceInventory(ack.createdAt,
            mapOf(binding.replicaId to SyncDeviceRegistration(binding.replicaId, SyncDeviceStatus.ACTIVE, ack, ack, null))))!!.checkpoint
    }
    private class Drive : CloudReservedFiles {
        val objects = ConcurrentHashMap<String, Pair<CloudFile, ByteArray>>()
        val reserved = ConcurrentHashMap.newKeySet<String>()
        private val counter = AtomicInteger()
        var account = "account-A"
        var beforeClaim: suspend () -> Unit = {}
        var loseResponse = false
        var hideId: String? = null
        var failFind = false
        var noChecksum = false
        var claimAttempts = AtomicInteger()
        override suspend fun reserveId(): String = "reserved-${counter.incrementAndGet()}".also { reserved.add(it) }
        override suspend fun findReserved(id: String): CloudFile? {
            if (failFind) throw IOException("Read not available")
            return if (id == hideId) null else objects[id]?.first
        }
        override suspend fun list(): List<CloudFile> = error("Slot arbitration must not depend on listings")
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            val id = "object-${counter.incrementAndGet()}"
            return store(id, name, file, properties)
        }
        private fun store(id: String, name: String, file: File, properties: Map<String, String>): CloudFile {
            val bytes = file.readBytes()
            val entry = CloudFile(id, name, bytes.size.toLong(), if (noChecksum) null else syncBytesHash(bytes), properties)
            if (objects.putIfAbsent(id, entry to bytes) != null) throw CloudSlotOccupied()
            return entry
        }
        override suspend fun createReserved(id: String, name: String, file: File, properties: Map<String, String>): CloudFile {
            require(id in reserved); claimAttempts.incrementAndGet(); beforeClaim()
            val saved = store(id, name, file, properties)
            if (loseResponse) throw IOException("Lost successful response")
            return saved
        }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T = objects.getValue(id).second.inputStream().use(read)
        override suspend fun delete(id: String): Unit = error("Slots cannot delete anything")
        fun transport() = SyncPublicationSlot(this, "account-A", "debug") { account }
    }
    private suspend fun scratch(block: suspend (File) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("slot-test-").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }
    private suspend fun cursor(drive: Drive, cp: SyncCompactCheckpoint) = SyncSlotCursor(target, drive.reserveId(), 0,
        "0".repeat(64), cp.sourceManifestHash, cp.registryHash)
    private suspend fun publication(transport: SyncPublicationSlot, c: SyncSlotCursor, dir: File, label: String = "new write") =
        SyncSlotAction.Publish(transport.stage(c, label.toByteArray(), dir), syncBytesHash(label.toByteArray()), c.registryHash)
    private fun rendezvous(drive: Drive) {
        val both = CompletableDeferred<Unit>(); val count = AtomicInteger()
        drive.beforeClaim = { if (count.incrementAndGet() == 2) both.complete(Unit); both.await() }
    }

    @Test fun twoCompetingPublicationsAtOneReservedIdHaveExactlyOneWinner() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val c = cursor(drive, checkpoint())
        val a = publication(slots, c, dir, "A"); val b = publication(slots, c, dir, "B")
        rendezvous(drive)
        val results = coroutineScope { val first = async { slots.claimPublication(c, target, a, dir) }; val second = async { slots.claimPublication(c, target, b, dir) }; listOf(first.await(), second.await()) }
        assertEquals(1, results.count { it is SyncSlotOutcome.Accepted }); assertEquals(1, results.count { it is SyncSlotOutcome.Competing })
        assertEquals(results[0].record, results[1].record); assertEquals(results[0].record, slots.read(c))
        assertEquals(2, drive.claimAttempts.get()); assertEquals(1, drive.objects.keys.count { it == c.slotId })
        assertEquals(c.sequence + 1, results[0].record.next.sequence); assertEquals(results[0].record.id, results[0].record.next.previousHash)
        assertEquals(target, results[0].record.next.target)
    } }

    @Test fun compactionAndPublicationCompeteForExactlyTheSameSlot() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val cp = checkpoint(); val c = cursor(drive, cp)
        val write = publication(slots, c, dir); val compact = SyncSlotAction.Compact(slots.stage(c, cp.encode(), dir),
            cp.successorManifestHash, cp.registryHash, cp.link)
        rendezvous(drive)
        val results = coroutineScope { val first = async { slots.claimPublication(c, target, write, dir) }; val second = async { slots.claimCompaction(c, compact, dir) }; listOf(first.await(), second.await()) }
        assertEquals(1, results.count { it is SyncSlotOutcome.Accepted }); assertEquals(results[0].record, results[1].record)
        val winner = results[0].record
        if (winner.action is SyncSlotAction.Compact) {
            assertEquals(cp.root.scope, winner.next.target.scope)
            assertTrue(runCatching { slots.claimPublication(winner.next, target, write, dir) }.isFailure)
        } else {
            assertEquals(target.scope, winner.next.target.scope)
            assertTrue(runCatching { slots.claimCompaction(winner.next, compact.copy(historyHash = winner.next.historyHash), dir) }.isFailure)
        }
        assertEquals(2, drive.claimAttempts.get())
    } }

    @Test fun acceptedCompactionRejectsOldWriterEvenWhenItKnowsNextReservedId() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val cp = checkpoint(); val c = cursor(drive, cp)
        val compact = SyncSlotAction.Compact(slots.stage(c, cp.encode(), dir), cp.successorManifestHash, cp.registryHash, cp.link)
        val write = publication(slots, c, dir)
        val accepted = slots.claimCompaction(c, compact, dir)
        assertTrue(accepted is SyncSlotOutcome.Accepted)
        assertTrue(slots.claimPublication(c, target, write, dir) is SyncSlotOutcome.Competing)
        assertTrue(runCatching { slots.claimPublication(accepted.record.next, target, write, dir) }.isFailure)
        assertEquals(cp.successorManifestHash, accepted.record.next.historyHash)
        assertEquals(cp.root.scope, accepted.record.next.target.scope)
        val next = accepted.record.next; val newWrite = publication(slots, next, dir, "successor write")
        assertTrue(slots.claimPublication(next, next.target, newWrite, dir) is SyncSlotOutcome.Accepted)
        assertEquals(2, drive.claimAttempts.get())
    } }

    @Test fun lostResponseAndDelayedVisibilityRetrySameSlotWithoutOverwriting() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val c = cursor(drive, checkpoint()); val write = publication(slots, c, dir)
        drive.loseResponse = true
        assertTrue(runCatching { slots.claimPublication(c, target, write, dir) }.isFailure)
        val bytes = drive.objects.getValue(c.slotId).second.copyOf()
        drive.loseResponse = false; drive.hideId = c.slotId
        assertTrue(runCatching { slots.claimPublication(c, target, write, dir) }.exceptionOrNull() is SyncSlotUnconfirmed)
        assertArrayEquals(bytes, drive.objects.getValue(c.slotId).second)
        drive.hideId = null
        val result = drive.transport().claimPublication(c, target, write, dir)
        assertTrue(result is SyncSlotOutcome.Accepted); assertEquals(2, drive.claimAttempts.get())
        assertArrayEquals(bytes, result.record.encode())
    } }

    @Test fun compactionRejectsInvalidSourceAndUnchangedHistoryBeforeClaim() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val cp = checkpoint(); val c = cursor(drive, cp)
        val compact = SyncSlotAction.Compact(slots.stage(c, cp.encode(), dir), cp.successorManifestHash, cp.registryHash, cp.link)
        assertTrue(runCatching { slots.claimCompaction(c, compact.copy(registryHash = "not-a-hash"), dir) }.isFailure)
        assertTrue(runCatching { slots.claimCompaction(c, compact.copy(historyHash = c.historyHash), dir) }.isFailure)
        assertTrue(runCatching { slots.claimCompaction(c.copy(target = target.copy(scope = cp.root.scope)), compact, dir) }.isFailure)
        assertNull(slots.read(c)); assertEquals(0, drive.claimAttempts.get())
    } }

    @Test fun unsupportedRetireActionAndInvalidSealAnchorsAreRejected() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val cp = checkpoint(); val c = cursor(drive, cp)
        val compact = SyncSlotAction.Compact(slots.stage(c, cp.encode(), dir), cp.successorManifestHash, cp.registryHash, cp.link)
        val record = SyncSlotRecord(c, drive.reserveId(), compact, drive.reserveId())
        val encoded = record.encode()
        assertEquals(record, SyncSlotRecord.decode(c, encoded))
        val parts = encoded.toString(Charsets.US_ASCII).split('\n').toMutableList()
        assertEquals("COMPACT", parts[16]); assertEquals(record.firstSealId, parts[17])
        parts[17] = ""
        assertTrue(runCatching { SyncSlotRecord.decode(c, parts.joinToString("\n").toByteArray(Charsets.US_ASCII)) }.isFailure)
        parts[16] = "RETIRE"; parts[17] = target.scope.epochId
        assertTrue(runCatching { SyncSlotRecord.decode(c, parts.joinToString("\n").toByteArray(Charsets.US_ASCII)) }.isFailure)
        parts[16] = "COMPACT"; parts[17] = c.slotId
        assertTrue(runCatching { SyncSlotRecord.decode(c, parts.joinToString("\n").toByteArray(Charsets.US_ASCII)) }.isFailure)
        assertTrue(runCatching { record.copy(cursor = c.copy(sequence = 1)) }.isFailure)
        assertEquals(0, drive.claimAttempts.get())
    } }

    @Test fun payloadMustBeBoundToTheExactPredecessorBeforeClaimOrReadback() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val c = cursor(drive, checkpoint())
        val write = publication(slots, c, dir)
        val good = drive.objects.getValue(write.payload.fileId)
        val oldName = "${syncSlotPrefix(target.namespace)}${target.scope.profileId}-payload-${write.payload.hash}.bin"
        val wrongName = syncPreparedName(target.namespace, "payload", "a".repeat(64), write.payload.hash)
        for (name in listOf(oldName, wrongName)) {
            drive.objects[write.payload.fileId] = good.first.copy(name = name) to good.second
            assertTrue(runCatching { slots.claimPublication(c, target, write, dir) }.isFailure)
            assertEquals(0, drive.claimAttempts.get()); assertNull(slots.read(c))
        }
        drive.objects[write.payload.fileId] = good
        assertTrue(slots.claimPublication(c, target, write, dir) is SyncSlotOutcome.Accepted)
        drive.objects[write.payload.fileId] = good.first.copy(name = oldName) to good.second
        assertTrue(runCatching { slots.read(c) }.isFailure)
        assertTrue(runCatching { slots.requireRetainedPayload(slots.readRecord(c)!!, emptyMap()) }.isFailure)
        drive.objects[write.payload.fileId] = good
        assertNotNull(slots.read(c))
    } }

    @Test fun corruptStagedPayloadCannotBeAcceptedAndMissingPayloadBlocksReadback() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val c = cursor(drive, checkpoint()); val write = publication(slots, c, dir)
        val good = drive.objects.getValue(write.payload.fileId)
        drive.objects[write.payload.fileId] = good.first to good.second.copyOf().apply { this[0] = 0 }
        assertTrue(runCatching { slots.claimPublication(c, target, write, dir) }.isFailure)
        assertEquals(0, drive.claimAttempts.get())
        drive.objects[write.payload.fileId] = good
        assertTrue(slots.claimPublication(c, target, write, dir) is SyncSlotOutcome.Accepted)
        drive.hideId = write.payload.fileId
        assertTrue(runCatching { slots.read(c) }.exceptionOrNull() is SyncSlotUnconfirmed)
    } }

    @Test fun slotBytesBindExactPriorCursorAndAccountEvenWithoutProviderChecksum() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive().apply { noChecksum = true }; val slots = drive.transport(); val c = cursor(drive, checkpoint()); val write = publication(slots, c, dir)
        val actual = slots.claimPublication(c, target, write, dir).record
        assertEquals(actual, slots.read(c))
        assertTrue(runCatching { slots.read(c.copy(previousHash = "a".repeat(64))) }.isFailure)
        assertTrue(runCatching { slots.read(c.copy(sequence = 1)) }.isFailure)
        assertTrue(runCatching { slots.read(c.copy(target = target.copy(namespace = "release"))) }.isFailure)
        drive.account = "other"; assertTrue(runCatching { slots.read(c) }.isFailure); drive.account = "account-A"
        val original = drive.objects.getValue(c.slotId)
        drive.objects[c.slotId] = original.first to original.second.copyOf().apply { this[0] = 0 }
        assertTrue(runCatching { slots.read(c) }.isFailure)
    } }

    @Test fun transientLookupFailureDoesNotAuthorizeCreation() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val slots = drive.transport(); val c = cursor(drive, checkpoint()); val write = publication(slots, c, dir)
        drive.failFind = true
        assertTrue(runCatching { slots.claimPublication(c, target, write, dir) }.isFailure)
        assertEquals(0, drive.claimAttempts.get())
        drive.failFind = false
        assertTrue(slots.claimPublication(c, target, write, dir) is SyncSlotOutcome.Accepted)
    } }
}
