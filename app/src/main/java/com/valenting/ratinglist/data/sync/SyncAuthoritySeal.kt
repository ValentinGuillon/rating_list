package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudReservedFiles
import com.valenting.ratinglist.data.cloud.CloudSlotOccupied
import com.valenting.ratinglist.data.cloud.readBounded
import com.valenting.ratinglist.data.cloud.sha256
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Base64

// A safety bound on ONE unsealed segment, not a lifetime publication limit.
internal const val SYNC_AUTHORITY_SEGMENT_LIMIT = 100_000
private val sealIdPattern = Regex("[A-Za-z0-9_-]{1,256}")
private val sealDigestPattern = Regex("[0-9a-f]{64}")
private const val SEAL_MAX_BYTES = 16 * 1024
private const val INLINE_CHUNK = 108
private const val INLINE_MAX_CHUNKS = 28

private fun sealKey(id: String) = syncBytesHash(id.toByteArray(Charsets.US_ASCII))
private fun String.digestBytes(): ByteArray {
    require(matches(sealDigestPattern))
    return ByteArray(32) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
private fun ByteArray.digestHex(): String = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

/** A permanent, compact exact-cursor witness. A later client may prove an
 * earlier durable high-water mark without replaying a deleted slot object. */
internal data class SyncSealedCursor(val slotHash: String, val previousHash: String) {
    init { require(slotHash.matches(sealDigestPattern) && previousHash.matches(sealDigestPattern)) }
    fun matches(slotId: String, previous: String) = slotHash == sealKey(slotId) && previousHash == previous
    companion object {
        fun from(cursor: SyncSlotCursor) = SyncSealedCursor(sealKey(cursor.slotId), cursor.previousHash)
    }
}

/** The independent, never-reclaimed directory anchor. A seal can only occupy
 * the exact reserved ID chosen by the first publication or the previous seal.
 * It advances the recovery starting point to an ALREADY accepted catalog, not
 * the active publication cursor. No stale writer may choose a new directory. */
internal data class SyncAuthoritySeal(
    val sealId: String,
    val previousSealHash: String,
    val startSequence: Long,
    val start: SyncSealedCursor,
    val checkpoint: SyncSlotRecord,
    val latestCompact: SyncSlotRecord?,
    // An independent exact copy: a newer ordinary catalog can retire the
    // original action payload while this seal is being prepared.
    val catalog: SyncSlotPayload,
    val proof: SyncSlotPayload,
    val nextSealId: String
) {
    val end by lazy { checkpoint.next }
    val count get() = (end.sequence - startSequence).toInt()
    init {
        require(sealId.matches(sealIdPattern) && nextSealId.matches(sealIdPattern) && previousSealHash.matches(sealDigestPattern))
        require(startSequence >= 1 && checkpoint.cursor.sequence >= startSequence &&
            end.sequence - startSequence in 1..SYNC_AUTHORITY_SEGMENT_LIMIT.toLong())
        require(checkpoint.action is SyncSlotAction.Catalog && checkpoint.firstSealId == null)
        require(proof.size == count * 64 && catalog.hash == checkpoint.action.payload.hash &&
            catalog.size == checkpoint.action.payload.size)
        require(setOf(sealId, nextSealId, proof.fileId, catalog.fileId, checkpoint.cursor.slotId, end.slotId,
            checkpoint.action.payload.fileId).size == 7)
        latestCompact?.let {
            require(it.action is SyncSlotAction.Compact && it.cursor.sequence < checkpoint.cursor.sequence &&
                it.next.target == checkpoint.cursor.target)
        }
    }
    fun encode(): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { out ->
            out.writeUTF("RLS-AUTHORITY-SEAL-1")
            out.writeUTF(sealId); out.writeUTF(previousSealHash); out.writeLong(startSequence)
            out.writeUTF(start.slotHash); out.writeUTF(start.previousHash)
            fun record(value: SyncSlotRecord?) {
                val bytes = value?.encode() ?: ByteArray(0)
                out.writeInt(bytes.size); out.write(bytes)
            }
            record(checkpoint); record(latestCompact)
            fun payload(value: SyncSlotPayload) { out.writeUTF(value.fileId); out.writeUTF(value.hash); out.writeInt(value.size) }
            payload(catalog); payload(proof); out.writeUTF(nextSealId)
        }
        return buffer.toByteArray().also { require(it.size in 1..SEAL_MAX_BYTES) }
    }
    val hash by lazy { syncBytesHash(encode()) }

    /** Canonical small headers can be checked directly against Drive's
     * output-only SHA-256 using one paginated listing, not two GETs per seal.
     * Large provider IDs or missing checksums use the verified media fallback.
     * 30 private properties; key+value UTF-8 bytes <=124. */
    fun properties(): Map<String, String> {
        val bytes = encode()
        val base = mapOf("syncAuthoritySeal" to "1", "hash" to syncBytesHash(bytes))
        val chunks = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).chunked(INLINE_CHUNK)
        return if (chunks.size <= INLINE_MAX_CHUNKS) base + chunks.mapIndexed { i, part -> "s$i" to part }.toMap() else base
    }
    companion object {
        fun decode(account: String, namespace: String, bytes: ByteArray): SyncAuthoritySeal {
            require(bytes.size in 1..SEAL_MAX_BYTES)
            return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                require(input.readUTF() == "RLS-AUTHORITY-SEAL-1")
                val id = input.readUTF(); val previous = input.readUTF(); val seq = input.readLong()
                val start = SyncSealedCursor(input.readUTF(), input.readUTF())
                fun record(): SyncSlotRecord? {
                    val size = input.readInt(); require(size in 0..SyncSlotRecord.MAX_BYTES && size <= input.available())
                    return if (size == 0) null else SyncSlotRecord.decode(account, namespace, ByteArray(size).also(input::readFully))
                }
                val checkpoint = requireNotNull(record()); val compact = record()
                fun payload() = SyncSlotPayload(input.readUTF(), input.readUTF(), input.readInt())
                SyncAuthoritySeal(id, previous, seq, start, checkpoint, compact, payload(), payload(), input.readUTF()).also {
                    require(input.available() == 0 && it.encode().contentEquals(bytes))
                }
            }
        }
    }
}

