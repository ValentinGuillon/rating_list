package com.valenting.ratinglist.data.cloud

import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.backup.ProfileBackupCodec
import com.valenting.ratinglist.data.backup.ProfileBackupMetadata
import com.valenting.ratinglist.data.backup.BackupLimits
import com.valenting.ratinglist.data.backup.BackupSizeLimitExceeded
import com.valenting.ratinglist.data.images.ImageBlobStore
import com.valenting.ratinglist.domain.ImageValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** An immutable file in the application-private Drive namespace. */
internal data class CloudFile(val id: String, val name: String, val size: Long,
    val checksum: String?, val properties: Map<String, String> = emptyMap())

internal interface CloudFiles {
    suspend fun list(): List<CloudFile>
    suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile
    suspend fun <T> read(id: String, read: (InputStream) -> T): T
    suspend fun delete(id: String)
}

internal data class CloudSnapshot(val file: CloudFile, val profileId: String, val backupId: String,
    val stateId: String, val revision: Long, val previousBackupId: String?, val exportedAt: Long,
    val contentHash: String, val jsonHash: String, val collections: Int, val cards: Int, val images: Int, val reminders: Int) {
    fun matches(metadata: ProfileBackupMetadata): Boolean = profileId == metadata.head.profileId &&
        backupId == metadata.backupId && stateId == metadata.head.stateId && revision == metadata.head.revision &&
        previousBackupId == metadata.previousBackupId && exportedAt == metadata.exportedAt && contentHash == metadata.contentHash
}

/** Damaged or unknown manifests are not treated as an empty account and
 * do not hide intact backups from the history picker. */
internal data class CloudInventory(val snapshots: List<CloudSnapshot>, val unavailable: Int) {
    val hasHistory: Boolean get() = snapshots.isNotEmpty() || unavailable > 0
}

/** Only delete known ancestors, never an apparent branch tip. A missing link
 * (e.g. a manual export between cloud snapshots) is deliberately conservative.
 * Do not collect blobs from a listing: another device may be uploading or restoring. */
internal fun retentionCandidates(snapshots: List<CloudSnapshot>, keep: Int = 5): List<CloudSnapshot> {
    require(keep >= 1)
    return snapshots.groupBy { it.profileId }.values.flatMap { group ->
        val unique = group.groupBy { it.backupId }.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val ancestors = unique.values.mapNotNull { child ->
            child.previousBackupId?.let(unique::get)?.takeIf { parent ->
                parent.backupId != child.backupId && (parent.revision < child.revision ||
                    (parent.revision == child.revision && parent.stateId == child.stateId && parent.exportedAt < child.exportedAt))
            }?.backupId
        }.toSet()
        val recent = group.sortedWith(compareByDescending<CloudSnapshot> { it.exportedAt }.thenByDescending { it.revision }
            .thenBy { it.backupId }).take(keep).map { it.backupId }.toSet()
        group.filter { it.backupId in ancestors && it.backupId !in recent && unique[it.backupId] == it }
    }
}

