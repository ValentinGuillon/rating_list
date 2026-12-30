package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.readBounded
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Separate immutable archive catalog. Its records are NOT causal names
 * and may not replace an ordinary tracked history read. No deletion. */
internal class SyncRemoteRetirementArchives(private val files: CloudFiles, private val target: SyncRemoteTarget) {
    companion object {
        const val MAX_ARCHIVES = 16
        const val MAX_OBSERVATIONS = 64
        const val MAX_WIRE_BYTES = 128L * 1024 * 1024
        private val digest = Regex("[0-9a-f]{64}")
        private val fileId = Regex("[A-Za-z0-9_-]+")
        private fun properties(id: String) = mapOf("syncHistoryArchive" to SyncRetirementArchive.VERSION.toString(), "hash" to id)
    }

    internal class Inventory(val records: Map<String, List<CloudFile>>, val wireBytes: Long) {
        val ids: Set<String> get() = records.keys.toSet()
        fun requireSpace(archive: SyncRetirementArchive) {
            if (archive.id in records) return
            require(records.size < MAX_ARCHIVES && records.values.sumOf { it.size } < MAX_OBSERVATIONS &&
                archive.byteSize <= MAX_WIRE_BYTES - wireBytes) { "Remote history archive limit" }
        }
    }

    private fun checked(file: CloudFile): String {
        require(file.name.startsWith(target.historyArchivePrefix) && file.name.endsWith(".bin"))
        val id = file.name.removePrefix(target.historyArchivePrefix).removeSuffix(".bin")
        require(digest.matches(id) && fileId.matches(file.id) && file.size in 140L..SyncRetirementArchive.MAX_BYTES.toLong() &&
            file.properties == properties(id) && (file.checksum == null || file.checksum == id)) { "Invalid history archive metadata" }
        return id
    }

    fun inventory(entries: List<CloudFile>, requiredIds: Set<String> = emptySet()): Inventory {
        require(requiredIds.size <= MAX_ARCHIVES && requiredIds.all(digest::matches))
        val candidates = entries.filter { it.name.startsWith(target.historyArchivePrefix) }
        require(candidates.size <= MAX_OBSERVATIONS && candidates.map { it.id }.distinct().size == candidates.size)
        var total = 0L
        val records = candidates.groupBy { file ->
            val id = checked(file)
            require(file.size <= MAX_WIRE_BYTES - total) { "Remote history archive wire limit" }
            total += file.size
            id
        }
        require(records.size <= MAX_ARCHIVES && records.keys.containsAll(requiredIds)) { "Missing or excessive history archives" }
        return Inventory(records, total)
    }

    private suspend fun read(file: CloudFile, id: String): ByteArray {
        require(checked(file) == id)
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == id) { "Damaged remote history archive" }
        return bytes
    }

    suspend fun verified(id: String, inventory: Inventory): SyncRetirementArchive {
        require(digest.matches(id))
        val candidates = requireNotNull(inventory.records[id]) { "Missing history archive" }
        var canonical: ByteArray? = null
        for (file in candidates.sortedBy { it.id }) {
            currentCoroutineContext().ensureActive()
            val bytes = read(file, id)
            require(canonical == null || canonical.contentEquals(bytes)) { "Inconsistent duplicate history archive" }
            if (canonical == null) canonical = bytes
        }
        return SyncRetirementArchive.verify(requireNotNull(canonical), target, id)
    }

    suspend fun create(archive: SyncRetirementArchive, scratch: File) {
        require(archive.target == target && (scratch.isDirectory || scratch.mkdirs()))
        val temp = File.createTempFile("sync-history-", ".bin", scratch)
        try {
            val bytes = archive.encode()
            temp.writeBytes(bytes)
            val saved = files.create(target.historyArchiveName(archive.id), temp, properties(archive.id))
            require(read(saved, archive.id).contentEquals(bytes)) { "Wrong history archive upload receipt" }
        } finally { temp.delete() }
    }
}