internal data class SyncAuthoritySealRef(val file: CloudFile, val seal: SyncAuthoritySeal)

internal class SyncAuthoritySealProof(val entries: List<SyncSealedCursor>) {
    fun encode(): ByteArray {
        require(entries.size in 1..SYNC_AUTHORITY_SEGMENT_LIMIT)
        val bytes = ByteArray(entries.size * 64)
        entries.forEachIndexed { index, entry ->
            entry.slotHash.digestBytes().copyInto(bytes, index * 64)
            entry.previousHash.digestBytes().copyInto(bytes, index * 64 + 32)
        }
        return bytes
    }
    val slotHashes by lazy { entries.map { it.slotHash }.toSet() }
    val spent by lazy { entries.map { it.previousHash }.toSet() }
    fun containsSlot(id: String) = sealKey(id) in slotHashes
    fun covers(seal: SyncAuthoritySeal, witness: SyncAuthorityWitness): Boolean =
        witness.sequence in seal.startSequence until seal.end.sequence &&
            entries[(witness.sequence - seal.startSequence).toInt()].matches(witness.nextSlotId, witness.previousHash)
    fun validate(seal: SyncAuthoritySeal) {
        require(entries.size == seal.count && slotHashes.size == entries.size && spent.size == entries.size &&
            entries.first() == seal.start && entries.last() == SyncSealedCursor.from(seal.checkpoint.cursor) &&
            !containsSlot(seal.end.slotId))
    }
    companion object {
        fun decode(seal: SyncAuthoritySeal, bytes: ByteArray): SyncAuthoritySealProof {
            require(bytes.size == seal.proof.size && syncBytesHash(bytes) == seal.proof.hash)
            return SyncAuthoritySealProof(List(seal.count) { i ->
                SyncSealedCursor(bytes.copyOfRange(i * 64, i * 64 + 32).digestHex(),
                    bytes.copyOfRange(i * 64 + 32, i * 64 + 64).digestHex())
            }).also { it.validate(seal) }
        }
    }
}