internal class CloudArchive(private val files: CloudFiles, private val prefix: String) {
    private fun manifestName(id: String) = "${prefix}backup-$id.json"
    private fun blobName(hash: String) = "${prefix}image-$hash"
    private fun uuid(s: String) = UUID.fromString(s).toString().also { require(it == s) }
    private fun CloudFile.snapshot(): CloudSnapshot? {
        if (!name.startsWith("${prefix}backup-") || !name.endsWith(".json")) return null
        // Unknown/invalid manifests are not deleted. Fail closed rather than treating
        // a malformed remote history as an empty account on initial connection.
        val p = properties
        val id = uuid(requireNotNull(p["backup"]))
        require(name == manifestName(id) && size in 1..ProfileBackupCodec.MAX_BYTES.toLong())
        require(p["format"] == ProfileBackupCodec.VERSION.toString()) { "Unsupported cloud snapshot" }
        val jsonHash = requireNotNull(p["jsonHash"]).also { require(ImageValues.validHash(it)) }
        require(checksum == null || checksum == jsonHash) { "Damaged remote manifest" }
        return CloudSnapshot(this, uuid(requireNotNull(p["profile"])), id,
            uuid(requireNotNull(p["state"])), requireNotNull(p["revision"]).toLong().also { require(it >= 0) },
            p["previous"]?.let(::uuid), requireNotNull(p["at"]).toLong(), requireNotNull(p["hash"]).also { require(ImageValues.validHash(it)) },
            jsonHash, count(p, "collections"), count(p, "cards"), count(p, "images"), count(p, "reminders"))
    }
    private fun count(p: Map<String, String>, name: String) = requireNotNull(p[name]).toInt().also { require(it >= 0) }
    private fun properties(profile: ProfileBackup, jsonHash: String): Map<String, String> {
        val m = requireNotNull(profile.metadata)
        return buildMap {
            put("format", ProfileBackupCodec.VERSION.toString()); put("profile", m.head.profileId)
            put("backup", m.backupId); put("state", m.head.stateId); put("revision", m.head.revision.toString())
            m.previousBackupId?.let { put("previous", it) }; put("at", m.exportedAt.toString()); put("hash", m.contentHash)
            put("jsonHash", jsonHash)
            put("collections", profile.collections.size.toString()); put("cards", profile.cardCount.toString())
            put("images", profile.imageHashes.size.toString()); put("reminders", profile.configuredReminderCount.toString())
        }
    }
    suspend fun inventory(): CloudInventory {
        val valid = mutableListOf<CloudSnapshot>()
        var unavailable = 0
        for (file in files.list().filter { it.name.startsWith("${prefix}backup-") }) {
            val snapshot = runCatching { file.snapshot() }.getOrNull()
            if (snapshot == null) unavailable++ else valid += snapshot
        }
        return CloudInventory(valid.sortedWith(compareByDescending<CloudSnapshot> { it.exportedAt }.thenBy { it.backupId }), unavailable)
    }

    /** Hash from Drive if present; if absent read back and hash all bytes, bounded.
     * Size or digest mismatch never counts as a successful upload/reuse. */
    private suspend fun verified(file: CloudFile, size: Long, hash: String): Boolean {
        if (file.size != size) return false
        if (file.checksum != null) return file.checksum == hash
        return try { files.read(file.id) { input -> digest(input, size) == hash } }
        catch (_: IllegalArgumentException) { false }
    }
    private suspend fun put(name: String, local: File, hash: String, properties: Map<String, String>, existing: Map<String, List<CloudFile>>): CloudFile {
        currentCoroutineContext().ensureActive()
        for (f in existing[name].orEmpty()) {
            if (verified(f, local.length(), hash)) return f
        }
        val saved = files.create(name, local, properties)
        check(saved.name == name && verified(saved, local.length(), hash)) { "Drive verification failed" }
        return saved
    }

    /** Manifest is the commit marker: upload all missing original bytes first. */
    suspend fun upload(profile: ProfileBackup, directory: File): CloudSnapshot {
        val m = requireNotNull(profile.metadata)
        require(!profile.hasEditedContent)
        val json = File(directory, "profile.json").also { it.writeBytes(ProfileBackupCodec.encode(profile)) }
        val hashes = profile.imageHashes.sorted()
        BackupLimits.checkImageCount(hashes.size)
        val content = BackupLimits.contentBudget().apply { add(json.length()) }
        // Preflight the complete snapshot before uploading any bytes. Index the
        // remote listing once instead of scanning it for every image.
        for (hash in hashes) {
            val file = File(directory, hash)
            require(file.isFile && file.length() in 1..ImageBlobStore.MAX_IMAGE_BYTES)
            content.add(file.length())
        }
        val existing = files.list().groupBy { it.name }
        for (hash in hashes) {
            currentCoroutineContext().ensureActive()
            val file = File(directory, hash)
            require(sha256(file) == hash)
            put(blobName(hash), file, hash, emptyMap(), existing)
        }
        val jsonHash = sha256(json)
        val remote = put(manifestName(m.backupId), json, jsonHash, properties(profile, jsonHash), existing)
        val snapshot = requireNotNull(remote.snapshot())
        require(snapshot.matches(m))
        return snapshot
    }

