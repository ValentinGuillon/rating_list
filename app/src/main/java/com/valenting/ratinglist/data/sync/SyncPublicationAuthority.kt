package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.CloudReservedFiles
import com.valenting.ratinglist.data.cloud.CloudSlotOccupied
import com.valenting.ratinglist.data.cloud.readBounded
import com.valenting.ratinglist.data.cloud.sha256
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private val authorityId = Regex("[A-Za-z0-9_-]{1,256}")
private val authorityHash = Regex("[0-9a-f]{64}")
private const val AUTHORITY_MAX_FILES = 200_000
private const val AUTHORITY_MAX_BYTES = SyncCompactCheckpoint.MAX_BYTES
private const val AUTHORITY_MAX_SLOTS = 100_000L

internal class SyncAuthorityBlocked : IllegalStateException("Missing, competing or incompatible shared publication authority")
internal class SyncAuthorityChanged : IOException("Shared publication changed; retry the exchange")

/** A local high-water mark, independent of OAuth/link settings. Pending genesis
 * is an exact reserved-ID proposal, not authority to replace another root. */
internal data class SyncAuthorityWitness(val rootId: String, val rootHash: String, val sequence: Long,
    val nextSlotId: String, val previousHash: String, val pending: Boolean = false) {
    init {
        require(rootId.matches(authorityId) && nextSlotId.matches(authorityId) && rootId != nextSlotId &&
            rootHash.matches(authorityHash) && previousHash.matches(authorityHash) && sequence in 0..AUTHORITY_MAX_SLOTS)
        require(!pending || (sequence == 0L && previousHash == rootHash))
    }
}
internal interface SyncAuthorityMemory {
    fun witness(): SyncAuthorityWitness?
    fun remember(value: SyncAuthorityWitness)
}

/** A physical reference with its original logical name. Staging uses a
 * separate namespace; the old transport never sees an unaccepted object. */
internal data class SyncAuthorityFile(val physical: CloudFile, val logicalName: String) {
    init {
        require(physical.id.matches(authorityId) && physical.size > 0 && physical.name.length in 1..255 &&
            logicalName.length in 1..255 && physical.properties.size in 1..32 &&
            physical.properties.all { (k, v) -> k.length in 1..124 && v.length <= 124 } &&
            physical.checksum?.matches(authorityHash) != false && physical.properties["hash"]?.matches(authorityHash) == true &&
            (physical.checksum == null || physical.checksum == physical.properties["hash"]) &&
            (physical.createdAtMillis == null || physical.createdAtMillis > 0))
    }
    val logical get() = physical.copy(name = logicalName)
    val raw get() = physical.name == logicalName
}

private fun DataOutputStream.writeRefs(refs: Collection<SyncAuthorityFile>) {
    require(refs.size <= AUTHORITY_MAX_FILES && refs.map { it.physical.id }.distinct().size == refs.size)
    writeInt(refs.size)
    for (ref in refs.sortedBy { it.physical.id }) {
        val f = ref.physical
        writeUTF(f.id); writeUTF(f.name); writeUTF(ref.logicalName); writeLong(f.size)
        writeUTF(f.checksum.orEmpty()); writeLong(f.createdAtMillis ?: 0L)
        writeInt(f.properties.size)
        f.properties.toSortedMap().forEach { (k, v) -> writeUTF(k); writeUTF(v) }
    }
}
private fun DataInputStream.readRefs(): List<SyncAuthorityFile> {
    val count = readInt(); require(count in 0..AUTHORITY_MAX_FILES)
    return List(count) {
        val id = readUTF(); val name = readUTF(); val logical = readUTF(); val size = readLong()
        val checksum = readUTF().takeIf(String::isNotEmpty); val at = readLong().takeIf { it != 0L }
        val n = readInt(); require(n in 1..32)
        val p = linkedMapOf<String, String>()
        repeat(n) { require(p.put(readUTF(), readUTF()) == null) }
        SyncAuthorityFile(CloudFile(id, name, size, checksum, p, at), logical)
    }
}
private fun authorityBytes(block: DataOutputStream.() -> Unit): ByteArray {
    val buffer = ByteArrayOutputStream()
    val bounded = object : OutputStream() {
        override fun write(b: Int) { require(buffer.size() < AUTHORITY_MAX_BYTES); buffer.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            require(len >= 0 && len <= AUTHORITY_MAX_BYTES - buffer.size()); buffer.write(b, off, len)
        }
    }
    DataOutputStream(bounded).use(block)
    return buffer.toByteArray().also { require(it.isNotEmpty()) }
}
private fun <T> authorityDecode(bytes: ByteArray, block: DataInputStream.() -> T): T {
    require(bytes.size in 1..AUTHORITY_MAX_BYTES)
    return DataInputStream(ByteArrayInputStream(bytes)).use { input -> input.block().also { require(input.available() == 0) } }
}
private fun registryCatalogHash(namespace: String, refs: Collection<SyncAuthorityFile>): String =
    syncBytesHash(authorityBytes { writeUTF("RLS-REGISTRY-CATALOG-1"); writeRefs(refs.filter { it.logicalName.startsWith(deviceRegistryPrefix(namespace)) }) })
private fun targetKey(target: SyncRemoteTarget) = syncBytesHash(authorityBytes {
    writeUTF("RLS-AUTHORITY-TARGET-1"); writeUTF(target.accountId); writeUTF(target.namespace)
    writeUTF(target.scope.profileId); writeUTF(target.scope.epochId)
})

/** Genesis captures existing raw records without deleting or rewriting them.
 * Names are not unique on Drive: competing genesis objects block, rather than
 * electing an arbitrary winner. No destructive retirement is authorized here. */
internal data class SyncAuthorityRoot(val target: SyncRemoteTarget, val firstSlotId: String,
    val historyHash: String, val refs: List<SyncAuthorityFile>) {
    init {
        require(firstSlotId.matches(authorityId) && historyHash.matches(authorityHash) && refs.isNotEmpty() && refs.all { it.raw })
    }
    val registryHash by lazy { registryCatalogHash(target.namespace, refs) }
    fun encode(): ByteArray = authorityBytes {
        writeUTF("RLS-AUTHORITY-ROOT-1"); writeUTF(targetKey(target)); writeUTF(target.scope.profileId)
        writeUTF(target.scope.epochId); writeUTF(firstSlotId); writeUTF(historyHash); writeRefs(refs)
    }
    val id by lazy { syncBytesHash(encode()) }
    val cursor get() = SyncSlotCursor(target, firstSlotId, 0, id, historyHash, registryHash)
    companion object {
        fun decode(account: String, namespace: String, bytes: ByteArray): SyncAuthorityRoot = authorityDecode(bytes) {
            require(readUTF() == "RLS-AUTHORITY-ROOT-1"); val key = readUTF()
            val target = SyncRemoteTarget(account, namespace, SyncScope(readUTF(), readUTF()))
            require(key == targetKey(target))
            SyncAuthorityRoot(target, readUTF(), readUTF(), readRefs()).also { require(it.encode().contentEquals(bytes)) }
        }
    }
}