/** Independent reserved-ID directory; never delete a seal or its proof.
 * Ordinary slot IDs can be reclaimed AFTER an accepted seal. Even if Drive
 * permits their recreation, they are outside the canonical traversal. */
internal class SyncAuthoritySealTransport(private val files: CloudReservedFiles, private val account: String,
    private val namespace: String, private val authorizedAccountId: suspend () -> String) {
    private val prefix = syncSlotPrefix(namespace)
    private suspend fun checkAccount() { require(authorizedAccountId() == account) }
    private fun name(id: String) = "${prefix}seal-${sealKey(id)}.bin"
    private fun objectName(id: String, kind: String, hash: String) = "${prefix}seal-$kind-${sealKey(id)}-$hash.bin"
    private fun objectProperties(id: String, kind: String, hash: String) =
        mapOf("syncAuthoritySealObject" to kind, "seal" to sealKey(id), "hash" to hash)
    private fun requireObjectMetadata(sealId: String, kind: String, ref: SyncSlotPayload, file: CloudFile) {
        require(file.id == ref.fileId && file.name == objectName(sealId, kind, ref.hash) &&
            file.size == ref.size.toLong() && file.properties == objectProperties(sealId, kind, ref.hash) &&
            (file.checksum == null || file.checksum == ref.hash))
    }
    private fun requireSealMetadata(seal: SyncAuthoritySeal, file: CloudFile) {
        val bytes = seal.encode()
        val hash = syncBytesHash(bytes)
        require(file.id == seal.sealId && file.name == name(seal.sealId) && file.size == bytes.size.toLong() &&
            file.properties == seal.properties() && (file.checksum == null || file.checksum == hash))
    }
    suspend fun find(id: String) = files.findReserved(id)
    suspend fun read(id: String, listed: CloudFile? = null): SyncAuthoritySealRef? {
        checkAccount()
        val file = listed ?: files.findReserved(id) ?: return null
        require(file.id == id && file.name == name(id) && file.size in 1..SEAL_MAX_BYTES.toLong())
        val hash = file.properties.getValue("hash")
        require(hash.matches(sealDigestPattern) && file.properties["syncAuthoritySeal"] == "1" &&
            (file.checksum == null || file.checksum == hash))
        val chunks = file.properties.size - 2
        val bytes = if (file.checksum == hash && chunks in 1..INLINE_MAX_CHUNKS)
            Base64.getUrlDecoder().decode((0 until chunks).joinToString("") { file.properties.getValue("s$it") })
        else files.read(id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == hash)
        val seal = SyncAuthoritySeal.decode(account, namespace, bytes)
        requireSealMetadata(seal, file)
        checkAccount()
        return SyncAuthoritySealRef(file, seal)
    }
    suspend fun requireRetained(ref: SyncAuthoritySealRef, inventory: Map<String, CloudFile>) {
        checkAccount()
        val seal = ref.seal
        val file = inventory[seal.sealId] ?: files.findReserved(seal.sealId) ?: throw SyncAuthorityBlocked()
        requireSealMetadata(seal, file)
        if (file.checksum == null) require(files.read(file.id) { sha256(it, file.size) } == seal.hash)
        val proof = inventory[seal.proof.fileId] ?: files.findReserved(seal.proof.fileId) ?: throw SyncAuthorityBlocked()
        requireObjectMetadata(seal.sealId, "proof", seal.proof, proof)
        if (proof.checksum == null) require(files.read(proof.id) { sha256(it, proof.size) } == seal.proof.hash)
    }
    suspend fun requireCatalog(ref: SyncAuthoritySealRef, inventory: Map<String, CloudFile>) {
        checkAccount()
        val seal = ref.seal; val payload = seal.catalog
        val file = inventory[payload.fileId] ?: files.findReserved(payload.fileId) ?: throw SyncAuthorityBlocked()
        requireObjectMetadata(seal.sealId, "catalog", payload, file)
        if (file.checksum == null) require(files.read(file.id) { sha256(it, file.size) } == payload.hash)
    }
    private suspend fun bytes(seal: SyncAuthoritySeal, kind: String, payload: SyncSlotPayload): ByteArray {
        checkAccount()
        val file = files.findReserved(payload.fileId) ?: throw SyncAuthorityBlocked()
        requireObjectMetadata(seal.sealId, kind, payload, file)
        return files.read(file.id) { it.readBounded(file.size) }.also {
            require(it.size == payload.size && syncBytesHash(it) == payload.hash)
        }
    }
    suspend fun proof(ref: SyncAuthoritySealRef): SyncAuthoritySealProof =
        SyncAuthoritySealProof.decode(ref.seal, bytes(ref.seal, "proof", ref.seal.proof))
    suspend fun catalog(ref: SyncAuthoritySealRef): ByteArray = bytes(ref.seal, "catalog", ref.seal.catalog)
    suspend fun claim(id: String, previousHash: String, start: SyncSlotCursor, records: List<SyncSlotRecord>,
        latestCompact: SyncSlotRecord?, catalogBytes: ByteArray, scratch: File): SyncAuthoritySealRef {
        checkAccount()
        read(id)?.let { return it }
        require(records.size in 1..SYNC_AUTHORITY_SEGMENT_LIMIT && records.first().cursor == start)
        require(records.zipWithNext().all { (a, b) -> a.next == b.cursor })
        val checkpoint = records.last()
        require(checkpoint.action is SyncSlotAction.Catalog && catalogBytes.size == checkpoint.action.payload.size &&
            syncBytesHash(catalogBytes) == checkpoint.action.payload.hash)
        val proof = SyncAuthoritySealProof(records.map { SyncSealedCursor.from(it.cursor) })
        val temp = File.createTempFile("sync-seal-", ".bin", scratch)
        try {
            suspend fun prepare(kind: String, bytes: ByteArray): SyncSlotPayload {
                val hash = syncBytesHash(bytes)
                temp.writeBytes(bytes)
                val prepared = files.create(objectName(id, kind, hash), temp, objectProperties(id, kind, hash))
                val ref = SyncSlotPayload(prepared.id, hash, bytes.size)
                val actual = files.findReserved(prepared.id) ?: throw SyncSlotUnconfirmed()
                requireObjectMetadata(id, kind, ref, actual)
                require(files.read(actual.id) { sha256(it, actual.size) } == hash)
                return ref
            }
            val archived = prepare("proof", proof.encode())
            val catalog = prepare("catalog", catalogBytes)
            val nextId = files.reserveId()
            val seal = SyncAuthoritySeal(id, previousHash, start.sequence, SyncSealedCursor.from(start),
                checkpoint, latestCompact, catalog, archived, nextId)
            proof.validate(seal)
            temp.writeBytes(seal.encode()); checkAccount()
            val created = try { files.createReserved(id, name(id), temp, seal.properties()) }
                catch (_: CloudSlotOccupied) { null }
            val confirmed = read(id) ?: throw SyncSlotUnconfirmed()
            if (created != null) require(confirmed.seal == seal)
            return confirmed
        } finally { temp.delete() }
    }
    /** Losing preparations are reclaimable only after the reservation is
     * consumed. A winning catalog copy is obsolete after the next seal;
     * exact cursor proofs remain available for returning devices. */
    fun reclaimableObject(file: CloudFile, accepted: List<SyncAuthoritySealRef>): Boolean {
        val p = file.properties; val kind = p["syncAuthoritySealObject"] ?: return false
        if (kind !in setOf("proof", "catalog")) return false
        val seal = accepted.firstOrNull { sealKey(it.seal.sealId) == p["seal"] }?.seal ?: return false
        val hash = p["hash"] ?: return false
        val protected = if (kind == "proof") file.id == seal.proof.fileId
            else file.id == seal.catalog.fileId && accepted.last().seal == seal
        return !protected && hash.matches(sealDigestPattern) && file.name == objectName(seal.sealId, kind, hash) &&
            p == objectProperties(seal.sealId, kind, hash) && file.size in 1..SyncCompactCheckpoint.MAX_BYTES.toLong() &&
            (kind != "proof" || (file.size in 64..(SYNC_AUTHORITY_SEGMENT_LIMIT * 64L) && file.size % 64 == 0L)) &&
            (file.checksum == null || file.checksum == hash)
    }
}
