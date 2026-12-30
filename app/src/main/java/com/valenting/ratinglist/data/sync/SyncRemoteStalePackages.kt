package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.readBounded
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** A bounded mailbox of immutable proposals, deliberately outside causal
 * commit/link/proof history. Listing metadata is NOT a verified proposal;
 * neither a successful transfer nor a missing proposal grants coverage. */
internal class SyncRemoteStalePackages(private val files: CloudFiles, private val target: SyncRemoteTarget) {
    companion object {
        const val MAX_PACKAGES = 64
        const val MAX_OBSERVATIONS = 256
        const val MAX_WIRE_BYTES = 64L * 1024 * 1024
        private val digest = Regex("[0-9a-f]{64}")
        private val fileId = Regex("[A-Za-z0-9_-]+")
        private fun properties(id: String) = mapOf("syncStaleProposal" to SyncStaleRecoveryPackage.VERSION.toString(), "hash" to id)
    }

    internal class Inventory(val records: Map<String, List<CloudFile>>, val wireBytes: Long) {
        val ids: Set<String> get() = records.keys.toSet()
        fun requireSpace(packet: SyncStaleRecoveryPackage) {
            if (packet.id in records) return
            require(records.size < MAX_PACKAGES && records.values.sumOf { it.size.toLong() } < MAX_OBSERVATIONS &&
                packet.byteSize <= MAX_WIRE_BYTES - wireBytes) { "Remote stale proposal limit" }
        }
    }

    private fun checked(file: CloudFile): String {
        require(file.name.startsWith(target.staleProposalPrefix) && file.name.endsWith(".bin"))
        val id = file.name.removePrefix(target.staleProposalPrefix).removeSuffix(".bin")
        require(digest.matches(id) && fileId.matches(file.id) && file.size in 12L..SyncStaleRecoveryPackage.MAX_BYTES.toLong() &&
            file.properties == properties(id) && (file.checksum == null || file.checksum == id)) { "Invalid stale proposal metadata" }
        return id
    }

    fun inventory(entries: List<CloudFile>, requiredIds: Set<String> = emptySet()): Inventory {
        require(requiredIds.size <= MAX_PACKAGES && requiredIds.all(digest::matches))
        val candidates = entries.filter { it.name.startsWith(target.staleProposalPrefix) }
        require(candidates.size <= MAX_OBSERVATIONS && candidates.map { it.id }.distinct().size == candidates.size)
        var total = 0L
        val records = candidates.groupBy { file ->
            val id = checked(file)
            require(file.size <= MAX_WIRE_BYTES - total) { "Remote stale proposal wire limit" }
            total += file.size
            id
        }
        require(records.size <= MAX_PACKAGES && records.keys.containsAll(requiredIds)) { "Missing or excessive stale proposals" }
        return Inventory(records, total)
    }

    private suspend fun read(file: CloudFile, id: String): ByteArray {
        require(checked(file) == id)
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == id) { "Damaged remote stale proposal" }
        return bytes
    }

    suspend fun verified(id: String, inventory: Inventory, chain: SyncEpochChain): SyncStaleRecoveryPackage {
        require(digest.matches(id))
        val candidates = requireNotNull(inventory.records[id]) { "Missing stale proposal" }
        var canonical: ByteArray? = null
        for (file in candidates.sortedBy { it.id }) {
            currentCoroutineContext().ensureActive()
            val bytes = read(file, id)
            require(canonical == null || canonical.contentEquals(bytes)) { "Inconsistent duplicate stale proposal" }
            if (canonical == null) canonical = bytes
        }
        return SyncStaleRecoveryPackage.verify(requireNotNull(canonical), target, chain).also { require(it.id == id) }
    }

    /** Images must already have been uploaded and verified by the caller.
     * The caller also checks exact current chain and final read-back.
     * No physical replacement, deletion or coverage is permitted here. */
    suspend fun create(packet: SyncStaleRecoveryPackage, scratch: File) {
        require(scratch.isDirectory || scratch.mkdirs())
        val temp = File.createTempFile("sync-stale-", ".bin", scratch)
        try {
            val bytes = packet.encode()
            temp.writeBytes(bytes)
            val saved = files.create(target.staleProposalName(packet.id), temp, properties(packet.id))
            require(read(saved, packet.id).contentEquals(bytes)) { "Wrong stale proposal upload receipt" }
        } finally { temp.delete() }
    }
}
