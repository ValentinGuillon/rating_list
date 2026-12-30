package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.readBounded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** An account-bound observation of one link and its recovery proof chain.
 * No local journal or UI may treat this as an apply receipt yet. */
internal data class SyncRemoteRecoveryObservation(val target: SyncRemoteTarget, val status: SyncRecoveryStatus)

/** Isolated prototype for transferable recovery proofs. Marker-first ordering
 * is intentional: an interrupted operation leaves a pending proposal, not
 * a successful recovery acknowledgement. The marked RECOVERY commit
 * is valid for application only when the separate proof is also verified. Future
 * runtime must gate application on both histories and all known markers;
 * neither an ordinary archive listing nor this class alone is an apply API. */
internal class SyncRemoteRecoveries private constructor(private val files: CloudFiles,
    val source: SyncRemoteTarget, val link: SyncEpochLink, private val authorizedAccountId: suspend () -> String) {
    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        private val fileId = Regex("[A-Za-z0-9_-]+")
        private const val MAX_FILES = 200_000
        suspend fun open(source: SyncRemoteTarget, link: SyncEpochLink, actualNamespace: String,
            files: CloudFiles, authorizedAccountId: suspend () -> String): SyncRemoteRecoveries {
            require(source.scope == link.source && source.namespace == actualNamespace && authorizedAccountId() == source.accountId) {
                "Wrong recovery account, variant or source"
            }
            return SyncRemoteRecoveries(files, source, link, authorizedAccountId)
        }
    }

    private val markerPrefix get() = "${source.prefix}${source.scope.profileId}-${source.scope.epochId}-recovery-"
    fun name(proof: SyncRecoveryProof): String {
        require(proof.linkId == link.id)
        return "$markerPrefix${proof.id}.bin"
    }
    private fun properties(id: String) = mapOf("syncRecovery" to SyncRecoveryProof.VERSION.toString(), "hash" to id)
    private suspend fun checkAccount() { require(authorizedAccountId() == source.accountId) { "Wrong recovery account" } }
    private suspend fun readProof(file: CloudFile): SyncRecoveryProof {
        require(file.id.matches(fileId) && file.name.startsWith(markerPrefix) && file.name.endsWith(".bin"))
        val id = file.name.removePrefix(markerPrefix).removeSuffix(".bin")
        require(id.matches(digest) && file.size in 1..SyncRecoveryProof.MAX_BYTES.toLong() &&
            file.properties == properties(id) && (file.checksum == null || file.checksum == id)) { "Invalid recovery proof metadata" }
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == id) { "Damaged recovery proof" }
        return SyncRecoveryProof.decode(bytes).also { require(it.linkId == link.id && it.id == id && name(it) == file.name) }
    }

    internal suspend fun proofs(required: Set<String>): List<SyncRecoveryProof> {
        require(required.size <= SyncRecoveryProof.MAX_PROOFS && required.all(digest::matches))
        val listed = files.list()
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size) { "Inconsistent recovery listing" }
        val candidates = listed.filter { it.name.startsWith(markerPrefix) }
        require(candidates.size <= SyncRecoveryProof.MAX_OBSERVATIONS &&
            candidates.map { it.name }.distinct().size <= SyncRecoveryProof.MAX_PROOFS) { "Recovery proof limit" }
        val result = linkedMapOf<String, SyncRecoveryProof>()
        for (file in candidates.sortedWith(compareBy({ it.name }, { it.id }))) {
            currentCoroutineContext().ensureActive()
            val proof = readProof(file)
            val previous = result.putIfAbsent(proof.id, proof)
            require(previous == null || previous == proof) { "Inconsistent recovery duplicate" }
        }
        require(result.keys.containsAll(required)) { "Missing previously observed recovery proof" }
        return frozen(result.values)
    }

    /** Read actual proof bytes, both verified epoch histories and originals,
     * then recheck the marker set. If it changed during observation, retry
     * later; never downgrade known completed proofs to pending. A stable
     * listing still does not establish a global lock. */
    suspend fun observe(requiredProofIds: Set<String> = emptySet(), requiredCompletedProofIds: Set<String> = emptySet(),
        requiredOld: Set<String> = emptySet(), requiredSuccessor: Set<String> = emptySet()): SyncRemoteRecoveryObservation =
        withContext(Dispatchers.IO) {
            checkAccount()
            val first = proofs(requiredProofIds + requiredCompletedProofIds)
            val epochs = SyncRemoteEpochs.open(source, source.namespace, files, authorizedAccountId)
            val observed = epochs.observe(setOf(link.id), requiredOld, requiredSuccessor)
            require(observed is SyncEpochObservation.Linked && observed.target == source && observed.transition.link == link) {
                "Checkpoint selection changed; recovery blocked"
            }
            val final = proofs(first.map { it.id }.toSet())
            require(final == first) { "Recovery markers changed during observation" }
            checkAccount()
            SyncRemoteRecoveryObservation(source, SyncRecoveryLedger.verify(observed.transition, final,
                requiredProofIds, requiredCompletedProofIds))
        }

    /** Immutable marker writer shared by the standalone and chain-aware
     * publication paths. Caller must have verified the entire proposal and
     * its earlier evidence; this is not a recovery acknowledgement. */
    internal suspend fun writePreparedProof(proof: SyncRecoveryProof, scratch: File) {
        require(proof.linkId == link.id)
        checkAccount()
        require(scratch.isDirectory || scratch.mkdirs())
        val temp = File.createTempFile("sync-recovery-", ".bin", scratch)
        try {
            temp.writeBytes(proof.encode())
            val saved = files.create(name(proof), temp, properties(proof.id))
            require(readProof(saved) == proof) { "Wrong recovery upload receipt" }
        } finally { temp.delete() }
    }

    /** Publish only an exact previously prepared candidate. A marker is
     * verified BEFORE its referencing commit is published. If another proof
     * competes, retain every proposal and stop. A verified pending marker
     * may finish its exact historical commit, retaining newer writes as
     * separate branches; never silently replace the reviewed proposal.
     * Unseen concurrent writes can still appear after any list, so the final
     * observation is evidence, never authority to mutate local data. */
    suspend fun publish(expected: SyncRecoveryPreparation.Candidate, scratch: File, original: (String) -> File,
        requiredProofIds: Set<String> = emptySet(), requiredCompletedProofIds: Set<String> = emptySet(),
        requiredOld: Set<String> = emptySet(), requiredSuccessor: Set<String> = emptySet()): SyncRemoteRecoveryObservation =
        withContext(Dispatchers.IO) {
            require(expected.proof.linkId == link.id && expected.commit.scope == link.successor &&
                expected.commit.id == expected.proof.resultId)
            val initial = observe(requiredProofIds, requiredCompletedProofIds, requiredOld, requiredSuccessor)
            val ledger = when (val status = initial.status) {
                is SyncRecoveryStatus.Competing -> return@withContext initial
                is SyncRecoveryStatus.Complete -> {
                    if (expected.proof in status.ledger.proofs) return@withContext initial
                    require(status.ledger.prepare() == expected) { "Recovery plan changed" }
                    status.ledger
                }
                is SyncRecoveryStatus.Pending -> {
                    require(status.proposal == expected) { "Pending recovery plan changed" }
                    status.ledger
                }
            }
            val oldIds = ledger.transition.oldHistory.map { it.id }.toSet()
            val nextIds = ledger.transition.successorHistory.map { it.id }.toSet()
            val known = requiredProofIds + ledger.proofs.map { it.id }
            val complete = requiredCompletedProofIds + ledger.proofs.map { it.id }
            if (initial.status is SyncRecoveryStatus.Complete) writePreparedProof(expected.proof, scratch)
            val seen = observe(known + expected.proof.id, complete, oldIds, nextIds)
            when (val status = seen.status) {
                is SyncRecoveryStatus.Competing -> return@withContext seen
                is SyncRecoveryStatus.Complete -> {
                    // Another device may already have published this exact result.
                    require(expected.proof in status.ledger.proofs) { "Missing prepared recovery" }
                    return@withContext seen
                }
                is SyncRecoveryStatus.Pending -> {
                    if (status.proposal != expected) return@withContext seen
                    val current = status.ledger.transition
                    // Complete the exact historical proposal, not a new edit
                    // calculated from changed inputs. Later branches remain
                    // in the graph and later old IDs remain uncovered. Check
                    // the entire prospective chain and graph before upload.
                    val prospective = SyncEpochTransition.verify(link, current.oldHistory,
                        current.successorHistory + expected.commit)
                    val checked = SyncRecoveryLedger.verify(prospective, status.ledger.proofs + expected.proof,
                        known + expected.proof.id, complete + expected.proof.id)
                    require(checked is SyncRecoveryStatus.Complete && expected.proof in checked.ledger.proofs)
                    checkAccount()
                    val archive = SyncRemoteArchive.open(source.copy(scope = link.successor), source.namespace, files, authorizedAccountId)
                    val publication = archive.publish(current.successorHistory + expected.commit,
                        current.successorHistory.map { it.id }.toSet(), scratch, original)
                    require(expected.commit.id in publication.verifiedLocalIds)
                    return@withContext observe(known + expected.proof.id, complete + expected.proof.id,
                        current.oldHistory.map { it.id }.toSet(), publication.commits.map { it.id }.toSet())
                }
            }
        }
}