private data class SyncAuthorityDelta(val target: SyncRemoteTarget, val refs: List<SyncAuthorityFile>) {
    init { require(refs.isNotEmpty() && refs.none { it.raw }) }
    fun encode(): ByteArray = authorityBytes { writeUTF("RLS-AUTHORITY-DELTA-1"); writeUTF(targetKey(target)); writeRefs(refs) }
    companion object {
        fun decode(target: SyncRemoteTarget, bytes: ByteArray): SyncAuthorityDelta = authorityDecode(bytes) {
            require(readUTF() == "RLS-AUTHORITY-DELTA-1" && readUTF() == targetKey(target))
            SyncAuthorityDelta(target, readRefs()).also { require(it.encode().contentEquals(bytes)) }
        }
    }
}
/** Metadata-only retirement proof. The actual successor is a normal wire
 * root; the slot payload does not preserve a historical content snapshot. */
internal data class SyncAuthorityRetirement(val target: SyncRemoteTarget, val sourceManifestHash: String,
    val link: SyncEpochLink, val rootRef: SyncAuthorityFile, val observedAt: Long, val registryDigest: String,
    val retainedImageIds: Set<String>) {
    init {
        require(target.scope == link.source && sourceManifestHash.matches(authorityHash) && registryDigest.matches(authorityHash) && observedAt > 0)
        require(!rootRef.raw && rootRef.logicalName == target.copy(scope = link.successor).commitName(link.successorRootId))
        require(retainedImageIds.size <= AUTHORITY_MAX_FILES && retainedImageIds.all(authorityId::matches))
    }
    fun encode(): ByteArray = authorityBytes {
        writeUTF("RLS-AUTHORITY-COMPACT-1"); writeUTF(targetKey(target)); writeUTF(sourceManifestHash)
        writeInt(link.encode().size); write(link.encode()); writeRefs(listOf(rootRef))
        writeLong(observedAt); writeUTF(registryDigest); writeInt(retainedImageIds.size)
        retainedImageIds.sorted().forEach { writeUTF(it) }
    }
    companion object {
        fun decode(target: SyncRemoteTarget, bytes: ByteArray): SyncAuthorityRetirement = authorityDecode(bytes) {
            require(readUTF() == "RLS-AUTHORITY-COMPACT-1" && readUTF() == targetKey(target))
            val source = readUTF(); val n = readInt(); require(n in 1..SyncEpochLink.MAX_BYTES)
            val link = SyncEpochLink.decode(ByteArray(n).also(::readFully)); val root = readRefs().single()
            val now = readLong(); val registry = readUTF(); val count = readInt(); require(count in 0..AUTHORITY_MAX_FILES)
            val images = List(count) { readUTF() }.toSet(); require(images.size == count)
            SyncAuthorityRetirement(target, source, link, root, now, registry, images).also { require(it.encode().contentEquals(bytes)) }
        }
    }
}
internal data class SyncAcceptedRetirement(val proof: SyncAuthorityRetirement, val acknowledgedReplicas: Set<String>)

internal data class SyncAuthorityState(val rootFile: CloudFile, val root: SyncAuthorityRoot,
    val cursor: SyncSlotCursor, val refs: List<SyncAuthorityFile>, val records: List<SyncSlotRecord> = emptyList(),
    val retirements: List<SyncAcceptedRetirement> = emptyList(), val retired: List<SyncAuthorityFile> = emptyList(),
    // Covered payloads can disappear, but their reserved slot records cannot.
    val catalogSequence: Long = -1, val virtualRegistryIds: Set<String> = emptySet()) {
    fun witness() = SyncAuthorityWitness(rootFile.id, root.id, cursor.sequence, cursor.slotId, cursor.previousHash)
}
/** Metadata-only replay checkpoint. It stores no previous card values or image
 * bytes. Every earlier slot record stays immutable, including its payload hash.
 * Registry event bodies can be reconstructed exactly from canonical properties.
 * This is accepted by the same one-shot slot, never selected by a listing date. */
private data class SyncAuthorityCatalog(val cursor: SyncSlotCursor, val refs: List<SyncAuthorityFile>,
    val retired: List<SyncAuthorityFile>, val retirements: List<SyncAcceptedRetirement>) {
    fun encode(): ByteArray = authorityBytes {
        writeUTF("RLS-AUTHORITY-CATALOG-1"); writeUTF(targetKey(cursor.target)); writeUTF(cursor.slotId)
        writeLong(cursor.sequence); writeUTF(cursor.previousHash); writeUTF(cursor.historyHash); writeUTF(cursor.registryHash)
        writeRefs(refs); writeRefs(retired)
        require(retirements.size <= AUTHORITY_MAX_SLOTS)
        writeInt(retirements.size)
        for (entry in retirements) {
            writeUTF(entry.proof.target.scope.epochId)
            val bytes = entry.proof.encode(); writeInt(bytes.size); write(bytes)
            val ids = entry.acknowledgedReplicas.sorted(); require(ids.size in 1..SyncCompactCheckpoint.MAX_DEVICES)
            writeInt(ids.size); ids.forEach { writeUTF(it) }
        }
    }
    companion object {
        fun from(state: SyncAuthorityState) = SyncAuthorityCatalog(state.cursor,
            state.refs.sortedBy { it.physical.id }, state.retired.sortedBy { it.physical.id }, state.retirements)
        fun decode(cursor: SyncSlotCursor, bytes: ByteArray): SyncAuthorityCatalog = authorityDecode(bytes) {
            require(readUTF() == "RLS-AUTHORITY-CATALOG-1" && readUTF() == targetKey(cursor.target) && readUTF() == cursor.slotId &&
                readLong() == cursor.sequence && readUTF() == cursor.previousHash && readUTF() == cursor.historyHash && readUTF() == cursor.registryHash)
            val refs = readRefs(); val retired = readRefs(); val n = readInt(); require(n in 0..AUTHORITY_MAX_SLOTS)
            val entries = List(n) {
                val source = cursor.target.copy(scope = SyncScope(cursor.target.scope.profileId, readUTF()))
                val length = readInt(); require(length in 1..AUTHORITY_MAX_BYTES && length <= available())
                val proof = SyncAuthorityRetirement.decode(source, ByteArray(length).also(::readFully))
                val count = readInt(); require(count in 1..SyncCompactCheckpoint.MAX_DEVICES)
                val ids = List(count) { readUTF().also { id -> require(java.util.UUID.fromString(id).toString() == id) } }.toSet()
                require(ids.size == count)
                SyncAcceptedRetirement(proof, ids)
            }
            SyncAuthorityCatalog(cursor, refs, retired, entries).also { require(it.encode().contentEquals(bytes)) }
        }
    }
}

