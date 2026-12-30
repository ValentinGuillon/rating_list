package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudReservedFiles
import com.valenting.ratinglist.data.cloud.CloudSlotOccupied
import com.valenting.ratinglist.data.cloud.readBounded
import com.valenting.ratinglist.data.cloud.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Base64

private val slotDigest = Regex("[0-9a-f]{64}")
private val slotFileId = Regex("[A-Za-z0-9_-]{1,256}")
internal fun syncSlotPrefix(namespace: String): String {
    require(namespace in setOf("debug", "release"))
    return "rating-list-sync-control-$namespace-"
}

/** Prepared objects are owned by one exact predecessor, not by a wall clock.
 * Accepted records never reuse a prepared object from another predecessor. */
internal fun syncPreparedName(namespace: String, kind: String, predecessor: String, digest: String): String {
    require(kind in setOf("data", "payload") && predecessor.matches(slotDigest) && digest.matches(slotDigest))
    return "${syncSlotPrefix(namespace)}prepared-$kind-$predecessor-$digest.bin"
}
internal data class SyncPreparedName(val kind: String, val predecessor: String, val digest: String)
internal fun syncParsePreparedName(namespace: String, name: String): SyncPreparedName? {
    val prefix = "${syncSlotPrefix(namespace)}prepared-"
    if (!name.startsWith(prefix) || !name.endsWith(".bin")) return null
    val parts = name.removePrefix(prefix).removeSuffix(".bin").split('-')
    if (parts.size != 3 || parts[0] !in setOf("data", "payload") || !parts[1].matches(slotDigest) || !parts[2].matches(slotDigest)) return null
    return SyncPreparedName(parts[0], parts[1], parts[2])
}

/** The root cursor must come from the verified initial authority record;
 * subsequent cursors must come from accepted immutable slot records. A random
 * ID generated on a phone is NOT a shared reservation. This type does not
 * discover or establish a unique authority root. */
internal data class SyncSlotCursor(val target: SyncRemoteTarget, val slotId: String,
    val sequence: Long, val previousHash: String, val historyHash: String, val registryHash: String) {
    init {
        require(slotId.matches(slotFileId) && sequence in 0 until Long.MAX_VALUE &&
            listOf(previousHash, historyHash, registryHash).all(slotDigest::matches))
    }
}

/** Exact physical object reference; Drive names are NOT unique. */
internal data class SyncSlotPayload(val fileId: String, val hash: String, val size: Int) {
    init { require(fileId.matches(slotFileId) && hash.matches(slotDigest) && size in 1..SyncCompactCheckpoint.MAX_BYTES) }
}

internal sealed interface SyncSlotAction {
    val payload: SyncSlotPayload
    val historyHash: String
    val registryHash: String

    /** Payload is an independently verified publication manifest. Its domain
     * semantics must be checked by the existing synchronization engine. */
    data class Publish(override val payload: SyncSlotPayload, override val historyHash: String,
        override val registryHash: String) : SyncSlotAction

    /** Binds a separately verified compact checkpoint to this exact previous
     * history and registry state. Acceptance is not yet a local handoff. */
    data class Compact(override val payload: SyncSlotPayload, override val historyHash: String,
        override val registryHash: String, val link: SyncEpochLink) : SyncSlotAction

    /** Metadata-only replay checkpoint; no change of shared content or registry. */
    data class Catalog(override val payload: SyncSlotPayload, override val historyHash: String,
        override val registryHash: String) : SyncSlotAction

    data class Retire(override val payload: SyncSlotPayload, override val historyHash: String,
        override val registryHash: String, val originEpochId: String, val link: SyncEpochLink) : SyncSlotAction
}

/** One immutable arbitration record. The previous and next slots are not
 * mutable Drive properties, and a 409 can NEVER mean this proposal won. */
