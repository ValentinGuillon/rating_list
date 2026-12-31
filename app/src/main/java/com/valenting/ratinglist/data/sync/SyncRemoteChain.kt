package com.valenting.ratinglist.data.sync

import com.valenting.ratinglist.data.cloud.CloudFile
import com.valenting.ratinglist.data.cloud.CloudFiles
import com.valenting.ratinglist.data.images.ImageBlobStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.UUID

/** Complete chain observation plus a SINGLE draft containing missing originals
 * from the current generation. Only the checked repository apply may install the files.
 * The caller owns the draft and must discard it even if apply is refused. */
internal data class SyncRemoteChainReceive(val observation: SyncChainObservation, val draftId: String,
    val stagedHashes: Set<String>)

/** Exact read-back evidence, NOT permission to acknowledge a local receipt or
 * apply remote content. The observed graph can still contain conflicts. */
internal data class SyncChainPublication(val observation: SyncChainObservation, val scope: SyncScope,
    val verifiedLocalIds: Set<String>)

/** Chain-aware immutable transport. Do not mix independent paginated listings
 * into one proof chain: replay a single captured metadata inventory, verify
 * actual immutable bytes and compare relevant metadata against a fresh listing
 * before returning. Even matching listings are not a transactional cloud
 * snapshot or a global lock. No enrollment, deletion or local apply is
 * authorized here. Publishing is restricted to the verified active graph
 * of the verified generation; never create a new origin implicitly. */
