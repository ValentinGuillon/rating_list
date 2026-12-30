package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.readBounded
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Read actual immutable acceptance marker bytes. Ordering is determined
 * by the verified result ancestry, not the listing, time or marker ID. */
internal class SyncRemoteStaleAcceptance(private val files: CloudFiles, private val target: SyncRemoteTarget) {
    companion object {
        const val MAX_OBSERVATIONS = 256
        private val digest = Regex("[0-9a-f]{64}")
        private val fileId = Regex("[A-Za-z0-9_-]+")
    }
    private fun properties(id: String) = mapOf("syncStaleAcceptance" to "1", "hash" to id)

    private suspend fun readRecord(file: CloudFile): SyncStaleAcceptance {
        val id = file.name.removePrefix(target.staleAcceptancePrefix).removeSuffix(".bin")
        require(digest.matches(id) && file.name == target.staleAcceptanceName(id) && fileId.matches(file.id) &&
            file.properties == properties(id) && (file.checksum == null || file.checksum == id) &&
            file.size in 1L..SyncStaleAcceptance.MAX_BYTES.toLong())
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == id)
        return SyncStaleAcceptance.decode(bytes).also { require(it.id == id && it.source.profileId == target.scope.profileId) }
    }

    suspend fun read(entries: List<CloudFile>, known: List<SyncStaleAcceptance>): List<SyncStaleAcceptance> {
        val candidates = entries.filter { it.name.startsWith("${target.prefix}${target.scope.profileId}-") &&
            "-stale-acceptance-" in it.name }
        require(candidates.all { it.name.startsWith(target.staleAcceptancePrefix) }) { "Wrong stale acceptance scope" }
        require(candidates.size <= MAX_OBSERVATIONS && candidates.map { it.id }.distinct().size == candidates.size)
        val canonical = linkedMapOf<String, SyncStaleAcceptance>()
        for (file in candidates.sortedBy { it.id }) {
            currentCoroutineContext().ensureActive()
            val record = readRecord(file)
            canonical[record.id]?.let { require(it == record) }
            canonical[record.id] = record
        }
        require(canonical.size <= SyncEpochChain.MAX_STALE_ACCEPTANCES && known.all { canonical[it.id] == it }) {
            "Missing or excessive stale recovery acceptances"
        }
        return frozen(canonical.values.toList())
    }

    /** The caller must preflight the complete exact packet, result and images.
     * A created marker is not coverage until the actual result is verified. */
    suspend fun create(proof: SyncStaleAcceptance, scratch: File) {
        require(proof.source.profileId == target.scope.profileId && (scratch.isDirectory || scratch.mkdirs()))
        val temp = File.createTempFile("sync-stale-accept-", ".bin", scratch)
        try {
            temp.writeBytes(proof.encode())
            val saved = files.create(target.staleAcceptanceName(proof.id), temp, properties(proof.id))
            require(readRecord(saved) == proof) { "Wrong stale acceptance upload receipt" }
        } finally { temp.delete() }
    }
}
