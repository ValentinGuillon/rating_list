package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.backup.BackupLimits
import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.cloud.sha256
import com.valenting.ratinglist.data.cloud.readBounded
import com.valenting.ratinglist.data.images.ImageBlobStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.Collections
import java.util.PriorityQueue
import java.util.UUID

/** Stable account identity and actual app variant, not a backup lineage guess.
 * Account IDs are never included in the remote names or commit payloads. */
internal data class SyncRemoteTarget(val accountId: String, val namespace: String, val scope: SyncScope) {
    init {
        require(accountId.isNotBlank() && accountId.length <= 1024)
        require(namespace in listOf("debug", "release"))
    }
    val prefix get() = "rating-list-sync-$namespace-"
    val commitPrefix get() = "${prefix}${scope.profileId}-${scope.epochId}-commit-"
    fun commitName(id: String) = "$commitPrefix$id.bin"
    fun imageName(hash: String) = "${prefix}image-$hash"
    // Proposals are not causal records. Keep them outside the reserved
    // profile commit/link/proof prefix used by the durable read fence.
    val staleProposalPrefix get() = "${prefix}stale-proposal-${scope.profileId}-${scope.epochId}-"
    fun staleProposalName(id: String) = "$staleProposalPrefix$id.bin"
    // Archival copies are not causal records or proof of a new generation.
    val historyArchivePrefix get() = "${prefix}history-archive-${scope.profileId}-${scope.epochId}-"
    fun historyArchiveName(id: String) = "$historyArchivePrefix$id.bin"
    val staleAcceptancePrefix get() = "${prefix}${scope.profileId}-${scope.epochId}-stale-acceptance-"
    fun staleAcceptanceName(id: String) = "$staleAcceptancePrefix$id.bin"
}

/** A verified observation, not an instruction to apply or acknowledge it.
 * The future caller must verify the exact enrollment/account generation and
 * current local head, install staged images, and transact the journal changes.
 * A draft is exclusively owned by this observation; discard it after use. */
internal class SyncRemoteObservation internal constructor(val target: SyncRemoteTarget,
    val commits: List<SyncCommit>, val draftId: String, val stagedHashes: Set<String>)

/** Read-back proof for a particular account/epoch and exact submitted commits.
 * It is NOT a staged observation: newly visible remote alternatives still need
 * receive() and the checked local transaction before being applied. */
internal class SyncRemotePublication internal constructor(val target: SyncRemoteTarget,
    val commits: List<SyncCommit>, val verifiedLocalIds: Set<String>)

internal class SyncRemoteHistoryBlocked(val reason: SyncBlock) : IllegalStateException("Remote sync history blocked: $reason")

/** Append-only private Drive exchange. No update, delete, backup receipt,
 * automatic enrollment, local mutation or epoch-selection API here. A listing
 * is an observation, NOT a global lock: undiscovered concurrent writes remain
 * separate immutable commits and can be seen by the next exchange. */
internal class SyncRemoteArchive private constructor(private val files: CloudFiles, val target: SyncRemoteTarget) {
    companion object {
        // Same conservative prototype limits as the journal. Physical wire
        // observations include duplicates, unlike the journal's deduped storage.
        private const val MAX_WIRE_HISTORY = 64L * 1024 * 1024
        private const val MAX_LOGICAL_BYTES = 128L * 1024 * 1024
        private const val MAX_LOGICAL_ROWS = 1_000_000L
        private const val MAX_FILES = 200_000
        private val digest = Regex("[0-9a-f]{64}")
        private val fileId = Regex("[A-Za-z0-9_-]+")

        suspend fun open(target: SyncRemoteTarget, actualNamespace: String, files: CloudFiles,
            authorizedAccountId: suspend () -> String): SyncRemoteArchive {
            require(target.namespace == actualNamespace) { "Wrong synchronization variant" }
            require(authorizedAccountId() == target.accountId) { "Wrong synchronization account" }
            return SyncRemoteArchive(files, target)
        }
    }