    /** Retention is best effort AFTER a verified commit; a failed deletion must
     * never invalidate the successful backup. Do not delete the just-created file. */
    suspend fun prune(committed: CloudSnapshot) {
        val inventory = inventory()
        if (inventory.unavailable > 0) return // Incomplete knowledge cannot authorize pruning.
        val history = inventory.snapshots.filter { it.profileId == committed.profileId }
        if (history.none { it.file.id == committed.file.id }) return
        for (old in retentionCandidates(history)) {
            currentCoroutineContext().ensureActive()
            if (old.file.id != committed.file.id) files.delete(old.file.id)
        }
    }

    /** Validate everything, including the full manifest and original image
     * hashes, before handing a staged profile to the ordinary import dialog. */
    suspend fun stage(snapshot: CloudSnapshot, store: ImageBlobStore, draftId: String): ProfileBackup {
        try {
            val current = files.list()
            val manifest = requireNotNull(current.singleOrNull { it.id == snapshot.file.id }?.snapshot())
            require(manifest == snapshot.copy(file = manifest.file) && manifest.file.name == snapshot.file.name &&
                manifest.file.size == snapshot.file.size) { "Cloud snapshot changed" }
            val profile = files.read(manifest.file.id) { input ->
                val bytes = input.readBounded(ProfileBackupCodec.MAX_BYTES.toLong())
                require(bytes.size.toLong() == manifest.file.size)
                require(sha256(bytes.inputStream(), bytes.size.toLong()) == manifest.jsonHash)
                ProfileBackupCodec.decode(bytes)
            }
            require(manifest.matches(requireNotNull(profile.metadata)) && !profile.hasEditedContent)
            require(profile.collections.size == manifest.collections && profile.cardCount == manifest.cards &&
                profile.imageHashes.size == manifest.images && profile.configuredReminderCount == manifest.reminders)
            val hashes = profile.imageHashes.sorted()
            BackupLimits.checkImageCount(hashes.size)
            val content = BackupLimits.contentBudget().apply { add(manifest.file.size) }
            val byName = current.groupBy { it.name }
            for (hash in hashes) {
                currentCoroutineContext().ensureActive()
                val candidates = byName[blobName(hash)].orEmpty().filter { it.size in 1..ImageBlobStore.MAX_IMAGE_BYTES &&
                    (it.checksum == null || it.checksum == hash) }
                require(candidates.isNotEmpty()) { "Missing remote image" }
                val withinBudget = candidates.filter { content.fits(it.size) }
                if (withinBudget.isEmpty()) throw BackupSizeLimitExceeded()
                var stagedSize: Long? = null
                for (file in withinBudget) {
                    try {
                        files.read(file.id) { input ->
                            var remaining = file.size
                            val checked = object : InputStream() {
                                override fun read(): Int = input.read().also { if (it >= 0) { remaining--; require(remaining >= 0) } }
                                override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also {
                                    if (it > 0) { remaining -= it; require(remaining >= 0) }
                                }
                            }
                            store.stage(draftId, checked, hash)
                            require(remaining == 0L)
                        }
                        stagedSize = file.size; break
                    } catch (e: CancellationException) { throw e }
                    catch (_: IllegalArgumentException) { /* Another identical-name blob may be intact. */ }
                }
                content.add(requireNotNull(stagedSize) { "No intact remote image" })
            }
            return profile
        } catch (e: Exception) { store.discard(draftId); throw e }
    }
}

internal fun sha256(file: File): String = file.inputStream().use { sha256(it, file.length()) }
internal fun sha256(input: InputStream, expected: Long): String = digest(input, expected)
private fun digest(input: InputStream, expected: Long): String {
    require(expected >= 0)
    val digest = MessageDigest.getInstance("SHA-256")
    var size = 0L
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buffer); if (n < 0) break
        size += n; require(size <= expected); digest.update(buffer, 0, n)
    }
    require(size == expected)
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}
internal fun InputStream.readBounded(limit: Long): ByteArray {
    require(limit in 0..Int.MAX_VALUE.toLong())
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer); if (n < 0) break
        if (output.size().toLong() + n > limit) throw IOException("Cloud response too large")
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}