/** Process-only replay cache. Exact persistent high-water checks still apply. */
internal class SyncAuthorityCache {
    var state: SyncAuthorityState? = null
    // Evidence from a complete, verified receive, not merely a slot's claim
    // about the graph. Exact data references must still match a fresh inventory.
    var verifiedData: SyncVerifiedData? = null
    private val wire = LinkedHashMap<Pair<String, CloudFile>, ByteArray>(16, 0.75f, true)
    private var wireBytes = 0L

    /** The caller must have freshly verified the catalog/metadata. Never
     * cache originals, unverified checksums, or a staged write's readback. */
    suspend fun <T> readWire(account: String, file: CloudFile, source: CloudFiles, read: (InputStream) -> T): T {
        if (file.size !in 1..2L * 1024 * 1024 || file.checksum == null || file.checksum != file.properties["hash"])
            return source.read(file.id, read)
        val key = account to file
        val bytes = wire[key] ?: source.read(file.id) { it.readBounded(file.size) }.also {
            require(it.size.toLong() == file.size && syncBytesHash(it) == file.checksum)
            wire[key] = it; wireBytes += it.size
            while (wire.size > 256 || wireBytes > 8L * 1024 * 1024) {
                val oldest = wire.entries.iterator(); wireBytes -= oldest.next().value.size; oldest.remove()
            }
        }
        return bytes.inputStream().use(read)
    }
}
internal data class SyncVerifiedData(val target: SyncRemoteTarget, val historyHash: String, val refs: List<SyncAuthorityFile>)

/** Live publication authority for the existing sync transport. A normal data
 * exchange stages a complete validated batch and atomically accepts its
 * catalog delta. A registry event competes for the SAME next slot. A losing
 * batch is never passed to Room's durable read fence or the device registry.
 *
 * Existing raw names are captured at genesis; any later raw modification
 * blocks rather than disappearing from the accepted catalog. The current
 * version does not claim that genesis discovery is transactional. Accepted
 * compaction retires exact physical references, never unknown staged files. */