internal data class SyncSlotRecord(val cursor: SyncSlotCursor, val nextSlotId: String, val action: SyncSlotAction) {
    init {
        require(nextSlotId.matches(slotFileId) && nextSlotId != cursor.slotId && cursor.sequence < Long.MAX_VALUE - 1)
        require(action.payload.fileId != cursor.slotId && action.payload.fileId != nextSlotId)
        require(action.historyHash.matches(slotDigest) && action.registryHash.matches(slotDigest))
        when (action) {
            is SyncSlotAction.Publish -> require(action.historyHash != cursor.historyHash || action.registryHash != cursor.registryHash)
            is SyncSlotAction.Catalog -> require(action.historyHash == cursor.historyHash && action.registryHash == cursor.registryHash)
            is SyncSlotAction.Compact -> require(action.link.source == cursor.target.scope &&
                action.registryHash == cursor.registryHash && action.historyHash != cursor.historyHash)
            is SyncSlotAction.Retire -> {
                require(action.link.source == cursor.target.scope && action.registryHash == cursor.registryHash &&
                    action.historyHash != cursor.historyHash)
                SyncScope(cursor.target.scope.profileId, action.originEpochId)
            }
        }
    }
    val id: String get() = syncBytesHash(encode())
    val next: SyncSlotCursor get() = SyncSlotCursor(cursor.target.copy(scope = when (action) {
        is SyncSlotAction.Publish, is SyncSlotAction.Catalog -> cursor.target.scope
        is SyncSlotAction.Retire -> action.link.successor
        is SyncSlotAction.Compact -> action.link.successor
    }), nextSlotId, cursor.sequence + 1, id, action.historyHash, action.registryHash)
    fun encode(): ByteArray = listOf("RLS-SLOT-1", targetHash(cursor.target), cursor.target.namespace,
        cursor.target.scope.profileId, cursor.target.scope.epochId, cursor.slotId, cursor.sequence.toString(), cursor.previousHash,
        cursor.historyHash, cursor.registryHash, nextSlotId, action.payload.fileId, action.payload.hash, action.payload.size.toString(),
        action.historyHash, action.registryHash, when (action) {
            is SyncSlotAction.Publish -> "PUBLISH"
            is SyncSlotAction.Retire -> "RETIRE"
            is SyncSlotAction.Compact -> "COMPACT"
            is SyncSlotAction.Catalog -> "CATALOG"
        }, (action as? SyncSlotAction.Retire)?.originEpochId.orEmpty(),
        when (action) {
            is SyncSlotAction.Retire -> action.link
            is SyncSlotAction.Compact -> action.link
            else -> null
        }?.let { Base64.getUrlEncoder().withoutPadding().encodeToString(it.encode()) }.orEmpty())
        .joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)
        .also { require(it.size <= MAX_BYTES) }

    companion object {
        const val MAX_BYTES = 4096
        private fun targetHash(target: SyncRemoteTarget): String {
            val output = ByteArrayOutputStream()
            DataOutputStream(output).use { out ->
                out.writeUTF("RLS-SLOT-TARGET-1"); out.writeUTF(target.accountId); out.writeUTF(target.namespace)
                out.writeUTF(target.scope.profileId); out.writeUTF(target.scope.epochId)
            }
            return syncBytesHash(output.toByteArray())
        }
        fun decode(cursor: SyncSlotCursor, bytes: ByteArray): SyncSlotRecord {
            require(bytes.size in 1..MAX_BYTES)
            val p = bytes.toString(Charsets.US_ASCII).split('\n')
            require(p.size == 20 && p[0] == "RLS-SLOT-1" && p[19].isEmpty())
            val ref = SyncSlotPayload(p[11], p[12], p[13].toInt())
            val action = when (p[16]) {
                "PUBLISH" -> SyncSlotAction.Publish(ref, p[14], p[15])
                "RETIRE" -> SyncSlotAction.Retire(ref, p[14], p[15], p[17], SyncEpochLink.decode(Base64.getUrlDecoder().decode(p[18])))
                "CATALOG" -> SyncSlotAction.Catalog(ref, p[14], p[15])
                "COMPACT" -> SyncSlotAction.Compact(ref, p[14], p[15], SyncEpochLink.decode(Base64.getUrlDecoder().decode(p[18])))
                else -> error("Unknown slot action")
            }
            return SyncSlotRecord(cursor, p[10], action).also { require(it.encode().contentEquals(bytes)) }
        }
    }
}

