package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.readBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

internal sealed interface SyncEpochObservation {
    /** Not permission to enroll, overwrite or assume global quiescence. */
    data object NoLink : SyncEpochObservation
    /** Canonical markers were seen, but no successor is selected or asserted
     * to be eligible. Each needs its own complete ancestry/recovery review. */
    data class Competing(val links: List<SyncEpochLink>) : SyncEpochObservation
    data class Linked(val target: SyncRemoteTarget, val transition: SyncEpochTransition) : SyncEpochObservation
}

/** Verified immutable checkpoint publication and discovery for ONE source
 * epoch. Does not change a local enrollment or prune any history. A marker
 * commits a proposal, NOT a global lock. Late old writers are still valid
 * old-epoch writers and competing proposals are never resolved by time. */
internal class SyncRemoteEpochs private constructor(private val files: CloudFiles,
    val source: SyncRemoteTarget, private val authorizedAccountId: suspend () -> String) {
    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        private val fileId = Regex("[A-Za-z0-9_-]+")
        private const val MAX_LINKS = 64
        private const val MAX_OBSERVATIONS = 256
        private const val MAX_FILES = 200_000

        suspend fun open(source: SyncRemoteTarget, actualNamespace: String, files: CloudFiles,
            authorizedAccountId: suspend () -> String): SyncRemoteEpochs {
            require(source.namespace == actualNamespace && authorizedAccountId() == source.accountId) { "Wrong epoch account or variant" }
            return SyncRemoteEpochs(files, source, authorizedAccountId)
        }
    }

    private val markerPrefix get() = "${source.prefix}${source.scope.profileId}-${source.scope.epochId}-checkpoint-"
    fun name(link: SyncEpochLink): String {
        require(link.source == source.scope)
        return "$markerPrefix${link.id}.bin"
    }
    private fun properties(id: String) = mapOf("syncCheckpoint" to SyncEpochLink.VERSION.toString(), "hash" to id)
    private suspend fun checkAccount() { require(authorizedAccountId() == source.accountId) { "Wrong epoch account" } }
    private suspend fun archive(scope: SyncScope): SyncRemoteArchive = SyncRemoteArchive.open(
        source.copy(scope = scope), source.namespace, files, authorizedAccountId)

    private suspend fun readLink(file: CloudFile): SyncEpochLink {
        require(file.name.startsWith(markerPrefix) && file.name.endsWith(".bin") && file.id.matches(fileId))
        val id = file.name.removePrefix(markerPrefix).removeSuffix(".bin")
        require(id.matches(digest) && file.size in 1..SyncEpochLink.MAX_BYTES.toLong() &&
            file.properties == properties(id) && (file.checksum == null || file.checksum == id)) { "Invalid epoch link metadata" }
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == id) { "Damaged epoch link" }
        val link = SyncEpochLink.decode(bytes)
        require(link.source == source.scope && link.id == id && name(link) == file.name) { "Wrong epoch link identity" }
        return link
    }

    internal suspend fun links(required: Set<String>): List<SyncEpochLink> {
        require(required.size <= MAX_LINKS && required.all(digest::matches))
        val listed = files.list()
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size) { "Inconsistent epoch listing" }
        val candidates = listed.filter { it.name.startsWith(markerPrefix) }
        require(candidates.size <= MAX_OBSERVATIONS && candidates.map { it.name }.distinct().size <= MAX_LINKS) { "Epoch link limit" }
        val result = linkedMapOf<String, SyncEpochLink>()
        for (file in candidates.sortedWith(compareBy({ it.name }, { it.id }))) {
            currentCoroutineContext().ensureActive()
            val link = readLink(file)
            val previous = result.putIfAbsent(link.id, link)
            require(previous == null || previous == link) { "Inconsistent epoch link duplicate" }
        }
        require(result.keys.containsAll(required)) { "Missing previously verified epoch link" }
        return frozen(result.values)
    }

    /** Verify complete old and successor histories including original bytes
     * (service checksum or readback). Recheck the marker listing after both
     * reads. This is not a transactional global inventory; later writes must
     * be observed again, and known IDs may never disappear silently. */
    suspend fun observe(requiredLinks: Set<String> = emptySet(), requiredOld: Set<String> = emptySet(),
        requiredSuccessor: Set<String> = emptySet()): SyncEpochObservation = withContext(Dispatchers.IO) {
        checkAccount()
        val observed = links(requiredLinks)
        if (observed.isEmpty()) {
            require(requiredSuccessor.isEmpty()) { "Successor history without checkpoint link" }
            return@withContext SyncEpochObservation.NoLink
        }
        if (observed.size > 1) return@withContext SyncEpochObservation.Competing(observed)
        val link = observed.single()
        val old = archive(source.scope).inspect(requiredOld + link.predecessorId)
        val successor = archive(link.successor).inspect(requiredSuccessor + link.successorRootId)
        val verified = SyncEpochTransition.verify(link, old, successor)
        val final = links(requiredLinks + link.id)
        checkAccount()
        if (final.size > 1) SyncEpochObservation.Competing(final) else SyncEpochObservation.Linked(source, verified)
    }

    /** Only an already applied, fully verified local head qualifies. Verify
     * the source remotely before creating anything; upload/verify the exact
     * successor root before making its link discoverable. Identical concurrent
     * proposals reuse a logical link. An interrupted root upload leaves only
     * an orphan, never an authorized transition. No deletion or local receipt. */
    suspend fun publish(localHistory: Collection<SyncCommit>, appliedId: String, verifiedIds: Set<String>,
        hasDeferredLocal: Boolean, scratch: File, original: (String) -> File,
        requiredLinks: Set<String> = emptySet()): SyncEpochObservation = withContext(Dispatchers.IO) {
        checkAccount()
        val predecessor = requireNotNull(localHistory.firstOrNull { it.id == appliedId })
        val link = SyncEpochLink.from(predecessor)
        require(link.source == source.scope)
        val checkpoint = requireNotNull(SyncCheckpoint.prepare(source.scope, localHistory, appliedId,
            verifiedIds, hasDeferredLocal, link.successor.epochId)) { "Local checkpoint not eligible" }
        require(checkpoint.successorRoot.id == link.successorRootId)
        // Retry may see our own earlier successful link or another proposal.
        // Do not create a new link once a proposal is known.
        if (links(requiredLinks).isNotEmpty()) return@withContext observe(requiredLinks, verifiedIds)
        val old = archive(source.scope).inspect(verifiedIds)
        require(old.associateBy { it.id } == localHistory.associateBy { it.id }) { "Source changed before checkpoint" }
        val successor = archive(link.successor)
        val publication = successor.publish(listOf(checkpoint.successorRoot), emptySet(), scratch, original)
        require(link.successorRootId in publication.verifiedLocalIds)
        // If another proposal became visible, do not introduce a competing
        // marker intentionally. A race after this list is still possible.
        if (links(requiredLinks).isNotEmpty()) return@withContext observe(requiredLinks, verifiedIds)
        // Confirm the source again. If a late write is already visible,
        // retain the orphan and defer; the final observation still handles
        // races after this check. Never claim the source is globally sealed.
        require(archive(source.scope).inspect(verifiedIds).associateBy { it.id } == old.associateBy { it.id }) {
            "Source changed before link publication"
        }
        writePreparedLink(link, scratch)
        observe(requiredLinks + link.id, verifiedIds, setOf(link.successorRootId))
    }

    /** Low-level immutable marker write. Callers must already have verified
     * the complete predecessor history, successor root, image union and
     * absence of competing proposals. This is not a transition receipt. */
    internal suspend fun writePreparedLink(link: SyncEpochLink, scratch: File) {
        require(link.source == source.scope)
        checkAccount()
        require(scratch.isDirectory || scratch.mkdirs())
        val temp = File.createTempFile("sync-checkpoint-", ".bin", scratch)
        try {
            temp.writeBytes(link.encode())
            val saved = files.create(name(link), temp, properties(link.id))
            require(readLink(saved) == link) { "Wrong epoch link receipt" }
        } finally { temp.delete() }
    }
}