internal class SyncPublicationAuthority(private val rawData: CloudFiles, private val rawRegistry: CloudFiles,
    private val control: CloudReservedFiles, private val accountId: String, private val namespace: String,
    private val memory: SyncAuthorityMemory, private val cache: SyncAuthorityCache = SyncAuthorityCache(),
    private val inventoryTogether: (suspend () -> List<CloudFile>)? = null,
    private val authorizedAccountId: suspend () -> String) {
    private val prefix = syncSlotPrefix(namespace)
    private val roots = "${prefix}authority-"
    private val dataPrefix = "rating-list-sync-$namespace-"
    private val registryPrefix = deviceRegistryPrefix(namespace)
    private val slots = SyncPublicationSlot(control, accountId, namespace, authorizedAccountId)
    private var lastRegistry: SyncAuthorityState? = null
    private suspend fun checkAccount() { require(authorizedAccountId() == accountId) }
    private fun rootName(profileId: String) = "$roots$profileId.bin"
    private fun legacyStagedName(logical: String) = "${prefix}staged-$logical"
    private fun logicalDigest(logical: String) = syncBytesHash(logical.toByteArray(Charsets.UTF_8))
    private fun stagedName(cursor: SyncSlotCursor, logical: String) =
        syncPreparedName(namespace, "data", cursor.previousHash, logicalDigest(logical))
    private fun requireStageFor(cursor: SyncSlotCursor, ref: SyncAuthorityFile) {
        require(!ref.raw && (ref.physical.name == legacyStagedName(ref.logicalName) || ref.physical.name == stagedName(cursor, ref.logicalName)))
    }
    private fun validPhysicalName(ref: SyncAuthorityFile): Boolean = ref.raw || ref.physical.name == legacyStagedName(ref.logicalName) ||
        syncParsePreparedName(namespace, ref.physical.name)?.let { it.kind == "data" && it.digest == logicalDigest(ref.logicalName) } == true
    private fun rootProps(hash: String) = mapOf("syncAuthority" to "1", "hash" to hash)
    private fun isRegistry(ref: SyncAuthorityFile) = ref.logicalName.startsWith(registryPrefix)
    private fun requireScope(target: SyncRemoteTarget, refs: Collection<SyncAuthorityFile>) {
        require(refs.size <= AUTHORITY_MAX_FILES && refs.map { it.physical.id }.distinct().size == refs.size)
        require(manualSharedProfileId(namespace, refs.filterNot(::isRegistry).map { it.logicalName }) == target.scope.profileId)
        for (ref in refs) {
            require(ref.logicalName.startsWith(dataPrefix) || ref.logicalName.startsWith("$registryPrefix${target.scope.profileId}-"))
            require(validPhysicalName(ref))
        }
    }
    private suspend fun controlInventory(listed: List<CloudFile>? = null): List<CloudFile> {
        checkAccount()
        val all = listed ?: control.list()
        require(all.size <= AUTHORITY_MAX_FILES && all.map { it.id }.distinct().size == all.size)
        val entries = all.filter { it.name.startsWith(roots) }
        if (entries.size > 1 || (entries.isEmpty() && all.isNotEmpty())) throw SyncAuthorityBlocked()
        return all
    }
    private fun rootEntries(all: List<CloudFile>) = all.filter { it.name.startsWith(roots) }
    private suspend fun rootListing() = rootEntries(controlInventory())
    private suspend fun rawRefs(listed: List<CloudFile>? = null): List<SyncAuthorityFile> {
        checkAccount()
        val entries = listed ?: (rawData.list() + rawRegistry.list())
        require(entries.size <= AUTHORITY_MAX_FILES && entries.map { it.id }.distinct().size == entries.size)
        require(entries.all { it.name.startsWith(dataPrefix) || it.name.startsWith(registryPrefix) })
        checkAccount()
        return entries.map { SyncAuthorityFile(it, it.name) }.sortedBy { it.physical.id }
    }
    /** Optional checksum fields may become populated after upload. The
     * immutable identity, bytes, properties and known creation time may not
     * change. If a previously supplied checksum disappears, hash the bytes. */
    private fun sameObject(expected: CloudFile, actual: CloudFile): Boolean =
        expected.id == actual.id && expected.name == actual.name && expected.size == actual.size &&
            expected.properties == actual.properties && (expected.createdAtMillis == null || expected.createdAtMillis == actual.createdAtMillis) &&
            (actual.checksum == null || actual.checksum == expected.properties["hash"])
    private suspend fun verifyObject(expected: CloudFile, actual: CloudFile?, source: CloudFiles) {
        if (actual == null || !sameObject(expected, actual)) throw SyncAuthorityBlocked()
        if (expected.checksum != null && actual.checksum == null &&
            source.read(expected.id) { sha256(it, expected.size) } != expected.properties["hash"]) throw SyncAuthorityBlocked()
    }
    private suspend fun requireRawUnchanged(state: SyncAuthorityState, listed: List<CloudFile>? = null) {
        val actual = rawRefs(listed).associateBy { it.physical.id }
        if (!state.root.refs.map { it.physical.id }.toSet().containsAll(actual.keys)) throw SyncAuthorityBlocked()
        val retired = state.retired.map { it.physical.id }.toSet()
        for (ref in state.root.refs) {
            val file = actual[ref.physical.id]?.physical
            if (file != null || ref.physical.id !in retired && ref.physical.id !in state.virtualRegistryIds)
                verifyObject(ref.physical, file, if (isRegistry(ref)) rawRegistry else rawData)
        }
    }
    private suspend fun readRoot(file: CloudFile): SyncAuthorityRoot {
        val hash = file.properties["hash"] ?: throw SyncAuthorityBlocked()
        require(hash.matches(authorityHash) && file.properties == rootProps(hash) && file.size in 1..AUTHORITY_MAX_BYTES.toLong())
        val actual = control.findReserved(file.id) ?: throw SyncAuthorityBlocked()
        require(sameObject(file, actual) && (file.checksum == null || file.checksum == hash))
        val bytes = control.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == hash)
        val root = SyncAuthorityRoot.decode(accountId, namespace, bytes)
        require(file.name == rootName(root.target.scope.profileId) && root.id == hash)
        requireScope(root.target, root.refs)
        return root
    }

    /** Exact canonical receipt bytes are already represented by accepted
     * catalog metadata. A checkpoint may make that representation authoritative. */
    private fun registryReceipt(ref: SyncAuthorityFile): SyncDeviceReceipt {
        require(isRegistry(ref))
        val p = ref.physical.properties
        val event = SyncDeviceEvent(p.getValue("profile"), p.getValue("variant"), p.getValue("replica"),
            p.getValue("installation"), p.getValue("epoch"), p.getValue("commit"), p.getValue("state"),
            p.getValue("revision").toLong(), SyncDeviceEventKind.valueOf(p.getValue("event")), p.getValue("nonce"))
        require(event.namespace == namespace && ref.logicalName == syncDeviceEventName(event) &&
            p == syncDeviceEventProperties(event) && ref.physical.size == event.encode().size.toLong())
        return SyncDeviceReceipt(event, requireNotNull(ref.physical.createdAtMillis))
    }
    private fun retirementInventory(state: SyncAuthorityState, observedAt: Long): SyncDeviceInventory =
        syncRegistryInventory(state.cursor.target.scope.profileId, observedAt, state.refs.filter(::isRegistry).map(::registryReceipt))
    private fun compactState(state: SyncAuthorityState, record: SyncSlotRecord, proof: SyncAuthorityRetirement): SyncAuthorityState {
        val action = record.action as SyncSlotAction.Compact
        val target = state.cursor.target
        require(proof.target == target && proof.link == action.link && proof.sourceManifestHash == state.cursor.historyHash)
        val data = state.refs.filterNot(::isRegistry)
        val imagePrefix = "${target.prefix}image-"
        val images = data.filter { it.logicalName.startsWith(imagePrefix) }
        val commits = data - images.toSet()
        // Never retire an unrecognized archive/proposal or multi-epoch graph.
        require(commits.isNotEmpty() && commits.all { it.logicalName.startsWith(target.commitPrefix) && it.logicalName.endsWith(".bin") })
        val ids = commits.map { it.logicalName.removePrefix(target.commitPrefix).removeSuffix(".bin") }.toSet()
        require(ids.size > 1 && proof.link.predecessorId in ids &&
            syncBytesHash(SyncChainManifest.plain(target.scope, ids).encode().toByteArray(Charsets.US_ASCII)) == proof.sourceManifestHash)
        val inventory = retirementInventory(state, proof.observedAt)
        require(syncRetirementRegistryHash(target, inventory) == proof.registryDigest)
        val active = inventory.devices.values.filter { it.status == SyncDeviceStatus.ACTIVE }
        require(active.isNotEmpty() && active.all { it.acknowledgement?.event?.let { ack ->
            ack.epochId == target.scope.epochId && ack.commitId == proof.link.predecessorId
        } == true })
        val keptImages = images.filter { it.physical.id in proof.retainedImageIds }
        require(keptImages.size == proof.retainedImageIds.size && keptImages.map { it.logicalName }.distinct().size == keptImages.size)
        val newRef = proof.rootRef
        requireStageFor(state.cursor, newRef)
        require(newRef.physical.id !in (state.refs + state.retired).map { it.physical.id }.toSet() &&
            newRef.physical.properties["syncWire"] == SyncWireCommit.VERSION.toString())
        val refs = state.refs.filter(::isRegistry) + keptImages + newRef
        requireScope(record.next.target, refs)
        require(action.registryHash == registryCatalogHash(namespace, refs) && action.historyHash ==
            syncBytesHash(SyncChainManifest.plain(record.next.target.scope, setOf(proof.link.successorRootId)).encode().toByteArray(Charsets.US_ASCII)))
        val removed = data.filter { it.physical.id !in proof.retainedImageIds }
        return state.copy(cursor = record.next, refs = refs, records = state.records + record,
            retirements = state.retirements + SyncAcceptedRetirement(proof, active.map { it.replicaId }.toSet()),
            retired = state.retired + removed)
    }

    private fun catalogState(rootState: SyncAuthorityState, record: SyncSlotRecord,
        catalog: SyncAuthorityCatalog, records: List<SyncSlotRecord>): SyncAuthorityState {
        require(record.action is SyncSlotAction.Catalog && catalog.cursor == record.cursor && records.last() == record)
        val all = catalog.refs + catalog.retired
        val byId = all.associateBy { it.physical.id }
        require(byId.size == all.size && all.all(::validPhysicalName))
        require(all.filter { it.raw }.toSet() == rootState.root.refs.toSet() && catalog.retired.none(::isRegistry))
        requireScope(record.cursor.target, catalog.refs)
        require(registryCatalogHash(namespace, catalog.refs) == record.cursor.registryHash)
        require(records.none { it.action is SyncSlotAction.Retire })
        val priorCompacts = records.filter { it.action is SyncSlotAction.Compact }
        require(priorCompacts.size == catalog.retirements.size)
        for ((r, accepted) in priorCompacts.zip(catalog.retirements)) {
            val action = r.action as SyncSlotAction.Compact; val proof = accepted.proof
            val proofBytes = proof.encode()
            require(proof.target == r.cursor.target && proof.link == action.link && proof.sourceManifestHash == r.cursor.historyHash &&
                proofBytes.size == action.payload.size && syncBytesHash(proofBytes) == action.payload.hash &&
                byId[proof.rootRef.physical.id] == proof.rootRef && proof.retainedImageIds.all { it in byId })
            requireStageFor(r.cursor, proof.rootRef)
        }
        val registry = catalog.refs.filter(::isRegistry)
        registry.forEach { require(registryReceipt(it).event.profileId == record.cursor.target.scope.profileId) }
        // Prepared names in the catalog must be bound to already consumed
        // predecessors; root and old-format refs are covered by the accepted checkpoint.
        val spent = records.dropLast(1).map { it.cursor.previousHash }.toSet()
        require(all.all { ref -> syncParsePreparedName(namespace, ref.physical.name)?.let { it.predecessor in spent } ?: true })
        return rootState.copy(cursor = record.next, refs = catalog.refs, records = records,
            retirements = catalog.retirements, retired = catalog.retired, catalogSequence = record.cursor.sequence,
            virtualRegistryIds = registry.map { it.physical.id }.toSet())
    }

    /** Read the direct reserved-ID chain, not a time-ordered file listing.
     * Missing remembered evidence is never treated as an empty account. */
    suspend fun current(): SyncAuthorityState? {
        checkAccount()
        val witness = memory.witness()
        // A verified, exactly remembered root/cursor can start traversal
        // without downloading an initial listing. The complete fresh final
        // inventory still checks the root, raw objects, accepted catalog and
        // EVERY retained slot/payload, including missing/competing evidence.
        val warm = cache.state?.takeIf { witness != null && !witness.pending && it.witness() == witness &&
            it.root.target.accountId == accountId && it.root.target.namespace == namespace }
        val listed = warm?.let { listOf(it.rootFile) } ?: rootListing()
        if (listed.isEmpty()) {
            if (witness != null) {
                // Pending creation may be retried at this exact ID. A
                // successfully created but not yet listed root cannot be ignored.
                if (!witness.pending || control.findReserved(witness.rootId) != null) throw SyncAuthorityBlocked()
            }
            cache.state = null
            return null
        }
        val file = listed.single()
        if (witness != null && (file.id != witness.rootId || file.properties["hash"] != witness.rootHash)) throw SyncAuthorityBlocked()
        val root = cache.state?.takeIf { it.rootFile == file && it.root.target.accountId == accountId && it.root.target.namespace == namespace }?.root
            ?: readRoot(file)
        var state = cache.state?.takeIf { it.rootFile == file && it.root == root &&
            (witness == null || it.witness() == witness.copy(pending = false)) }
            ?: SyncAuthorityState(file, root, root.cursor, root.refs)
        // First verify immutable slot headers. A covered payload may already
        // be gone, so find the newest accepted checkpoint before materializing
        // any deltas. The local high-water witness is still checked at its
        // exact cursor, even when its payload is covered by the checkpoint.
        var cursor = state.cursor
        fun cursorWitness(c: SyncSlotCursor) = SyncAuthorityWitness(file.id, root.id, c.sequence, c.slotId, c.previousHash)
        var sawWitness = witness == null || cursorWitness(cursor) == witness.copy(pending = false)
        val seen = state.records.map { it.cursor.slotId }.toMutableSet()
        val suffix = mutableListOf<SyncSlotRecord>()
        while (true) {
            require(cursor.sequence <= AUTHORITY_MAX_SLOTS && seen.add(cursor.slotId))
            val record = slots.readRecord(cursor) ?: break
            suffix += record; cursor = record.next
            if (witness != null && cursorWitness(cursor) == witness.copy(pending = false)) sawWitness = true
        }
        if (!sawWitness || (witness != null && cursor.sequence < witness.sequence)) throw SyncAuthorityBlocked()
        val allRecords = state.records + suffix
        // Provider IDs are unique. Never permit a later accepted slot to
        // reuse a payload whose earlier checkpoint might authorize deletion.
        val controlIds = allRecords.flatMap { listOf(it.cursor.slotId, it.action.payload.fileId) } + listOf(file.id, cursor.slotId)
        val controlIdSet = controlIds.toSet()
        require(controlIdSet.size == controlIds.size)
        val checkpoint = suffix.indexOfLast { it.action is SyncSlotAction.Catalog }
        if (checkpoint >= 0) {
            val record = suffix[checkpoint]
            val catalog = SyncAuthorityCatalog.decode(record.cursor, slots.publicationBytes(record))
            state = catalogState(state, record, catalog, state.records + suffix.take(checkpoint + 1))
        }
        for (record in suffix.drop(checkpoint + 1)) {
            require(record.cursor == state.cursor)
            state = when (val action = record.action) {
                is SyncSlotAction.Publish -> {
                    val delta = SyncAuthorityDelta.decode(state.cursor.target, slots.publicationBytes(record))
                    val occupied = (state.refs + state.retired).map { it.physical.id }.toSet()
                    require(delta.refs.none { it.physical.id in occupied })
                    delta.refs.forEach { requireStageFor(record.cursor, it) }
                    val nextRefs = state.refs + delta.refs
                    requireScope(state.cursor.target, nextRefs)
                    val registryOnly = delta.refs.all(::isRegistry)
                    require(registryOnly || delta.refs.none(::isRegistry))
                    require((action.historyHash == state.cursor.historyHash) == registryOnly &&
                        action.registryHash == registryCatalogHash(namespace, nextRefs))
                    if (registryOnly) require(action.registryHash != state.cursor.registryHash)
                    else require(action.registryHash == state.cursor.registryHash)
                    state.copy(cursor = record.next, refs = nextRefs, records = state.records + record)
                }
                is SyncSlotAction.Compact -> compactState(state, record,
                    SyncAuthorityRetirement.decode(state.cursor.target, slots.publicationBytes(record)))
                is SyncSlotAction.Catalog, is SyncSlotAction.Retire -> throw SyncAuthorityBlocked()
            }
        }
        require(state.cursor == cursor && (state.refs + state.retired).none { it.physical.id in controlIdSet })
        val combined = inventoryTogether?.invoke()?.also { all ->
            require(all.size <= AUTHORITY_MAX_FILES && all.map { it.id }.distinct().size == all.size &&
                all.all { it.name.startsWith(dataPrefix) || it.name.startsWith(registryPrefix) || it.name.startsWith(prefix) })
        }
        requireRawUnchanged(state, combined?.filter { it.name.startsWith(dataPrefix) || it.name.startsWith(registryPrefix) })
        val inventory = controlInventory(combined?.filter { it.name.startsWith(prefix) })
        val rootNow = rootEntries(inventory).singleOrNull() ?: throw SyncAuthorityBlocked()
        if (warm == null && rootNow != file) throw SyncAuthorityChanged()
        verifyObject(file, rootNow, control)
        val physical = inventory.associateBy { it.id }
        val knownSlots = state.records.map { it.cursor.slotId }.toSet()
        // A later slot may appear between traversal and listing. Retry; never
        // accept a truncated prefix when the provider exposes later records.
        if (inventory.any { it.properties["syncSlotRecord"] == "1" && it.id !in knownSlots }) throw SyncAuthorityChanged()
        // A catalog entry is not itself proof that its immutable object still
        // exists. Check provider metadata, including original checksum/time.
        for (ref in state.refs.filterNot { it.raw || it.physical.id in state.virtualRegistryIds }) {
            val actual = physical[ref.physical.id]?.takeIf { sameObject(ref.physical, it) }
                ?: control.findReserved(ref.physical.id)
            verifyObject(ref.physical, actual, control)
        }
        // A process cache cannot hide the loss of a record or payload needed
        // to reconstruct the accepted state after a restart.
        for (record in state.records) slots.requireRetained(record, physical, record.cursor.sequence >= state.catalogSequence)
        // A newly reconstructed checkpoint must still describe the actual
        // current domain graph and required originals, not just its catalog.
        if (checkpoint >= 0) verifyCurrentData(state)
        checkAccount()
        memory.remember(state.witness()); cache.state = state
        return state
    }

    /** Bootstrap only from an existing, fully verified raw graph. Persist
     * the reserved genesis ID before the first create, and retry that exact
     * proposal after an unknown response. No registry-only phantom profile. */
    suspend fun ensure(profileId: String, scratch: File, validateRegistry: suspend () -> Unit) {
        current()?.let { if (it.root.target.scope.profileId != profileId) throw SyncAuthorityBlocked(); return }
        val target = SyncRemoteTarget(accountId, namespace, manualSyncOrigin(profileId))
        val before = rawRefs(); requireScope(target, before)
        val rawView = captured(before.filterNot(::isRegistry))
        val observed = SyncRemoteChain.open(target, namespace, rawView, authorizedAccountId = authorizedAccountId).observe()
        if (observed.chain.activeScope != target.scope) throw SyncAuthorityBlocked()
        validateRegistry()
        if (rawRefs() != before) throw SyncAuthorityChanged()
        current()?.let { if (it.root.target.scope.profileId != profileId) throw SyncAuthorityBlocked(); return }
        val previous = memory.witness()
        val rootId = previous?.rootId ?: control.reserveId()
        val root = SyncAuthorityRoot(target, previous?.nextSlotId ?: control.reserveId(), syncManifestHash(observed.chain), before)
        val pending = SyncAuthorityWitness(rootId, root.id, 0, root.firstSlotId, root.id, true)
        if (previous != null && previous != pending) throw SyncAuthorityBlocked()
        memory.remember(pending)
        val temp = File.createTempFile("sync-authority-", ".bin", scratch)
        try {
            temp.writeBytes(root.encode())
            checkAccount()
            if (rawRefs() != before || rootListing().isNotEmpty()) throw SyncAuthorityChanged()
            val saved = try { control.createReserved(rootId, rootName(profileId), temp, rootProps(root.id)) }
                catch (_: CloudSlotOccupied) { control.findReserved(rootId) ?: throw SyncSlotUnconfirmed() }
            require(saved.id == rootId && readRoot(saved) == root)
            val confirmed = current() ?: throw SyncSlotUnconfirmed()
            require(confirmed.rootFile.id == rootId)
        } finally { temp.delete() }
    }

    private fun captured(refs: List<SyncAuthorityFile>): CloudFiles = object : CloudFiles {
        override suspend fun list() = refs.map { it.logical }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T = readRef(refs.single { it.physical.id == id }, read)
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile = error("Read-only authority catalog")
        override suspend fun delete(id: String): Unit = error("Authority never deletes")
    }
    private suspend fun <T> readRef(ref: SyncAuthorityFile, read: (InputStream) -> T, virtual: Set<String> = emptySet()): T {
        checkAccount()
        if (ref.physical.id in virtual) return registryReceipt(ref).event.encode().inputStream().use(read)
        val source = if (!ref.raw) control else if (isRegistry(ref)) rawRegistry else rawData
        return if (!isRegistry(ref) && ref.logicalName.contains("-commit-") && ref.logicalName.endsWith(".bin"))
            cache.readWire("$namespace:$accountId", ref.physical, source, read)
        else source.read(ref.physical.id, read)
    }
    private suspend fun stage(cursor: SyncSlotCursor, name: String, file: File, properties: Map<String, String>): SyncAuthorityFile {
        checkAccount()
        require(file.isFile && file.length() > 0 && properties["hash"] == sha256(file))
        val physical = control.create(stagedName(cursor, name), file, properties)
        require(physical.name == stagedName(cursor, name) && physical.size == file.length() && physical.properties == properties)
        val actual = control.findReserved(physical.id) ?: throw SyncSlotUnconfirmed()
        require(sameObject(physical, actual))
        val ref = SyncAuthorityFile(actual, name)
        require(control.read(actual.id) { sha256(it, actual.size) } == properties["hash"])
        checkAccount()
        return ref
    }
    private suspend fun accept(base: SyncAuthorityState, added: List<SyncAuthorityFile>, history: String, scratch: File) {
        if (added.isEmpty()) { require(history == base.cursor.historyHash); return }
        val refs = base.refs + added
        requireScope(base.cursor.target, refs)
        added.forEach { requireStageFor(base.cursor, it) }
        require(added.none { ref -> base.retired.any { it.physical.id == ref.physical.id } })
        val registry = registryCatalogHash(namespace, refs)
        val delta = SyncAuthorityDelta(base.cursor.target, added)
        requireRawUnchanged(base)
        val payload = slots.stage(base.cursor.target, delta.encode(), scratch, base.cursor)
        val action = SyncSlotAction.Publish(payload, history, registry)
        if (slots.claimPublication(base.cursor, base.cursor.target, action, scratch) is SyncSlotOutcome.Competing) throw SyncAuthorityChanged()
        // A verified slot is not yet a Room receipt. Re-observe the accepted
        // catalog and require that its logical evidence survives readback.
        val verified = current() ?: throw SyncAuthorityBlocked()
        require(verified.refs.containsAll(added))
    }

    /** Existing publishActive runs unmodified against a private staged view;
     * no durable Room read fence observes that view until the slot wins. */
    suspend fun publishData(scratch: File, operation: suspend (CloudFiles, String) -> SyncChainObservation) {
        val base = current() ?: throw SyncAuthorityBlocked()
        val added = mutableListOf<SyncAuthorityFile>()
        val initial = base.refs.filterNot(::isRegistry)
        val staged = object : CloudFiles {
            override suspend fun list() = (initial + added).map { it.logical }
            override suspend fun <T> read(id: String, read: (InputStream) -> T): T = readRef((initial + added).single { it.physical.id == id }, read)
            override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
                require(name.startsWith(dataPrefix))
                return stage(base.cursor, name, file, properties).also { added += it }.logical
            }
            override suspend fun delete(id: String): Unit = error("Staged publication never deletes")
        }
        val observed = operation(staged, base.cursor.historyHash)
        require(observed.target == base.cursor.target)
        accept(base, added.toList(), syncManifestHash(observed.chain), scratch)
    }
    suspend fun requireAccepted(observed: SyncChainObservation) {
        val state = current() ?: return
        if (observed.target != state.cursor.target || syncManifestHash(observed.chain) != state.cursor.historyHash) throw SyncAuthorityChanged()
        cache.verifiedData = SyncVerifiedData(state.cursor.target, state.cursor.historyHash, state.refs.filterNot(::isRegistry))
    }

    /** Only an already verified graph with exactly unchanged data references
     * can use the inexpensive no-op exchange. Unknown checksums still take
     * the full verification path. Registry receipts are canonical bytes. */
    fun unchangedRegistry(state: SyncAuthorityState): List<SyncDeviceReceipt>? {
        val data = state.refs.filterNot(::isRegistry)
        if (cache.verifiedData != SyncVerifiedData(state.cursor.target, state.cursor.historyHash, data)) return null
        if (state.refs.any { it.physical.id !in state.virtualRegistryIds &&
                (it.physical.checksum == null || it.physical.checksum != it.physical.properties["hash"]) }) return null
        return state.refs.filter(::isRegistry).map(::registryReceipt)
    }

    /** The verified source and exact registry cursor must still match. Stage
     * the successor root first; the one-shot slot is the only commit point. */
    suspend fun compact(expected: SyncSlotCursor, candidate: SyncRetirementPreparation, scratch: File) {
        val base = current() ?: throw SyncAuthorityBlocked()
        if (base.cursor != expected) throw SyncAuthorityChanged()
        val cp = candidate.checkpoint
        require(cp.target == base.cursor.target && cp.sourceManifestHash == base.cursor.historyHash)
        val observed = SyncRemoteChain.open(base.cursor.target, namespace, captured(base.refs.filterNot(::isRegistry)),
            authorizedAccountId = authorizedAccountId).observe()
        require(syncManifestHash(observed.chain) == base.cursor.historyHash && observed.chain.ledgers.isEmpty())
        val inventory = retirementInventory(base, candidate.observedAt)
        val checked = SyncCompactCheckpoint.prepare(cp.target, observed.chain, inventory) ?: throw SyncAuthorityChanged()
        require(checked.checkpoint.id == cp.id && checked.coveredCommitIds == candidate.coveredCommitIds &&
            checked.historicalOnlyImages == candidate.historicalOnlyImages)
        // The kept originals are independently verifiable. Future publications
        // must stage a fresh physical copy of any retired hash they need again.
        val kept = cp.currentImages.sorted().map { hash ->
            val ref = base.refs.filter { it.logicalName == cp.target.imageName(hash) }.minByOrNull { it.physical.id }
                ?: throw SyncAuthorityBlocked()
            require(ref.physical.properties["hash"] == hash)
            if (ref.physical.checksum == null) require(readRef(ref, { sha256(it, ref.physical.size) }) == hash)
            ref
        }
        val temp = File.createTempFile("sync-compact-root-", ".bin", scratch)
        try {
            temp.writeBytes(SyncWireCommit.encode(cp.root, emptyMap()))
            val rootRef = stage(base.cursor, cp.target.copy(scope = cp.root.scope).commitName(cp.root.id), temp,
                mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to sha256(temp)))
            val proof = SyncAuthorityRetirement(cp.target, cp.sourceManifestHash, cp.link, rootRef,
                candidate.observedAt, cp.registryHash, kept.map { it.physical.id }.toSet())
            val payload = slots.stage(base.cursor.target, proof.encode(), scratch, base.cursor)
            val action = SyncSlotAction.Compact(payload, cp.successorManifestHash, base.cursor.registryHash, cp.link)
            // Validate the exact proposed catalog before contending for the slot.
            compactState(base, SyncSlotRecord(base.cursor, "validation-next", action), proof)
            requireRawUnchanged(base)
            if (slots.claimCompaction(base.cursor, action, scratch) is SyncSlotOutcome.Competing) throw SyncAuthorityChanged()
            val verified = current() ?: throw SyncAuthorityBlocked()
            require(verified.retirements.any { it.proof == proof })
        } finally { temp.delete() }
    }

    /** Delete only exact IDs excluded by a verified accepted generation. No
     * listing-based orphan guessing. A reader/writer of an old catalog cannot
     * win a retired slot; a new publication cannot reuse a retired physical ID. */
    private suspend fun verifyCurrentData(state: SyncAuthorityState) {
        val observed = SyncRemoteChain.open(state.cursor.target, namespace, captured(state.refs.filterNot(::isRegistry)),
            authorizedAccountId = authorizedAccountId).observe()
        require(syncManifestHash(observed.chain) == state.cursor.historyHash)
        for (hash in observed.chain.requiredImageHashes) {
            val ref = state.refs.firstOrNull { it.logicalName == state.cursor.target.imageName(hash) } ?: throw SyncAuthorityBlocked()
            require(ref.physical.properties["hash"] == hash)
            if (ref.physical.checksum == null) require(readRef(ref, { sha256(it, ref.physical.size) }) == hash)
        }
    }
    suspend fun pruneRetired(): Int {
        val state = current() ?: return 0
        if (state.retired.isEmpty()) return 0
        verifyCurrentData(state)
        // Abort this attempt if the authoritative catalog changed during verification.
        if (current()?.cursor != state.cursor) throw SyncAuthorityChanged()
        val raw = rawData.list().associateBy { it.id }; val staged = control.list().associateBy { it.id }
        var removed = 0
        for (ref in state.retired) {
            val source = if (ref.raw) rawData else control
            val actual = (if (ref.raw) raw else staged)[ref.physical.id] ?: continue
            checkAccount(); verifyObject(ref.physical, actual, source)
            source.delete(ref.physical.id); removed++
        }
        current() ?: throw SyncAuthorityBlocked()
        return removed
    }

    /** A catalog checkpoint keeps the exact logical catalog and all registry
     * witnesses, but no longer needs a separate file for each historical
     * payload/receipt. Spent slots remain permanent fences. Do not select a
     * checkpoint by timestamp or remove its predecessor slots. */
    suspend fun checkpointCatalog(scratch: File, minimumSlots: Int = 64): Boolean {
        require(minimumSlots >= 1)
        val base = current() ?: return false
        if (base.cursor.sequence - (base.catalogSequence + 1) < minimumSlots) return false
        // Verify the exact shared graph and required originals before replacing
        // any replay evidence. This checkpoint does not change content.
        verifyCurrentData(base)
        for (ref in base.refs.filter(::isRegistry)) {
            val bytes = registryReceipt(ref).event.encode()
            if (ref.physical.id !in base.virtualRegistryIds)
                require(readRef(ref, { it.readBounded(ref.physical.size) }).contentEquals(bytes))
        }
        val catalog = SyncAuthorityCatalog.from(base)
        val bytes = catalog.encode()
        require(SyncAuthorityCatalog.decode(base.cursor, bytes) == catalog)
        val payload = slots.stage(base.cursor.target, bytes, scratch, base.cursor)
        val action = SyncSlotAction.Catalog(payload, base.cursor.historyHash, base.cursor.registryHash)
        val proposed = SyncSlotRecord(base.cursor, "validation-next", action)
        catalogState(base, proposed, catalog, base.records + proposed)
        requireRawUnchanged(base)
        if (slots.claimCatalog(base.cursor, action, scratch) is SyncSlotOutcome.Competing) throw SyncAuthorityChanged()
        val verified = current() ?: throw SyncAuthorityBlocked()
        require(verified.catalogSequence >= base.cursor.sequence)
        return true
    }

    /** Exact covered payloads, canonical registry-body copies and abandoned
     * preparations from already spent slots. Neither a young nor an ancient
     * upload for the still-open slot is safe to remove. Unknown legacy
     * unbound uploads are not included. */
    suspend fun pruneControl(): Int {
        val state = current() ?: return 0
        val spent = state.records.map { it.cursor.previousHash }.toSet()
        val protected = ((state.refs + state.retired).map { it.physical.id } + state.rootFile.id +
            state.records.flatMap { listOf(it.cursor.slotId, it.action.payload.fileId) } + state.cursor.slotId).toSet()
        val inventory = controlInventory()
        val physical = inventory.associateBy { it.id }
        val raw = rawRegistry.list().associateBy { it.id }
        if (current()?.cursor != state.cursor) throw SyncAuthorityChanged()
        var removed = 0
        for (record in state.records.filter { it.cursor.sequence < state.catalogSequence }) {
            if (record.action.payload.fileId in physical && slots.deleteCoveredPayload(record)) removed++
        }
        for (ref in state.refs.filter { it.physical.id in state.virtualRegistryIds }) {
            // Its bytes and original server time survive in the checkpoint.
            registryReceipt(ref)
            val source = if (ref.raw) rawRegistry else control
            val actual = if (ref.raw) raw[ref.physical.id] else if (ref.physical.id in physical) control.findReserved(ref.physical.id) else null
            if (actual == null) continue
            checkAccount(); verifyObject(ref.physical, actual, source)
            source.delete(ref.physical.id); removed++
        }
        for (candidate in inventory) {
            if (candidate.id in protected) continue
            val prepared = syncParsePreparedName(namespace, candidate.name) ?: continue
            if (prepared.predecessor !in spent || candidate.size <= 0 || !candidate.id.matches(authorityId)) continue
            val hash = candidate.properties["hash"] ?: continue
            if (!hash.matches(authorityHash) || candidate.checksum?.let { it != hash } == true) continue
            if (prepared.kind == "payload" && (prepared.digest != hash || candidate.properties != mapOf("syncSlotPayload" to "1", "hash" to hash))) continue
            if (prepared.kind == "data" && candidate.properties["syncWire"] != SyncWireCommit.VERSION.toString() &&
                candidate.properties["deviceRegistry"] != "1") continue
            val actual = control.findReserved(candidate.id) ?: continue
            if (!sameObject(candidate, actual)) throw SyncAuthorityChanged()
            checkAccount(); control.delete(candidate.id); removed++
        }
        current() ?: throw SyncAuthorityBlocked()
        return removed
    }

    /** Logical aliases are visible only for accepted objects. Raw data writes
     * are allowed solely during the initial legacy-compatible root upload;
     * any observed authority disables that path. Registry writes always need
     * a verified authority and its exact observed cursor. */
    private fun view(registry: Boolean, expectedScope: SyncScope? = null): CloudFiles = object : CloudFiles {
        private val raw = if (registry) rawRegistry else rawData
        private var refs: List<SyncAuthorityFile>? = null
        private var virtual: Set<String> = emptySet()
        override suspend fun list(): List<CloudFile> {
            val state = current()
            if (expectedScope != null && state != null && state.cursor.target.scope != expectedScope) throw SyncAuthorityChanged()
            if (registry) lastRegistry = state
            refs = state?.refs?.filter { isRegistry(it) == registry }
            virtual = state?.virtualRegistryIds.orEmpty()
            return refs?.map { it.logical } ?: raw.list()
        }
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            val known = refs ?: return raw.read(id, read)
            return readRef(known.single { it.physical.id == id }, read, virtual)
        }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            if (!registry) {
                if (current() != null || memory.witness() != null) throw SyncAuthorityBlocked()
                return raw.create(name, file, properties)
            }
            val base = lastRegistry ?: throw SyncAuthorityBlocked()
            require(name.startsWith("$registryPrefix${base.root.target.scope.profileId}-"))
            require(file.length() in 1..1024)
            val event = SyncDeviceEvent.decode(file.readBytes())
            require(event.profileId == base.root.target.scope.profileId && event.namespace == namespace &&
                name == syncDeviceEventName(event) && properties == syncDeviceEventProperties(event))
            val ref = stage(base.cursor, name, file, properties)
            accept(base, listOf(ref), base.cursor.historyHash, requireNotNull(file.parentFile))
            // Registry append reads the successful response before its next
            // listing. Make precisely that accepted object readable here.
            refs = requireNotNull(refs) + ref
            return ref.logical
        }
        override suspend fun delete(id: String): Unit = error("Authority catalog deletion requires generation retirement")
    }
    fun dataFilesFor(scope: SyncScope): CloudFiles = view(false, scope)
    val dataFiles: CloudFiles = view(false)
    val registryFiles: CloudFiles = view(true)
}