internal sealed interface SyncSlotOutcome {
    val record: SyncSlotRecord
    data class Accepted(override val record: SyncSlotRecord) : SyncSlotOutcome
    data class Competing(override val record: SyncSlotRecord) : SyncSlotOutcome
}
internal class SyncSlotUnconfirmed : IllegalStateException("The reserved publication slot has not been verified")

/** One-shot compare-and-create transport using a provider-generated file ID.
 * Two authors can stage different immutable data, but cannot fill the same
 * accepted predecessor's reserved successor twice. A lost response is retried
 * at that SAME ID, never by inventing a second successor.
 *
 * No use of list consistency, undocumented If-Match, wall-clock ordering,
 * mutable lock files, or delete. A caller must first bind normal publication,
 * registration changes and retirement to a common verified authority cursor.
 * This component alone cannot authorize pruning old live synchronization data. */
internal class SyncPublicationSlot(private val files: CloudReservedFiles, private val accountId: String,
    private val namespace: String, private val authorizedAccountId: suspend () -> String) {
    private val prefix = syncSlotPrefix(namespace)
    private suspend fun checkAccount() { require(authorizedAccountId() == accountId) }
    private fun checkTarget(target: SyncRemoteTarget) { require(target.accountId == accountId && target.namespace == namespace) }
    private fun slotName(cursor: SyncSlotCursor) = "$prefix${cursor.target.scope.profileId}-slot-${cursor.slotId}.bin"
    private fun payloadName(profileId: String, hash: String) = "$prefix$profileId-payload-$hash.bin"
    private fun properties(kind: String, hash: String) = mapOf("syncSlot$kind" to "1", "hash" to hash)
    private fun requireMetadata(file: CloudFile, id: String, name: String, size: Long, kind: String, hash: String) {
        require(file.id == id && file.name == name && file.size == size && file.properties == properties(kind, hash) &&
            (file.checksum == null || file.checksum == hash))
    }

    /** Staging is not publication. No caller may acknowledge the uploaded
     * objects merely because this transfer returned successfully. */
    suspend fun stage(target: SyncRemoteTarget, bytes: ByteArray, scratch: File, cursor: SyncSlotCursor? = null): SyncSlotPayload = withContext(Dispatchers.IO) {
        checkTarget(target); checkAccount(); require(scratch.isDirectory && bytes.size in 1..SyncCompactCheckpoint.MAX_BYTES)
        require(cursor == null || cursor.target == target)
        val canonical = bytes.copyOf()
        val hash = syncBytesHash(canonical)
        val temp = File.createTempFile("sync-slot-payload-", ".bin", scratch)
        try {
            temp.writeBytes(canonical)
            val name = cursor?.let { syncPreparedName(namespace, "payload", it.previousHash, hash) }
                ?: payloadName(target.scope.profileId, hash)
            val saved = files.create(name, temp, properties("Payload", hash))
            val ref = SyncSlotPayload(saved.id, hash, canonical.size)
            requireMetadata(saved, ref.fileId, name, ref.size.toLong(), "Payload", hash)
            verifyPayload(target, ref, cursor = cursor)
            ref
        } finally { temp.delete() }
    }

    private fun payloadFileName(target: SyncRemoteTarget, ref: SyncSlotPayload, actual: CloudFile, cursor: SyncSlotCursor?): String {
        val legacy = payloadName(target.scope.profileId, ref.hash)
        val bound = cursor?.let { syncPreparedName(namespace, "payload", it.previousHash, ref.hash) }
        require(actual.name == legacy || actual.name == bound)
        return actual.name
    }
    private suspend fun verifyPayload(target: SyncRemoteTarget, ref: SyncSlotPayload, materialize: Boolean = false,
        cursor: SyncSlotCursor? = null): ByteArray? {
        checkTarget(target); checkAccount()
        val file = files.findReserved(ref.fileId) ?: throw SyncSlotUnconfirmed()
        requireMetadata(file, ref.fileId, payloadFileName(target, ref, file, cursor), ref.size.toLong(), "Payload", ref.hash)
        val bytes = files.read(ref.fileId) { input ->
            if (materialize) input.readBounded(ref.size.toLong()).also {
                require(it.size == ref.size && syncBytesHash(it) == ref.hash)
            } else { require(sha256(input, ref.size.toLong()) == ref.hash); null }
        }
        checkAccount(); return bytes
    }

    private suspend fun verifyAction(cursor: SyncSlotCursor, action: SyncSlotAction) {
        when (action) {
            is SyncSlotAction.Publish, is SyncSlotAction.Compact, is SyncSlotAction.Catalog -> verifyPayload(cursor.target, action.payload, cursor = cursor)
            is SyncSlotAction.Retire -> {
                val bytes = requireNotNull(verifyPayload(cursor.target, action.payload, true, cursor))
                val origin = cursor.target.copy(scope = SyncScope(cursor.target.scope.profileId, action.originEpochId))
                val checkpoint = SyncCompactCheckpoint.decode(origin, bytes)
                require(checkpoint.link == action.link && checkpoint.sourceManifestHash == cursor.historyHash &&
                    checkpoint.registryHash == cursor.registryHash && checkpoint.successorManifestHash == action.historyHash &&
                    action.registryHash == cursor.registryHash)
            }
        }
    }

    /** Direct lookup by the reserved ID. Only a genuine not-found response
     * is absent; even then create-at-ID arbitrates any concurrent author. */
    suspend fun readRecord(cursor: SyncSlotCursor): SyncSlotRecord? = withContext(Dispatchers.IO) {
        checkTarget(cursor.target); checkAccount()
        val file = files.findReserved(cursor.slotId)
        if (file == null) { checkAccount(); return@withContext null }
        val hash = requireNotNull(file.properties["hash"])
        require(hash.matches(slotDigest) && file.size in 1..SyncSlotRecord.MAX_BYTES.toLong())
        requireMetadata(file, cursor.slotId, slotName(cursor), file.size, "Record", hash)
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == hash)
        val record = SyncSlotRecord.decode(cursor, bytes)
        checkAccount(); record
    }
    suspend fun read(cursor: SyncSlotCursor): SyncSlotRecord? = readRecord(cursor)?.also { verifyAction(cursor, it.action) }

    /** A cached accepted cursor must still be reconstructable from its
     * immutable records and payloads. Use the fresh provider inventory, with
     * exact-ID fallback for delayed listings; no deletion is authorized. */
    suspend fun requireRetained(record: SyncSlotRecord, inventory: Map<String, CloudFile>, requirePayload: Boolean = true) {
        checkTarget(record.cursor.target)
        suspend fun verify(id: String, name: String, size: Long, kind: String, hash: String) {
            val file = inventory[id] ?: files.findReserved(id) ?: throw SyncAuthorityBlocked()
            requireMetadata(file, id, name, size, kind, hash)
            if (file.checksum == null && files.read(id) { sha256(it, size) } != hash) throw SyncAuthorityBlocked()
        }
        verify(record.cursor.slotId, slotName(record.cursor), record.encode().size.toLong(), "Record", record.id)
        if (requirePayload) {
            val payload = record.action.payload
            val file = inventory[payload.fileId] ?: files.findReserved(payload.fileId) ?: throw SyncAuthorityBlocked()
            val name = payloadFileName(record.cursor.target, payload, file, record.cursor)
            verify(payload.fileId, name, payload.size.toLong(), "Payload", payload.hash)
        }
    }

    /** Only the authority may call this for a verified checkpoint-covered
     * record. It does not remove or reuse its reserved slot ID. */
    suspend fun deleteCoveredPayload(record: SyncSlotRecord): Boolean {
        checkTarget(record.cursor.target); checkAccount()
        val ref = record.action.payload
        val file = files.findReserved(ref.fileId) ?: return false
        requireMetadata(file, ref.fileId, payloadFileName(record.cursor.target, ref, file, record.cursor), ref.size.toLong(), "Payload", ref.hash)
        if (file.checksum == null) require(files.read(file.id) { sha256(it, file.size) } == ref.hash)
        checkAccount(); files.delete(file.id); return true
    }

    /** Materialize the exact payload of an already verified publication. */
    suspend fun publicationBytes(record: SyncSlotRecord): ByteArray {
        require(record.action is SyncSlotAction.Publish || record.action is SyncSlotAction.Compact || record.action is SyncSlotAction.Catalog)
        return requireNotNull(verifyPayload(record.cursor.target, record.action.payload, true, record.cursor))
    }

    private fun outcome(actual: SyncSlotRecord, requested: SyncSlotAction): SyncSlotOutcome =
        if (actual.action == requested) SyncSlotOutcome.Accepted(actual) else SyncSlotOutcome.Competing(actual)

    private suspend fun claim(cursor: SyncSlotCursor, action: SyncSlotAction, scratch: File): SyncSlotOutcome = withContext(Dispatchers.IO) {
        checkTarget(cursor.target); checkAccount(); require(scratch.isDirectory)
        // Validate the action even on retry; an old-generation writer cannot
        // reuse a successor's cursor just because it learned the next ID.
        read(cursor)?.let { return@withContext outcome(it, action) }
        verifyAction(cursor, action)
        val nextId = files.reserveId()
        val proposed = SyncSlotRecord(cursor, nextId, action)
        val temp = File.createTempFile("sync-slot-", ".bin", scratch)
        try {
            temp.writeBytes(proposed.encode())
            checkAccount()
            val created = try {
                files.createReserved(cursor.slotId, slotName(cursor), temp, properties("Record", proposed.id))
            } catch (_: CloudSlotOccupied) { null }
            if (created != null) requireMetadata(created, cursor.slotId, slotName(cursor), temp.length(), "Record", proposed.id)
            val verified = read(cursor) ?: throw SyncSlotUnconfirmed()
            if (created != null) require(verified == proposed) { "Unexpected reserved-file readback" }
            outcome(verified, action)
        } finally { temp.delete() }
    }

    suspend fun claimPublication(cursor: SyncSlotCursor, expectedTarget: SyncRemoteTarget,
        action: SyncSlotAction.Publish, scratch: File): SyncSlotOutcome {
        require(expectedTarget == cursor.target)
        require(action.historyHash.matches(slotDigest) && action.registryHash.matches(slotDigest) &&
            (action.historyHash != cursor.historyHash || action.registryHash != cursor.registryHash))
        return claim(cursor, action, scratch)
    }

    suspend fun claimCatalog(cursor: SyncSlotCursor, action: SyncSlotAction.Catalog, scratch: File): SyncSlotOutcome = claim(cursor, action, scratch)

    suspend fun claimCompaction(cursor: SyncSlotCursor, action: SyncSlotAction.Compact, scratch: File): SyncSlotOutcome =
        claim(cursor, action, scratch)

    suspend fun claimRetirement(cursor: SyncSlotCursor, checkpoint: SyncCompactCheckpoint,
        payload: SyncSlotPayload, scratch: File): SyncSlotOutcome {
        require(cursor.target == checkpoint.target.copy(scope = checkpoint.link.source) &&
            cursor.historyHash == checkpoint.sourceManifestHash && cursor.registryHash == checkpoint.registryHash &&
            payload.hash == checkpoint.id)
        return claim(cursor, SyncSlotAction.Retire(payload, checkpoint.successorManifestHash,
            checkpoint.registryHash, checkpoint.target.scope.epochId, checkpoint.link), scratch)
    }
}