    private data class Inventory(val commits: List<SyncCommit>, val byName: Map<String, List<CloudFile>>, val wireBytes: Long,
        val fileCount: Int = byName.values.sumOf { it.size })
    private class LogicalBudget {
        private val hashes = mutableSetOf<String>()
        private var bytes = 0L
        private var rows = 0L
        fun add(content: SyncContent) {
            if (!hashes.add(content.fingerprint)) return
            val size = SyncContentCodec.encodedSize(content)
            val count = content.collections.sumOf { 1L + it.fields.size + it.cards.size + it.choiceOptions.size + it.values.size }
            require(size <= MAX_LOGICAL_BYTES - bytes && count <= MAX_LOGICAL_ROWS - rows) { "Remote sync reconstruction limit" }
            bytes += size; rows += count
        }
    }

    private fun properties(hash: String) = mapOf("syncWire" to SyncWireCommit.VERSION.toString(), "hash" to hash)
    private fun checkedFile(file: CloudFile, name: String, max: Long): String {
        val hash = requireNotNull(file.properties["hash"])
        require(file.id.matches(fileId) && file.name == name && file.size in 1..max && digest.matches(hash) &&
            file.properties == properties(hash) && (file.checksum == null || file.checksum == hash)) { "Invalid synchronization file metadata" }
        return hash
    }
    private fun commitId(name: String): String {
        require(name.startsWith(target.commitPrefix) && name.endsWith(".bin"))
        return name.removePrefix(target.commitPrefix).removeSuffix(".bin").also { require(digest.matches(it)) }
    }
    private suspend fun readCommit(file: CloudFile): ByteArray {
        val hash = checkedFile(file, target.commitName(commitId(file.name)), SyncWireCommit.MAX_BYTES.toLong())
        val bytes = files.read(file.id) { it.readBounded(file.size) }
        require(bytes.size.toLong() == file.size && syncBytesHash(bytes) == hash) { "Damaged remote synchronization commit" }
        return bytes
    }
    private fun validateHistory(commits: Collection<SyncCommit>, required: Set<String> = emptySet()) {
        if (commits.isEmpty() && required.isEmpty()) return // NOT evidence that it is safe to create a profile.
        val plan = SyncHistory.plan(target.scope, commits, required)
        if (plan is SyncPlan.Blocked) throw SyncRemoteHistoryBlocked(plan.reason)
    }

