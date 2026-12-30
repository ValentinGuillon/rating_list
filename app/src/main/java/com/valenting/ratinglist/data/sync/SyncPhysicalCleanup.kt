package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.sha256
import com.valenting.ratinglist.data.images.ImageBlobStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Physical copies only. Never removes a logical record, its last original,
 * an unknown record, or a legacy backup. The retained physical ID is strictly
 * smaller than every victim. Even concurrent cleaners with different complete
 * or stale listings cannot delete each other's last copy: every deletion has
 * a verified, strictly smaller witness in the same immutable name/byte group.
 * Ordinary readers may need to retry a captured physical ID that was removed.
 * External deletion/modification is not covered by this argument. */
internal class SyncPhysicalCleanup(private val files: CloudFiles, private val target: SyncRemoteTarget,
    private val authorizedAccountId: suspend () -> String) {
    companion object {
        private const val MAX_FILES = 200_000
        private const val MAX_GROUP = 17
        private const val MAX_DELETES = 16
        private const val MAX_READ_BYTES = 128L * 1024 * 1024
        private val fileId = Regex("[A-Za-z0-9_-]+")
    }

    private suspend fun checkAccount() {
        require(authorizedAccountId() == target.accountId) { "Wrong cleanup account" }
    }

    private suspend fun inventory(): Map<String, List<CloudFile>> {
        checkAccount()
        val listed = files.list()
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size)
        checkAccount()
        require(manualSharedProfileId(target.namespace, listed.map { it.name }) == target.scope.profileId)
        return listed.groupBy { it.name }
    }

    /** The caller supplies the durably verified, applied chain, not a list of
     * proposed garbage. Only its actual commit names and required image names
     * can be considered. Proof/proposal/archive files are not candidates. */
    suspend fun removeRedundantCopies(chain: SyncEpochChain): Int {
        require(chain.origin == target.scope && chain.readyHead() != null && chain.ledgers.all { it.uncoveredOldIds.isEmpty() })
        val commits = chain.histories.flatten().associateBy { it.id }
        val names = commits.values.associateBy { target.copy(scope = it.scope).commitName(it.id) }
        val images = chain.requiredImageHashes.associateBy(target::imageName)
        val initial = inventory()
        var remaining = MAX_READ_BYTES
        var requested = 0
        for ((name, candidates) in initial.toSortedMap()) {
            currentCoroutineContext().ensureActive()
            if (requested == MAX_DELETES) break
            if (candidates.size !in 2..MAX_GROUP) continue
            val commit = names[name]
            val image = images[name]
            if (commit == null && image == null) continue
            val ordered = candidates.sortedBy { it.id }
            val size = ordered.first().size
            val max = if (commit != null) SyncWireCommit.MAX_BYTES.toLong() else ImageBlobStore.MAX_IMAGE_BYTES
            if (size !in 1..max || ordered.size.toLong() > remaining / size) continue
            // A commit has one canonical wire representation. For an image,
            // its logical identity already is the SHA-256 of original bytes.
            val canonical = commit?.let { SyncWireCommit.encode(it, commits) }
            val expected = canonical?.let(::syncBytesHash) ?: checkNotNull(image)
            if (canonical != null && canonical.size.toLong() != size) continue
            val properties = mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to expected)
            if (ordered.any { !it.id.matches(fileId) || it.name != name || it.size != size ||
                    it.properties != properties || (it.checksum != null && it.checksum != expected) }) continue
            // Read the actual bytes of EVERY candidate, including the keeper.
            // A service checksum or app property alone is not deletion evidence.
            // Bound attempted reads, including groups that prove inconsistent.
            var valid = true
            for (file in ordered) {
                remaining -= size
                checkAccount()
                if (files.read(file.id) { sha256(it, size) } != expected) { valid = false; break }
            }
            if (!valid) continue
            if (inventory()[name]?.sortedBy { it.id } != ordered) continue
            for (victim in ordered.drop(1).take(MAX_DELETES - requested)) {
                currentCoroutineContext().ensureActive()
                check(ordered.first().id < victim.id)
                checkAccount()
                files.delete(victim.id)
                requested++
            }
        }
        // Number of completed delete requests, not measured Drive quota savings.
        return requested
    }
}
