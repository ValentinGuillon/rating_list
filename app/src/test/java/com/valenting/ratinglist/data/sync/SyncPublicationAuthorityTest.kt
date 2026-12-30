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
        var loseRoot = false
        var loseSlot = false
        var hidden: String? = null
        var allowCleanup = false
        var failAfterDelete = false
        var beforeSlot: suspend () -> Unit = {}
        fun namespace(prefix: String): CloudReservedFiles = object : CloudReservedFiles {
            override suspend fun list() = entries.values.map { it.first }.filter { it.name.startsWith(prefix) && it.id != hidden }
            override suspend fun reserveId() = "reserved-${serial.incrementAndGet()}".also { reservations.add(it) }
            override suspend fun findReserved(id: String) = entries[id]?.first?.also { require(it.name.startsWith(prefix)) }
            override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile =
                add("file-${serial.incrementAndGet()}", name, file.readBytes(), properties)
            override suspend fun createReserved(id: String, name: String, file: File, properties: Map<String, String>): CloudFile {
                require(id in reservations && name.startsWith(prefix))
                if (properties["syncSlotRecord"] == "1") beforeSlot()
                val saved = add(id, name, file.readBytes(), properties)
                if (loseRoot && properties["syncAuthority"] == "1" || loseSlot && properties["syncSlotRecord"] == "1") throw IOException("Lost response")
                return saved
            }
            override suspend fun <T> read(id: String, read: (InputStream) -> T): T = entries.getValue(id).second.inputStream().use(read)
            override suspend fun delete(id: String) {
                check(allowCleanup) { "Unexpected authority deletion" }
                entries.remove(id)
                if (failAfterDelete) throw IOException("Lost delete response")
            }
        }
        fun add(id: String, name: String, bytes: ByteArray, properties: Map<String, String>): CloudFile {
            val file = CloudFile(id, name, bytes.size.toLong(), syncBytesHash(bytes), properties, 1_800_000_000_000L)
            if (entries.putIfAbsent(id, file to bytes) != null) throw CloudSlotOccupied()
            return file
        }
    }
    private fun authority(drive: Drive, memory: Memory = Memory(), account: String = target.accountId) = SyncPublicationAuthority(
        drive.namespace(target.prefix), drive.namespace(deviceRegistryPrefix(target.namespace)),
        drive.namespace(syncSlotPrefix(target.namespace)), account, target.namespace, memory) { drive.account }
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

}
