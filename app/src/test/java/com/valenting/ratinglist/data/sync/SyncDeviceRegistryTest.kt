package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.util.UUID

class SyncDeviceRegistryTest {
    private fun id() = UUID.randomUUID().toString()
    private class Memory(override val installationId: String = UUID.randomUUID().toString()) : SyncDeviceMemory {
        var value: SyncDeviceFence? = null
        override fun fence() = value
        override fun remember(fence: SyncDeviceFence) { value = fence }
        private var pending: String? = null
        override fun pendingDisconnection() = pending
        override fun beginDisconnection(replicaId: String) { pending = replicaId }
    }
    private class Drive : CloudFiles {
        var now = 1_800_000_000_000L
        var account = "account-a"
        var failAfter = false
        var noChecksum = false
        var reads = 0
        var lists = 0
        var filter: (List<CloudFile>) -> List<CloudFile> = { it }
        val records = linkedMapOf<CloudFile, ByteArray>()
        override suspend fun list() = filter(records.keys.toList()).also { lists++ }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            val bytes = file.readBytes()
            val entry = CloudFile("record-${records.size}", name, bytes.size.toLong(),
                if (noChecksum) null else syncBytesHash(bytes), properties, now)
            records[entry] = bytes
            check(!failAfter) { "Lost response after create" }
            return entry
        }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            reads++
            return records.entries.single { it.key.id == id }.value.inputStream().use(read)
        }
        override suspend fun delete(id: String) = error("Registry cannot delete any record")
        fun registry(memory: Memory = Memory()) = SyncDeviceRegistry(this, "account-a", "debug", memory, { now }, { account })
    }
    private fun binding() = SyncEnrollmentRow(accountId = "account-a", namespace = "debug", profileId = id(),
        epochId = id(), replicaId = id(), appliedCommitId = "a".repeat(64), appliedStateId = id(), journalRevision = 0, protocolVersion = 2)
    private suspend fun scratch(block: suspend (File) -> Unit) {
        val dir = java.nio.file.Files.createTempDirectory("registry-test-").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun contactsAreNotAcknowledgementsAndUnchangedContactsAreCoalesced() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val r = drive.registry(); val a = binding()
        assertEquals(SyncDeviceStatus.UNREGISTERED, r.registration(a).status)
        r.contact(a, dir)
        assertEquals(SyncDeviceStatus.ACTIVE, r.registration(a).status)
        assertNull(r.registration(a).acknowledgement)
        val contact = r.registration(a).lastContact!!
        r.contact(a, dir); assertEquals(1, drive.records.size)
        r.acknowledge(a, dir); assertEquals(2, drive.records.size)
        assertTrue(r.registration(a).acknowledgement!!.event.matches(a))
        r.acknowledge(a.copy(journalRevision = 1), dir); assertEquals(2, drive.records.size)
        val changed = a.copy(appliedCommitId = "b".repeat(64), appliedStateId = id(), journalRevision = 2)
        r.contact(changed, dir); assertTrue(r.registration(a).acknowledgement!!.event.matches(a))
        r.acknowledge(changed, dir)
        assertTrue(r.registration(a).acknowledgement!!.event.matches(changed))
        assertEquals(3, drive.records.size)
        drive.now += SyncDeviceRegistry.DAY_MS
        r.contact(changed, dir)
        assertEquals(4, drive.records.size)
        assertTrue(r.registration(a).lastContact!!.createdAt > contact.createdAt)
        assertTrue(r.registration(a).acknowledgement!!.event.matches(changed))
    } }

    @Test fun expirationUsesServiceClockAndNeverExpiresBefore365DaysSinceContact() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val r = drive.registry(); val a = binding()
        r.contact(a, dir); r.acknowledge(a, dir)
        drive.now += SyncDeviceRegistry.INACTIVITY_MS
        assertEquals(SyncDeviceStatus.ACTIVE, r.registration(a).status)
        drive.now += SyncDeviceRegistry.RENEW_MS - 1
        assertEquals(SyncDeviceStatus.ACTIVE, r.registration(a).status)
        drive.now++
        assertEquals(SyncDeviceStatus.EXPIRED, r.registration(a).status)
        val records = drive.records.keys.toSet()
        assertTrue(runCatching { r.contact(a, dir) }.exceptionOrNull() is SyncDeviceInactive)
        assertTrue(runCatching { r.acknowledge(a, dir) }.exceptionOrNull() is SyncDeviceInactive)
        assertEquals(records, drive.records.keys.toSet())
    } }

    @Test fun independentDevicesAndTerminalRecordsDoNotChangeEachOthersCoverage() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val ra = drive.registry(); val rb = drive.registry()
        val a = binding(); val b = a.copy(replicaId = id(), appliedStateId = id())
        ra.contact(a, dir); ra.acknowledge(a, dir); rb.contact(b, dir)
        assertNull(rb.registration(b).acknowledgement)
        val terminal = rb.disconnect(b, dir)
        assertEquals(SyncDeviceStatus.DISCONNECTED, rb.registration(b).status)
        assertEquals(terminal, rb.disconnect(b, dir))
        assertEquals(SyncDeviceStatus.ACTIVE, ra.registration(a).status)
        assertTrue(ra.registration(a).acknowledgement!!.event.matches(a))
        val new = b.copy(replicaId = id())
        rb.contact(new, dir); rb.acknowledge(new, dir)
        assertEquals(SyncDeviceStatus.DISCONNECTED, rb.registration(b).status)
        assertEquals(SyncDeviceStatus.ACTIVE, rb.registration(new).status)
        assertEquals(3, rb.inventory(a.profileId).devices.size)
        assertTrue(runCatching { rb.contact(b, dir) }.exceptionOrNull() is SyncDeviceInactive)
    } }

    @Test fun lostTerminalUploadResponseCanBeRetriedWithoutAnotherRegistration() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val memory = Memory(); val r = drive.registry(memory); val a = binding()
        r.contact(a, dir); r.acknowledge(a, dir)
        drive.failAfter = true
        assertTrue(runCatching { r.disconnect(a, dir) }.isFailure)
        drive.failAfter = false
        val reopened = drive.registry(memory)
        assertEquals(SyncDeviceStatus.DISCONNECTED, reopened.registration(a).status)
        assertTrue(runCatching { reopened.contact(a, dir) }.exceptionOrNull() is SyncDeviceInactive)
        val saved = drive.records.keys.toSet()
        reopened.disconnect(a, dir)
        assertEquals(saved, drive.records.keys.toSet())
    } }

    @Test fun observedRegistryFenceCannotSilentlyDisappearAndCopiedReplicaCannotEnroll() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val memory = Memory(); val r = drive.registry(memory); val a = binding()
        r.contact(a, dir); r.acknowledge(a, dir)
        val saved = drive.records.keys.toSet()
        val fresh = drive.registry(memory)
        drive.filter = { emptyList() }
        assertTrue(runCatching { fresh.contact(a, dir) }.exceptionOrNull() is SyncDeviceRegistryBlocked)
        drive.filter = { it }
        assertTrue(runCatching { drive.registry().contact(a, dir) }.exceptionOrNull() is SyncDeviceRegistryBlocked)
        assertEquals(saved, drive.records.keys.toSet())
    } }

    @Test fun malformedMetadataWrongAccountAndMissingServiceTimeFailClosed() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val a = binding(); val memory = Memory(); val r = drive.registry(memory)
        r.contact(a, dir)
        val entry = drive.records.entries.single(); val record = entry.key; val bytes = entry.value
        drive.records.clear(); drive.records[record.copy(properties = record.properties + ("hash" to "0".repeat(64)))] = bytes
        assertTrue(runCatching { drive.registry(memory).contact(a, dir) }.isFailure)
        drive.records.clear(); drive.records[record.copy(createdAtMillis = null)] = bytes
        assertTrue(runCatching { drive.registry(memory).contact(a, dir) }.isFailure)
        drive.records.clear(); drive.records[record] = bytes
        drive.account = "other"
        assertTrue(runCatching { drive.registry(memory).contact(a, dir) }.isFailure)
        drive.account = "account-a"; drive.now -= 10_000
        assertTrue(runCatching { drive.registry(memory).contact(a, dir) }.isFailure)
        assertEquals(1, drive.records.size)
    } }

    @Test fun checksumFallbackReadsOriginalBytesAndRejectsChangedListing() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); drive.noChecksum = true; val memory = Memory(); val a = binding()
        drive.registry(memory).contact(a, dir)
        val count = drive.reads
        assertEquals(SyncDeviceStatus.ACTIVE, drive.registry(memory).registration(a).status)
        assertTrue(drive.reads > count)
        val entry = drive.records.entries.single(); val file = entry.key
        val original = entry.value.copyOf(); val bytes = original.copyOf(); bytes[0] = 0
        drive.records[file] = bytes
        assertTrue(runCatching { drive.registry(memory).registration(a) }.isFailure)
        drive.records[file] = original
        var first = true
        drive.filter = { list -> if (first) list.also { first = false } else emptyList() }
        assertTrue(runCatching { drive.registry(memory).registration(a) }.isFailure)
    } }

    @Test fun anotherProfileInSameRegistryCannotAuthorizeNewSharedOrigin() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val r = drive.registry(); val a = binding()
        r.contact(a, dir)
        assertTrue(runCatching { r.inventory(id()) }.exceptionOrNull() is SyncDeviceRegistryBlocked)
        assertEquals(1, drive.records.size)
    } }
    @Test fun durableUnlinkIntentBlocksPublicationEvenWhenTerminalListingIsDelayed() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val memory = Memory(); val a = binding(); val r = drive.registry(memory)
        r.contact(a, dir); r.acknowledge(a, dir)
        drive.failAfter = true
        assertTrue(runCatching { r.disconnect(a, dir) }.isFailure)
        drive.failAfter = false
        drive.filter = { it.filterNot { record -> record.properties["event"] == SyncDeviceEventKind.DISCONNECTED.name } }
        val reopened = drive.registry(memory)
        assertEquals(SyncDeviceStatus.ACTIVE, reopened.registration(a).status)
        assertTrue(reopened.disconnectionPending(a))
        assertTrue(runCatching { reopened.contact(a, dir) }.exceptionOrNull() is SyncDeviceInactive)
        assertTrue(runCatching { reopened.requireBootstrapAllowed(a) }.exceptionOrNull() is SyncDeviceInactive)
        drive.filter = { it }
        reopened.disconnect(a, dir)
        assertEquals(SyncDeviceStatus.DISCONNECTED, reopened.registration(a).status)
    } }

    @Test fun delayedTerminalListingAndSubsequentLocalEditReuseOneLogicalUnlinkRecord() = runBlocking<Unit> { scratch { dir ->
        val drive = Drive(); val r = drive.registry(); val a = binding()
        r.contact(a, dir); r.acknowledge(a, dir)
        drive.failAfter = true
        assertTrue(runCatching { r.disconnect(a, dir) }.isFailure)
        drive.failAfter = false
        val hidden = drive.records.keys.single { it.properties["event"] == SyncDeviceEventKind.DISCONNECTED.name }
        drive.filter = { records -> records.filterNot { it.id == hidden.id } }
        val edited = a.copy(appliedCommitId = "b".repeat(64), appliedStateId = id(), journalRevision = 1)
        val terminal = r.disconnect(edited, dir)
        drive.filter = { it }
        assertEquals(SyncDeviceStatus.DISCONNECTED, r.registration(edited).status)
        assertEquals(terminal, r.disconnect(a, dir))
        assertEquals(1, drive.records.keys.filter { it.properties["event"] == SyncDeviceEventKind.DISCONNECTED.name }.map { it.name }.distinct().size)
        assertTrue(terminal.belongsTo(edited)); assertFalse(terminal.matches(edited))
    } }

}