internal class SyncRemoteChain private constructor(private val files: CloudFiles, val origin: SyncRemoteTarget,
    private val known: SyncChainManifest?, private val authorizedAccountId: suspend () -> String) {
    companion object {
        private const val MAX_FILES = 200_000
        suspend fun open(origin: SyncRemoteTarget, actualNamespace: String, files: CloudFiles,
            known: SyncChainManifest? = null, authorizedAccountId: suspend () -> String): SyncRemoteChain {
            require(origin.namespace == actualNamespace && authorizedAccountId() == origin.accountId) { "Wrong chain account or variant" }
            require(known == null || known.origin == origin.scope) { "Wrong known chain origin" }
            return SyncRemoteChain(files, origin, known, authorizedAccountId)
        }
    }

    private suspend fun checkAccount() {
        require(authorizedAccountId() == origin.accountId) { "Wrong chain account" }
    }

    private class ReadTracker(val journal: SyncJournal, val ticket: SyncChainReadTicket) {
        suspend fun remember(listed: List<CloudFile>) = journal.noteChainInventory(ticket, listed.map { it.name })
        suspend fun verify(observation: SyncChainObservation) = journal.verifyChainRead(ticket, observation)
    }

    private suspend fun inventory(tracker: ReadTracker? = null): List<CloudFile> {
        val listed = files.list()
        if (tracker != null) {
            checkAccount()
            // Once received from the authorized account, retain the names
            // even if the caller cancels or the subsequent replay fails.
            withContext(NonCancellable) { tracker.remember(listed) }
        }
        require(listed.size <= MAX_FILES && listed.map { it.id }.distinct().size == listed.size) { "Inconsistent chain listing" }
        return frozen(listed.map { it.copy(properties = it.properties.toMap()) })
    }

    /** Actual reads still go through CloudFiles; only the metadata listing is
     * frozen, and no new files may be accessed through this read-only adapter. */
    private class Captured(private val remote: CloudFiles, val entries: List<CloudFile>) : CloudFiles {
        private val ids = entries.map { it.id }.toSet()
        override val retiredImageHashes = remote.retiredImageHashes.toSet()
        override suspend fun list() = entries
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T {
            require(id in ids)
            return remote.read(id, read)
        }
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile =
            error("Read-only synchronization observation")
        override suspend fun delete(id: String): Unit = error("Read-only synchronization observation")
    }

    private suspend fun archive(captured: Captured, scope: SyncScope): SyncRemoteArchive =
        SyncRemoteArchive.open(origin.copy(scope = scope), origin.namespace, captured, authorizedAccountId)

    private suspend fun replay(captured: Captured): SyncEpochChain {
        // The authority provides only the active generation's logical records.
        // Do not accept orphan epochs, old checkpoints/recovery markers or
        // reserved unknown records even if a valid current root is present.
        val prefix = "${origin.prefix}${origin.scope.profileId}-"
        require(captured.entries.none { it.name.startsWith(prefix) && !it.name.startsWith(origin.commitPrefix) }) {
            "Unsupported or orphan synchronization record"
        }
        val history = archive(captured, origin.scope).inspectChainCommits(known?.ids.orEmpty())
        return SyncEpochChain.verify(origin.scope, history)
    }

    private suspend fun requireUnchanged(captured: Captured, chain: SyncEpochChain, tracker: ReadTracker? = null) {
        // Include every reserved record for this profile; unrelated profiles
        // cannot make the active observation stale.
        val profilePrefix = "${origin.prefix}${origin.scope.profileId}-"
        val imageNames = chain.requiredImageHashes.map(origin::imageName).toSet()
        fun relevant(entries: List<CloudFile>) = entries.filter {
            it.name.startsWith(profilePrefix) || it.name in imageNames
        }.associateBy { it.id }
        require(relevant(captured.entries) == relevant(inventory(tracker)) &&
            captured.retiredImageHashes.intersect(chain.requiredImageHashes) ==
            files.retiredImageHashes.intersect(chain.requiredImageHashes)) { "Chain listing changed during observation" }
        checkAccount()
    }

    suspend fun observe(): SyncChainObservation = observe(null)

    /** The future runtime must use the tracked read before application,
     * even after a successful publication. An earlier untracked receipt
     * cannot bypass a tracked attempt which failed or saw new evidence. */
    suspend fun observeDurably(journal: SyncJournal, expected: SyncEnrollmentRow): SyncChainObservation =
        observe(ReadTracker(journal, journal.beginChainRead(expected, origin)))

    private suspend fun observe(tracker: ReadTracker?): SyncChainObservation = withContext(Dispatchers.IO) {
        checkAccount()
        val captured = Captured(files, inventory(tracker))
        val chain = replay(captured)
        val omitted = archive(captured, origin.scope).verifyChainImages(chain)
        requireUnchanged(captured, chain, tracker)
        val observation = SyncChainObservation(origin, chain, omittedImages = omitted)
        if (tracker == null) observation else tracker.verify(observation)
    }

    /** For future runtime publication/recovery operations, retain evidence
     * from *all* nested archive listings and successful create responses.
     * Results of this scope are not apply observations: obtain a fresh
     * receiveDurably/observeDurably afterwards. The wrapper is unusable once
     * the scope exits and never permits a delete. */
    suspend fun <T> exchangeDurably(journal: SyncJournal, expected: SyncEnrollmentRow,
        operation: suspend (SyncRemoteChain) -> T): T {
        val tracker = ReadTracker(journal, journal.beginChainRead(expected, origin))
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val trackedFiles = object : CloudFiles {
            override val retiredImageHashes get() = files.retiredImageHashes
            private fun requireOpen() { check(open.get()) { "Closed synchronization exchange" } }
            override suspend fun list(): List<CloudFile> {
                requireOpen()
                checkAccount()
                val listed = files.list()
                checkAccount()
                withContext(NonCancellable) { tracker.remember(listed) }
                return listed
            }
            override suspend fun <R> read(id: String, read: (InputStream) -> R): R {
                requireOpen()
                return files.read(id, read)
            }
            override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
                requireOpen()
                checkAccount()
                val result = files.create(name, file, properties)
                checkAccount()
                withContext(NonCancellable) { tracker.remember(listOf(result)) }
                return result
            }
            override suspend fun delete(id: String): Unit = error("Synchronization exchange never deletes")
        }
        try {
            checkAccount()
            return operation(SyncRemoteChain(trackedFiles, origin, known, authorizedAccountId))
        } finally { open.set(false) }
    }

    /** Every write remains append-only and account-bound. There is no
     * distributed lock, and the final full observation must still succeed. */
    private val appendOnly = object : CloudFiles {
        override val retiredImageHashes get() = files.retiredImageHashes
        override suspend fun list() = files.list()
        override suspend fun <T> read(id: String, read: (InputStream) -> T): T = files.read(id, read)
        override suspend fun create(name: String, file: File, properties: Map<String, String>): CloudFile {
            checkAccount()
            return files.create(name, file, properties)
        }
        override suspend fun delete(id: String): Unit = error("Synchronization publication never deletes")
    }

    private suspend fun writer(scope: SyncScope) =
        SyncRemoteArchive.open(origin.copy(scope = scope), origin.namespace, appendOnly, authorizedAccountId)

    private suspend fun current(): Pair<Captured, SyncEpochChain> {
        checkAccount()
        val captured = Captured(files, inventory())
        val chain = replay(captured)
        archive(captured, origin.scope).verifyChainImages(chain)
        requireUnchanged(captured, chain)
        return captured to chain
    }

    /** Only the explicit first-device workflow may publish an origin root.
     * A nonempty reserved profile namespace is NEVER treated as a fresh
     * profile; retry must find the same root in a verified complete chain. */
    suspend fun publishInitial(root: SyncCommit, mayCreate: Boolean, scratch: File,
        original: (String) -> File) = withContext(Dispatchers.IO) {
        require(root.scope == origin.scope && root.kind == SyncCommitKind.ROOT && known == null)
        checkAccount()
        val captured = Captured(files, inventory())
        val profilePrefix = "${origin.prefix}${origin.scope.profileId}-"
        if (captured.entries.any { it.name.startsWith(profilePrefix) }) {
            val chain = replay(captured)
            require(chain.activeHistory.any { it == root }) { "Different shared profile origin" }
            archive(captured, origin.scope).verifyChainImages(chain)
            requireUnchanged(captured, chain)
        } else {
            require(mayCreate) { "Missing previously observed shared history" }
            val candidate = SyncEpochChain.verify(origin.scope, listOf(root))
            requireUnchanged(captured, candidate)
            writer(origin.scope).publish(listOf(root), emptySet(), scratch, original)
            val final = current().second
            require(final.activeHistory.any { it == root }) { "Missing published origin" }
        }
        Unit
    }

    /** Publish the exact captured local active history, not a new edit or a
     * new origin. Validate the union against the complete known chain before
     * the first write. A generation transition is never an ordinary publication. */
    suspend fun publishActive(scope: SyncScope, local: Collection<SyncCommit>, verifiedIds: Set<String>,
        scratch: File, original: (String) -> File): SyncChainPublication =
        publishActive(scope, local, verifiedIds, scratch, null, original)

    suspend fun publishActive(scope: SyncScope, local: Collection<SyncCommit>, verifiedIds: Set<String>,
        scratch: File, expectedAuthorityHistory: String?, original: (String) -> File): SyncChainPublication = withContext(Dispatchers.IO) {
        val (captured, before) = current()
        if (expectedAuthorityHistory != null && syncManifestHash(before) != expectedAuthorityHistory) throw SyncAuthorityBlocked()
        require(before.activeScope == scope) { "Local epoch is no longer active" }
        require(local.isNotEmpty() && SyncHistory.plan(scope, local, verifiedIds) !is SyncPlan.Blocked)
        val remote = before.activeHistory.associateBy { it.id }
        require(remote.keys.containsAll(verifiedIds)) { "Missing verified local history" }
        require(local.all { commit -> remote[commit.id]?.let { it == commit } ?:
            (commit.kind != SyncCommitKind.ROOT) }) {
            "Unverified root or inconsistent commit"
        }
        val proposed = before.withActiveHistory(before.activeHistory + local)
        archive(captured, origin.scope).preflightChainPublication(before, proposed, original)
        requireUnchanged(captured, proposed)
        val published = writer(scope).publish(local, remote.keys, scratch, original)
        val (finalInventory, final) = current()
        final.requireExtends(before)
        require(final.activeScope == scope) { "Epoch changed during publication; recovery required" }
        val observed = final.activeHistory.associateBy { it.id }
        require((published.commits + local).all { observed[it.id] == it }) { "Missing published history" }
        val finalNames = finalInventory.entries.map { it.name }.toSet()
        val absentRetired = finalInventory.retiredImageHashes.filterTo(mutableSetOf()) { hash -> origin.imageName(hash) !in finalNames }
        SyncChainPublication(SyncChainObservation(origin, final, omittedImages = final.omittedOriginals(absentRetired)), scope, published.verifiedLocalIds)
    }

    /** Explicit join discovery. A null result is only a double-checked empty
     * reserved profile namespace, not proof of global absence. Competing
     * starts are still checked by publishInitial and the first tracked read.
     * The repository may enroll an empty device or an exactly matching profile. */
    suspend fun receiveForJoin(store: ImageBlobStore): SyncRemoteChainReceive? = withContext(Dispatchers.IO) {
        require(known == null)
        checkAccount()
        val captured = Captured(files, inventory())
        val prefix = "${origin.prefix}${origin.scope.profileId}-"
        if (captured.entries.none { it.name.startsWith(prefix) }) {
            require(inventory().none { it.name.startsWith(prefix) }) { "Shared profile appeared during discovery" }
            checkAccount()
            return@withContext null
        }
        val chain = replay(captured)
        val fence = SyncChainReadFence.begin(origin.scope, UUID.randomUUID().toString())
            .remember(origin, captured.entries.map { it.name })
        fence.requireCovered(origin, chain, fence.readId)
        val draft = UUID.randomUUID().toString()
        try {
            val staged = archive(captured, origin.scope).stageChainImages(chain, store, draft)
            requireUnchanged(captured, chain)
            SyncRemoteChainReceive(SyncChainObservation(origin, chain, omittedImages = staged.omitted), draft, staged.staged)
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { store.discard(draft) }
            throw e
        }
    }

    suspend fun receiveDurably(journal: SyncJournal, expected: SyncEnrollmentRow, store: ImageBlobStore): SyncRemoteChainReceive =
        receive(store, ReadTracker(journal, journal.beginChainRead(expected, origin)))

    private suspend fun receive(store: ImageBlobStore, tracker: ReadTracker): SyncRemoteChainReceive {
        val draft = UUID.randomUUID().toString()
        try {
            return withContext(Dispatchers.IO) {
                checkAccount()
                val captured = Captured(files, inventory(tracker))
                val chain = replay(captured)
                val staged = archive(captured, origin.scope).stageChainImages(chain, store, draft)
                requireUnchanged(captured, chain, tracker)
                val observation = SyncChainObservation(origin, chain, omittedImages = staged.omitted)
                SyncRemoteChainReceive(tracker.verify(observation), draft, staged.staged)
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { store.discard(draft) }
            throw e
        }
    }
}