    private suspend fun inventory(required: Set<String>): Inventory {
        val listed = files.list()
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size) { "Inconsistent synchronization listing" }
        val byName = listed.filter { it.name.startsWith(target.prefix) }.groupBy { it.name }
        val records = byName.filterKeys { it.startsWith(target.commitPrefix) }
        require(records.size <= SyncGraph.MAX_COMMITS && records.values.sumOf { it.size.toLong() } <= SyncGraph.MAX_OBSERVATIONS)
        var wireBytes = 0L
        for ((name, candidates) in records) {
            commitId(name)
            for (file in candidates) {
                checkedFile(file, name, SyncWireCommit.MAX_BYTES.toLong())
                require(file.size <= MAX_WIRE_HISTORY - wireBytes) { "Remote sync wire limit" }
                wireBytes += file.size
            }
        }
        val parsed = mutableMapOf<String, SyncWireCommit.Record>()
        var edges = 0L
        for ((name, candidates) in records.toSortedMap()) {
            currentCoroutineContext().ensureActive()
            val id = commitId(name)
            // Names are not unique on Drive. Verify all physical candidates;
            // an inconsistent duplicate is not allowed to hide behind a good one.
            var canonical: ByteArray? = null
            for (file in candidates.sortedBy { it.id }) {
                val bytes = readCommit(file)
                val previous = canonical
                require(previous == null || previous.contentEquals(bytes)) { "Inconsistent duplicate synchronization commit" }
                if (previous == null) canonical = bytes
            }
            val record = SyncWireCommit.parse(requireNotNull(canonical))
            require(record.scope == target.scope) { "Wrong remote synchronization scope" }
            edges += record.parents.size
            require(edges <= SyncGraph.MAX_EDGES)
            parsed[id] = record
        }
        if (!parsed.keys.containsAll(required) || parsed.values.any { !parsed.keys.containsAll(it.parents) })
            throw SyncRemoteHistoryBlocked(SyncBlock.MISSING_HISTORY)
        val remaining = parsed.mapValues { it.value.parents.size }.toMutableMap()
        val children = mutableMapOf<String, MutableList<String>>()
        for ((id, record) in parsed) for (parent in record.parents) children.getOrPut(parent) { mutableListOf() }.add(id)
        val ready = PriorityQueue<String>().apply { addAll(remaining.filterValues { it == 0 }.keys) }
        val known = linkedMapOf<String, SyncCommit>()
        val budget = LogicalBudget()
        val contents = mutableMapOf<String, SyncContent>()
        while (ready.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val id = ready.remove()
            val decoded = parsed.remove(id)!!.materialize(id, known)
            budget.add(decoded.content)
            val previous = contents.putIfAbsent(decoded.content.fingerprint, decoded.content)
            require(previous == null || previous == decoded.content) { "Inconsistent remote content identity" }
            known[id] = if (previous == null) decoded else SyncCommit.create(decoded.scope, decoded.parents,
                previous, decoded.kind, decoded.resolutionOf)
            for (child in children[id].orEmpty()) {
                val count = remaining.getValue(child) - 1
                remaining[child] = count
                if (count == 0) ready.add(child)
            }
        }
        if (parsed.isNotEmpty()) throw SyncRemoteHistoryBlocked(SyncBlock.INVALID_GRAPH)
        validateHistory(known.values, required)
        return Inventory(frozen(known.values), byName, wireBytes, listed.size)
    }

    private fun imageHashes(commits: Collection<SyncCommit>): Set<String> = buildSet {
        for (commit in commits) {
            addAll(commit.content.imageHashes)
            BackupLimits.checkImageCount(size)
        }
    }
    private fun imageFiles(inventory: Inventory, hash: String): List<CloudFile> {
        require(digest.matches(hash))
        val name = target.imageName(hash)
        val candidates = inventory.byName[name].orEmpty().sortedBy { it.id }
        for (file in candidates) require(checkedFile(file, name, ImageBlobStore.MAX_IMAGE_BYTES) == hash)
        require(candidates.map { it.size }.distinct().size <= 1) { "Inconsistent remote image size" }
        return candidates
    }
    /** The Drive SHA is computed by the service, not an app property. If
     * unavailable, read and hash the exact byte count before reusing a blob. */
    private suspend fun verifyRemoteImage(file: CloudFile, hash: String) {
        if (file.checksum == null) require(files.read(file.id) { sha256(it, file.size) } == hash) { "Damaged remote original" }
    }
    private fun localImage(file: File, hash: String): Long {
        require(file.isFile && file.length() in 1..ImageBlobStore.MAX_IMAGE_BYTES && sha256(file) == hash) { "Missing or damaged local original" }
        return file.length()
    }
    private suspend fun stage(file: CloudFile, hash: String, store: ImageBlobStore, draft: String) {
        files.read(file.id) { raw ->
            var remaining = file.size
            val bounded = object : InputStream() {
                override fun read(): Int = raw.read().also { if (it >= 0) { remaining--; require(remaining >= 0) } }
                override fun read(b: ByteArray, off: Int, len: Int): Int = raw.read(b, off, len).also {
                    if (it > 0) { remaining -= it; require(remaining >= 0) }
                }
            }
            require(store.stage(draft, bounded, hash) == hash && remaining == 0L) { "Incomplete remote original" }
        }
    }

    /** Verified immutable history without image installation or staging. Used
     * to prove a checkpoint link; still reads missing service checksums and
     * rejects missing/corrupt historical originals. Not a local receipt. */
    suspend fun inspect(requiredRemoteIds: Set<String>): List<SyncCommit> = withContext(Dispatchers.IO) {
        val observed = inventory(requiredRemoteIds)
        verifyImages(observed)
        observed.commits
    }

    private suspend fun verifyImages(inventory: Inventory, extraBytes: Long = 0) {
        val budget = BackupLimits.contentBudget()
        budget.add(extraBytes)
        for (hash in imageHashes(inventory.commits)) {
            currentCoroutineContext().ensureActive()
            val candidates = imageFiles(inventory, hash)
            require(candidates.isNotEmpty()) { "Missing remote original" }
            budget.add(candidates.first().size)
            candidates.forEach { verifyRemoteImage(it, hash) }
        }
    }

    /** Commit-only read for the chain verifier. Never an apply receipt: all
     * historical originals must also be verified across the complete chain. */
    internal suspend fun inspectChainCommits(required: Set<String>): List<SyncCommit> =
        withContext(Dispatchers.IO) { inventory(required).commits }

    private suspend fun chainInventory(chain: SyncEpochChain): Inventory {
        require(chain.origin == target.scope)
        val listed = files.list()
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size)
        return Inventory(chain.retainedHistories.flatten(), listed.filter { it.name.startsWith(target.prefix) }.groupBy { it.name }, 0, listed.size)
    }

    /** Check the UNION of required originals, not a separate image budget
     * for each epoch. Only an already verified complete chain is accepted. */
    internal suspend fun verifyChainImages(chain: SyncEpochChain) = withContext(Dispatchers.IO) {
        verifyImages(chainInventory(chain), chain.staleAcceptances.sumOf { it.packet.byteSize.toLong() })
    }

    /** Preflight the union of ALL historical and proposed images before any
     * publication. An already committed remote original may not be treated
     * as a fresh missing upload. New originals come from a stable capture. */
    internal suspend fun preflightChainPublication(before: SyncEpochChain, proposed: SyncEpochChain,
        original: (String) -> File) = withContext(Dispatchers.IO) {
        proposed.requireExtends(before)
        val inventory = chainInventory(proposed)
        val existing = before.requiredImageHashes
        val budget = BackupLimits.contentBudget()
        budget.add(proposed.staleAcceptances.sumOf { it.packet.byteSize.toLong() })
        for (hash in imageHashes(inventory.commits).sorted()) {
            currentCoroutineContext().ensureActive()
            val candidates = imageFiles(inventory, hash)
            if (candidates.isEmpty()) {
                require(hash !in existing) { "Missing original of a committed remote state" }
                budget.add(localImage(original(hash), hash))
            } else {
                budget.add(candidates.first().size)
                candidates.forEach { verifyRemoteImage(it, hash) }
            }
        }
    }

    /** Before a marker-first recovery, prove the exact missing result fits
     * the captured physical history as well as the logical graph. The later
     * actual upload repeats these checks; a racing writer can still consume
     * the remaining capacity, so this is not a reservation. */
    internal suspend fun preflightRecoveryResult(result: SyncCommit, history: List<SyncCommit>) = withContext(Dispatchers.IO) {
        require(result.scope == target.scope && result.kind == SyncCommitKind.RECOVERY && history.none { it.id == result.id })
        val observed = inventory(history.map { it.id }.toSet())
        require(observed.commits.toSet() == history.toSet()) { "Recovery result history changed" }
        val all = history + result
        validateHistory(all)
        val budget = LogicalBudget()
        all.forEach { budget.add(it.content) }
        val physical = observed.byName.filterKeys { it.startsWith(target.commitPrefix) }.values.sumOf { it.size.toLong() }
        require(physical < SyncGraph.MAX_OBSERVATIONS) { "Remote sync observation limit" }
        val bytes = SyncWireCommit.encode(result, all.associateBy { it.id })
        require(bytes.size <= MAX_WIRE_HISTORY - observed.wireBytes) { "Remote sync wire limit" }
    }

    internal suspend fun stageChainImages(chain: SyncEpochChain, store: ImageBlobStore, draft: String): Set<String> =
        withContext(Dispatchers.IO) { stageImages(chainInventory(chain), store, draft, extraBytes = chain.staleAcceptances.sumOf { it.packet.byteSize.toLong() }) }

    /** Exact packet image union, including originals no longer in the
     * proposed result. A packet is not an edit or a retention receipt.
     * Validate the entire union and capacity before uploading any originals. */
    internal suspend fun prepareStaleImages(chain: SyncEpochChain, packet: SyncStaleRecoveryPackage,
        reserveFiles: Int, original: (String) -> File, upload: Boolean) = withContext(Dispatchers.IO) {
        require(reserveFiles in 0..1 && packet.requiredImageHashes.containsAll(chain.requiredImageHashes))
        val observed = chainInventory(chain)
        val existing = chain.requiredImageHashes
        val budget = BackupLimits.contentBudget()
        budget.add(chain.staleAcceptances.sumOf { it.packet.byteSize.toLong() } + packet.byteSize.toLong())
        BackupLimits.checkImageCount(packet.requiredImageHashes.size)
        val missing = linkedMapOf<String, Pair<File, Long>>()
        for (hash in packet.requiredImageHashes.sorted()) {
            currentCoroutineContext().ensureActive()
            val candidates = imageFiles(observed, hash)
            if (candidates.isEmpty()) {
                require(hash !in existing) { "Missing original of a committed remote state" }
                val file = original(hash)
                val size = localImage(file, hash)
                budget.add(size)
                missing[hash] = file to size
            } else {
                budget.add(candidates.first().size)
                candidates.forEach { verifyRemoteImage(it, hash) }
            }
        }
        require(observed.fileCount.toLong() + missing.size + reserveFiles <= MAX_FILES) { "Remote proposal file limit" }
        if (upload) for ((hash, pair) in missing) {
            currentCoroutineContext().ensureActive()
            val (file, size) = pair
            require(localImage(file, hash) == size)
            val name = target.imageName(hash)
            val saved = files.create(name, file, properties(hash))
            require(checkedFile(saved, name, ImageBlobStore.MAX_IMAGE_BYTES) == hash && saved.size == size)
            verifyRemoteImage(saved, hash)
        }
    }

    internal suspend fun stageStaleImages(chain: SyncEpochChain, packet: SyncStaleRecoveryPackage,
        store: ImageBlobStore, draft: String): Set<String> = withContext(Dispatchers.IO) {
        stageImages(chainInventory(chain), store, draft, packet.requiredImageHashes, chain.staleAcceptances.sumOf { it.packet.byteSize.toLong() } + packet.byteSize.toLong())
    }

    private suspend fun stageImages(observed: Inventory, store: ImageBlobStore, draft: String,
        hashes: Set<String> = imageHashes(observed.commits), extraBytes: Long = 0): Set<String> {
        BackupLimits.checkImageCount(hashes.size)
        val images = hashes.sorted().associateWith { hash ->
            imageFiles(observed, hash).also { require(it.isNotEmpty()) { "Missing remote original" } }
        }
        val budget = BackupLimits.contentBudget()
        budget.add(extraBytes)
        images.values.forEach { budget.add(it.first().size) }
        val staged = linkedSetOf<String>()
        for ((hash, candidates) in images) {
            currentCoroutineContext().ensureActive()
            val present = store.exclusive {
                try { store.retainOriginalInDraft(draft, hash) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
            if (present == null) {
                stage(candidates.first(), hash, store, draft)
                staged += hash
            } else require(present == candidates.first().size) { "Remote original size mismatch" }
            // The staged first candidate was already verified by bytes.
            for (file in if (present != null) candidates else candidates.drop(1)) verifyRemoteImage(file, hash)
        }
        return Collections.unmodifiableSet(staged)
    }

    /** Read actual wire bytes and verify all historical image references. Reuse
     * valid local originals via draft-owned links/copies; download only
     * missing/damaged originals (a server
     * without a checksum may require a read-back hash of an existing blob).
     * Never install into the live store or modify the database here. */
    suspend fun receive(requiredRemoteIds: Set<String>, store: ImageBlobStore): SyncRemoteObservation {
        val draft = UUID.randomUUID().toString()
        try {
            return withContext(Dispatchers.IO) {
                val observed = inventory(requiredRemoteIds)
                SyncRemoteObservation(target, observed.commits, draft, stageImages(observed, store, draft))
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { store.discard(draft) }
            throw e
        }
    }

    /** Publish only an already validated local history. The caller must pass
     * all previously verified remote IDs, and a stable private capture of the
     * required originals, not mutable paths/SAF URIs. This isolated prototype
     * does not authorize creation/join of an epoch; that is a separate protocol.
     * A failed/lost response leaves immutable objects for a retry, never a
     * successful receipt. No new commit is invented by transport. */
    suspend fun publish(local: Collection<SyncCommit>, requiredRemoteIds: Set<String>, scratch: File,
        original: (String) -> File): SyncRemotePublication = withContext(Dispatchers.IO) {
        require(local.isNotEmpty())
        validateHistory(local)
        val observed = inventory(requiredRemoteIds)
        val combined = observed.commits + local
        validateHistory(combined, requiredRemoteIds)
        val all = combined.associateBy { it.id }
        val logical = LogicalBudget()
        all.values.forEach { logical.add(it.content) }
        val knownRemote = observed.commits.map { it.id }.toSet()
        val newCommits = requireNotNull(SyncGraph.build(all)).commits.filter { it.id !in knownRemote }
        // Recheck physical capacity at the actual writer, not only the
        // earlier marker preflight. Another device may have filled the
        // remaining slots. This is still not a distributed reservation.
        val physical = observed.byName.filterKeys { it.startsWith(target.commitPrefix) }.values.sumOf { it.size.toLong() }
        require(newCommits.size.toLong() <= SyncGraph.MAX_OBSERVATIONS - physical) { "Remote sync observation limit" }
        var totalWire = observed.wireBytes
        // Preflight exact payload and image budgets before the first create.
        val wires = newCommits.associateWith { commit ->
            currentCoroutineContext().ensureActive()
            SyncWireCommit.encode(commit, all).also {
                require(it.size <= MAX_WIRE_HISTORY - totalWire) { "Remote sync wire limit" }
                totalWire += it.size
            }
        }
        val existing = imageHashes(observed.commits)
        val images = imageHashes(all.values).sorted()
        val missing = linkedMapOf<String, File>()
        val sizes = linkedMapOf<String, Long>()
        val budget = BackupLimits.contentBudget()
        for (hash in images) {
            currentCoroutineContext().ensureActive()
            val candidates = imageFiles(observed, hash)
            val size = if (candidates.isEmpty()) {
                require(hash !in existing) { "Missing original of a committed remote state" }
                val file = original(hash)
                localImage(file, hash).also { missing[hash] = file }
            } else {
                candidates.forEach { verifyRemoteImage(it, hash) }
                candidates.first().size
            }
            budget.add(size)
            sizes[hash] = size
        }
        require(observed.fileCount.toLong() + missing.size + newCommits.size <= MAX_FILES) { "Remote sync file limit" }
        require(scratch.isDirectory || scratch.mkdirs())
        for ((hash, file) in missing) {
            currentCoroutineContext().ensureActive()
            val name = target.imageName(hash)
            require(localImage(file, hash) == sizes.getValue(hash))
            val saved = files.create(name, file, properties(hash))
            require(checkedFile(saved, name, ImageBlobStore.MAX_IMAGE_BYTES) == hash && saved.size == sizes.getValue(hash))
            verifyRemoteImage(saved, hash)
        }
        for ((commit, bytes) in wires) {
            currentCoroutineContext().ensureActive()
            val name = target.commitName(commit.id)
            val temp = File.createTempFile("sync-wire-", ".bin", scratch)
            try {
                temp.writeBytes(bytes)
                val saved = files.create(name, temp, properties(syncBytesHash(bytes)))
                require(saved.name == name && readCommit(saved).contentEquals(bytes)) { "Wrong synchronization upload receipt" }
            } finally { temp.delete() }
        }
        // A successful HTTP response alone is not a receipt. Re-list, verify
        // all observed/published commits and their original dependencies. A
        // newly visible concurrent branch remains an independent alternative.
        val final = inventory(all.keys)
        validateHistory(final.commits + local, all.keys)
        verifyImages(final)
        SyncRemotePublication(target, final.commits, Collections.unmodifiableSet(local.map { it.id }.toSet()))
    }
}
