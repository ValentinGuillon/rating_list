package com.valenting.ratinglist.data.cloud

import android.content.Context
import android.util.AtomicFile
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.common.api.ApiException
import com.valenting.ratinglist.data.backup.BackupSizeLimitExceeded
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.sync.SyncManualSession
import com.valenting.ratinglist.data.sync.SyncPublicationAuthority
import com.valenting.ratinglist.data.sync.SyncAuthorityCache
import com.valenting.ratinglist.data.sync.syncSlotPrefix
import com.valenting.ratinglist.data.sync.syncBytesHash
import com.valenting.ratinglist.data.sync.SyncJournal
import com.valenting.ratinglist.data.sync.SyncDeviceRegistry
import com.valenting.ratinglist.data.sync.deviceRegistryPrefix
import com.valenting.ratinglist.data.sync.SyncImportOffer
import com.valenting.ratinglist.data.sync.SyncImportNotCurrent
import com.valenting.ratinglist.data.sync.discoverManualSharedProfile
import com.valenting.ratinglist.data.sync.SyncManualResult
import com.valenting.ratinglist.data.sync.SyncManualReport
import com.valenting.ratinglist.data.sync.SyncJoinOffer
import com.valenting.ratinglist.data.sync.SyncJournalStale
import com.valenting.ratinglist.data.sync.SyncResolutionReview
import com.valenting.ratinglist.data.sync.SyncResolutionRequest
import com.valenting.ratinglist.data.sync.SyncResolutionInvalid
import com.valenting.ratinglist.data.sync.SyncEditorOpen
import com.valenting.ratinglist.data.sync.reviewResolution
import com.valenting.ratinglist.data.sync.SyncEditorGate
import com.valenting.ratinglist.data.sync.SyncRemoteHistoryBlocked
import com.valenting.ratinglist.data.sync.SyncJournalBlocked
import com.valenting.ratinglist.data.sync.SyncEncodingLimit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class CloudPhase { IDLE, QUEUED, BUSY, RETRY, AUTH_REQUIRED, SIZE_LIMIT }

internal data class CloudImportReview(val generation: String, val offer: SyncImportOffer)

/** WorkManager is a durable trigger, not a second source of profile data.
 * Workers always check the current link and head before any upload. */
internal class CloudRuntime private constructor(private val context: Context) {
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imageStore = AndroidImageStorage.get(context)
    private val db = RatingListDatabase.get(context)
    private val repository = CollectionRepository(db, images = imageStore)
    private val journal = SyncJournal(db)
    private val editorGate = SyncEditorGate.forDatabase(db)
    private val foreground = MutableStateFlow(false)
    val syncEnrollment = db.syncJournalDao().observeEnrollment()
    private val settingsFile = AtomicFile(File(context.noBackupFilesDir, "drive-link.json"))
    val namespace = if (context.packageName.endsWith(".debug")) "debug" else "release"
    private val syncPrefix = "rating-list-sync-$namespace-"
    private val deviceMemory by lazy { SyncDeviceLocalMemory(File(context.noBackupFilesDir, "sync-device-registry")) }
    private val _link = MutableStateFlow(readLink())
    val link = _link.asStateFlow()
    private val _phase = MutableStateFlow(CloudPhase.IDLE)
    val phase = _phase.asStateFlow()
    private val _syncReport = MutableStateFlow<SyncManualReport?>(null)
    val syncReport = _syncReport.asStateFlow()
    private val work get() = WorkManager.getInstance(context)
    private val auth by lazy { DriveAuthorization(context) }
    private val cache = File(context.cacheDir, "rating-list-cloud-snapshots")
    private var started = false
    private val storageMaintenance = SyncMaintenanceSchedule()
    private val authorityCache = SyncAuthorityCache()

    private fun readLink(): CloudLink? = try {
        val j = JSONObject(settingsFile.readFully().toString(Charsets.UTF_8))
        if (!j.getBoolean("connected")) null else {
            CloudLink(DriveAccount(j.getString("email"), j.getString("permission")), j.getString("generation"),
                j.optString("joinProfile", "").takeIf { it.isNotEmpty() }, j.getBoolean("disconnecting"))
        }
    } catch (_: Exception) { null } // Unreadable state never authorizes an upload.

    /** Serialize settings with workers; disk commit comes before in-memory state. */
    private fun saveLink(value: CloudLink?) {
        val j = JSONObject().put("connected", value != null)
        if (value != null) {
            j.put("email", value.account.email).put("permission", value.account.permissionId)
                .put("generation", value.generation).put("disconnecting", value.disconnecting)
            value.expectedJoinProfileId?.let { j.put("joinProfile", it) }
        }
        val stream = settingsFile.startWrite()
        try { stream.write(j.toString().toByteArray(Charsets.UTF_8)); settingsFile.finishWrite(stream) }
        catch (e: Exception) { settingsFile.failWrite(stream); throw e }
        _link.value = value
    }

    @Synchronized fun start() {
        if (started) return
        started = true
        // Single app process: only scratch snapshots from a previous execution exist.
        runCatching { cache.deleteRecursively() }
        startAutomaticSync()
    }
    /** Activity visibility is only a polling hint. Durable WorkManager work
     * remains independent of any Activity or composable lifetime. */
    fun setForeground(active: Boolean) { foreground.value = active }

    private fun observeAutoTarget(): Flow<SyncAutoTarget?> = combine(link, syncEnrollment) { connection, binding ->
        syncAutoTarget(connection, binding, namespace)
    }.distinctUntilChanged()

    private fun <T> Flow<T>.retryReads(): Flow<T> = retryWhen { cause, _ ->
        if (cause is CancellationException) false else { delay(2_000); true }
    }

    private fun startAutomaticSync() {
        // One bounded immediate queue per replica, not one persistent worker
        // for every edit. Recheck the latest journal when it actually runs.
        scope.launch {
            combine(link, syncEnrollment, repository.profileState, editorGate.open) { connection, binding, state, open ->
                syncAutoChange(connection, binding, state, namespace, open)
            }.distinctUntilChanged().retryReads().collect { change ->
                if (change != null) enqueueSyncSafely(change.target)
            }
        }
        scope.launch {
            observeAutoTarget().retryReads().collect { target ->
                try {
                    if (target == null) {
                        work.cancelUniqueWork(SYNC_PERIODIC)
                        work.cancelAllWorkByTag(SYNC_TAG)
                    } else {
                        val request = PeriodicWorkRequestBuilder<CloudSyncWorker>(15, TimeUnit.MINUTES)
                            .setInputData(syncInput(target)).setConstraints(network)
                            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                            .addTag(SYNC_TAG).addTag(target.generation).build()
                        work.enqueueUniquePeriodicWork(SYNC_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Foreground and change triggers can still run. */ }
            }
        }
        scope.launch {
            combine(foreground, observeAutoTarget(), editorGate.open) { active, target, open ->
                target?.takeIf { active && !open }
            }.distinctUntilChanged().retryReads().collectLatest { target ->
                if (target == null) return@collectLatest
                while (currentCoroutineContext().isActive) {
                    enqueueSyncSafely(target, delaySeconds = 0)
                    delay(30_000)
                }
            }
        }
    }

    private fun syncInput(target: SyncAutoTarget) = workDataOf("generation" to target.generation, "replica" to target.replicaId)

    private fun enqueueSyncSafely(target: SyncAutoTarget, delaySeconds: Long = 3) {
        if (_phase.value == CloudPhase.AUTH_REQUIRED || link.value?.generation != target.generation) return
        try {
            val request = OneTimeWorkRequestBuilder<CloudSyncWorker>()
                .setInputData(syncInput(target)).setConstraints(network)
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag(SYNC_TAG).addTag(target.generation).build()
            work.enqueueUniqueWork(target.immediateName, ExistingWorkPolicy.KEEP, request)
        } catch (_: Exception) { /* A later trigger retries scheduling. */ }
    }

    /** Only the foreground can present the consent/account picker. */
    suspend fun requestAuthorization(): AuthorizationResult = auth.request(select = true)
    fun authorizationFromIntent(intent: android.content.Intent): AuthorizationResult = auth.fromIntent(intent)
    suspend fun connect(result: AuthorizationResult) = withContext(Dispatchers.IO) { lock.withLock {
        val token = auth.token(result)
        // Initial connection must invalidate a rejected token too, before any
        // link or enrollment is saved. Otherwise retries can reuse the same
        // invalid Play services cached credential indefinitely.
        val account = withDriveToken(token, auth::clear) {
            DriveRestFiles(token, syncPrefix).account()
        }
        val binding = journal.binding()
        // A paused or recovered link file cannot authorize a different account
        // while Room still owns an enrolled replica and its unpublished work.
        requireBoundAccount(binding, account, namespace)
        val old = link.value
        val same = old?.takeIf { it.account.permissionId == account.permissionId }
        val discovered = if (binding == null) withDriveToken(token, auth::clear) {
            discoverShared(token, account.permissionId)
        } else null
        // A previously seen, not yet joined profile must not disappear or turn
        // into another profile during a retry. Enrolled replicas use their journal fence.
        if (binding == null && same?.expectedJoinProfileId != null && same.expectedJoinProfileId != discovered)
            throw SyncJournalStale()
        // Every authorization is a new connection generation. An old
        // confirmation or queued worker cannot act under the new grant.
        val expected = discovered ?: binding?.profileId ?: same?.expectedJoinProfileId
        val next = CloudLink(account, expectedJoinProfileId = expected,
            disconnecting = same?.disconnecting == true)
        saveLink(next)
        if (old != null && old.generation != next.generation) work.cancelAllWorkByTag(old.generation)
        _phase.value = CloudPhase.IDLE
        _syncReport.value = null
        if (!next.disconnecting) executeSync(next, allowEnrollment = binding == null, token = token)
        Unit
    } }
    private suspend fun discoverShared(token: String, accountId: String): String? {
        val service = DriveRestFiles(token, syncPrefix)
        val authority = publicationAuthority(token, accountId, service, DriveRestFiles(token, deviceRegistryPrefix(namespace)))
        return discoverManualSharedProfile(authority.dataFiles, accountId, namespace) { accountId }
    }
    /** For an enrolled profile, disconnect is an online terminal operation.
     * Offline usage does not require disconnecting. Unenrolled links
     * have no shared device registration to revoke. */
    suspend fun disconnect() = withContext(Dispatchers.IO) { lock.withLock {
        val binding = journal.binding()
        if (binding == null) { disconnectLink(); return@withLock }
        val current = link.value ?: throw DriveConsentRequired()
        requireBoundAccount(binding, current.account, namespace)
        val directory = File(cache, UUID.randomUUID().toString())
        _phase.value = CloudPhase.BUSY
        try {
            check(cache.isDirectory || cache.mkdirs()); check(directory.mkdir())
            authorized(current) { token ->
                val session = deviceSession(token, current.account.permissionId)
                session.disconnectOnline(directory, resuming = current.disconnecting) {
                    // Disk commit precedes the remote terminal write. Even
                    // process death cannot schedule another ordinary upload.
                    saveLink(current.copy(disconnecting = true))
                }
            }
            disconnectLink()
        } catch (e: CancellationException) { _phase.value = CloudPhase.IDLE; throw e }
        catch (e: Exception) {
            _phase.value = if (e is DriveConsentRequired) CloudPhase.AUTH_REQUIRED else CloudPhase.IDLE
            throw e
        } finally { directory.deleteRecursively() }
    } }

    /** Only clear the connection after verified unlink, or for an unenrolled
     * connection. Never discard an enrolled journal merely to stop workers. */
    private fun disconnectLink() {
        val current = link.value
        saveLink(null)
        current?.let { work.cancelAllWorkByTag(it.generation) }
        work.cancelUniqueWork(SYNC_PERIODIC)
        work.cancelAllWorkByTag(SYNC_TAG)
        _syncReport.value = null
        _phase.value = CloudPhase.IDLE
    }

    private fun publicationAuthority(token: String, accountId: String, service: DriveRestFiles,
        devices: DriveRestFiles): SyncPublicationAuthority {
        val control = DriveRestFiles(token, syncSlotPrefix(namespace))
        val key = syncBytesHash("$namespace:$accountId".toByteArray(Charsets.UTF_8))
        val memory = SyncAuthorityLocalMemory(File(context.noBackupFilesDir, "sync-authority-$key"))
        // Every caller has verified the account of this immutable access
        // token via connect() or authorized(). The runtime mutex covers the
        // whole operation; no token/account can be switched mid-exchange.
        // Rechecking this same bearer token dozens of times adds network
        // latency but cannot provide stronger account isolation.
        return SyncPublicationAuthority(service, devices, control, accountId, namespace, memory, authorityCache,
            inventoryTogether = { control.listMatchingPrefixes(setOf(syncPrefix, deviceRegistryPrefix(namespace), syncSlotPrefix(namespace))) },
            deviceWitness = { deviceMemory.fence()?.authorityWitness }) { accountId }
    }
    private fun deviceSession(token: String, accountId: String): SyncManualSession {
        val service = DriveRestFiles(token, syncPrefix)
        val devices = DriveRestFiles(token, deviceRegistryPrefix(namespace))
        val authority = publicationAuthority(token, accountId, service, devices)
        val registry = SyncDeviceRegistry(authority.registryFiles, accountId, namespace, deviceMemory,
            devices::serverTimeMillis) { accountId }
        return SyncManualSession(db, imageStore, authority.dataFiles, accountId, namespace, registry, authority) { accountId }
    }

    private suspend fun <T> authorized(connection: CloudLink, suppliedToken: String? = null,
        operation: suspend (String) -> T): T {
        val token = suppliedToken ?: auth.token(auth.request(email = connection.account.email))
        return withDriveToken(token, auth::clear) {
            val service = DriveRestFiles(token, syncPrefix)
            if (service.account().permissionId != connection.account.permissionId) throw DriveConsentRequired()
            operation(token)
        }
    }
    suspend fun syncNow(allowEnrollment: Boolean): SyncManualResult = withContext(Dispatchers.IO) { lock.withLock {
        val current = requireNotNull(link.value)
        require(!current.disconnecting)
        val binding = journal.binding()
        if (binding != null && (binding.accountId != current.account.permissionId || binding.namespace != namespace))
            return@withLock SyncManualResult.WRONG_ACCOUNT
        if (binding == null && !allowEnrollment) return@withLock SyncManualResult.NOT_ENROLLED
        executeSync(current, allowEnrollment)
    } }

    /** A destructive join is authorized only by the exact currently displayed
     * offer, for the same link generation, while still unenrolled. The session
     * fetches and verifies both sides again; no old staged download is applied. */
    private suspend fun requireJoinOffer(generation: String, offer: SyncJoinOffer): CloudLink {
        val current = link.value ?: throw SyncJournalStale()
        if (current.disconnecting || current.generation != generation ||
            _syncReport.value?.joinOffer != offer || journal.binding() != null) throw SyncJournalStale()
        return current
    }
    suspend fun confirmDriveReplacement(generation: String, offer: SyncJoinOffer) = withContext(Dispatchers.IO) { lock.withLock {
        val current = requireJoinOffer(generation, offer)
        executeSync(current, allowEnrollment = true, replacement = offer)
    } }
    suspend fun cancelDriveReplacement(generation: String, offer: SyncJoinOffer) = withContext(Dispatchers.IO) { lock.withLock {
        requireJoinOffer(generation, offer)
        disconnectLink()
    } }

    suspend fun reviewConflict(generation: String, general: Boolean = false): SyncResolutionReview? = withContext(Dispatchers.IO) { lock.withLock {
        val current = link.value ?: throw SyncJournalStale()
        val local = journal.read() ?: throw SyncJournalStale()
        if (current.generation != generation || syncAutoTarget(current, local.enrollment, namespace) == null) throw SyncJournalStale()
        local.reviewResolution(general)?.also { review ->
            // Selectable and still-live originals must remain intact. A
            // deleted historical Before preview may be unavailable, but it
            // must not make otherwise valid conflict choices unreachable.
            val conflict = local.plan as com.valenting.ratinglist.data.sync.SyncPlan.Conflict
            val live = local.applied.content.imageHashes +
                (conflict.tips + conflict.involvedTips).flatMap { it.content.imageHashes }
            imageStore.exclusive { review.requiredImageHashes(live).forEach { imageStore.requireOriginal(it) } }
        }
    } }

    suspend fun confirmConflict(generation: String, request: SyncResolutionRequest) = withContext(Dispatchers.IO) { lock.withLock {
        val current = link.value ?: throw SyncJournalStale()
        val binding = journal.binding() ?: throw SyncJournalStale()
        val target = syncAutoTarget(current, binding, namespace) ?: throw SyncJournalStale()
        if (current.generation != generation || target.replicaId != request.review.replicaId) throw SyncJournalStale()
        if (executeSync(current, allowEnrollment = false, resolution = request) == SyncManualResult.PENDING)
            enqueueSyncSafely(target, delaySeconds = 0)
    } }

    /** Return null only for an actually unenrolled local profile. A paused or
     * mismatched binding cannot turn an import into a detached replacement. */
    suspend fun reviewSharedImport(source: ProfileBackup): CloudImportReview? = withContext(Dispatchers.IO) { lock.withLock {
        val binding = journal.binding() ?: return@withLock null
        val current = link.value ?: throw SyncImportNotCurrent()
        if (syncAutoTarget(current, binding, namespace) == null) throw SyncImportNotCurrent()
        val offer = checkedImportReview(current, source)
        CloudImportReview(current.generation, offer)
    } }

    private suspend fun checkedImportReview(current: CloudLink, source: ProfileBackup): SyncImportOffer {
        if (executeSync(current, allowEnrollment = false) != SyncManualResult.CURRENT) throw SyncImportNotCurrent()
        val verified = _syncReport.value?.verifiedStateId ?: throw SyncImportNotCurrent()
        return journal.reviewImport(source, verified)
    }

    /** Recheck both the connection and the reviewed frontier under the same
     * runtime lock as automatic exchanges. The import is committed locally
     * with its durable outbox; network publication is an ordinary later job.
     * Never report a committed import as failed because that upload failed. */
    suspend fun confirmSharedImport(review: CloudImportReview, source: ProfileBackup, draftId: String?) =
        withContext(Dispatchers.IO) { lock.withLock {
            val current = link.value ?: throw SyncJournalStale()
            val binding = journal.binding() ?: throw SyncJournalStale()
            val target = syncAutoTarget(current, binding, namespace) ?: throw SyncJournalStale()
            if (review.generation != current.generation || review.offer.replicaId != target.replicaId ||
                SyncImportOffer.of(binding, source) != review.offer) throw SyncJournalStale()
            if (checkedImportReview(current, source) != review.offer) throw SyncJournalStale()
            val checked = _syncReport.value?.takeIf { it.result == SyncManualResult.CURRENT &&
                it.verifiedStateId == review.offer.appliedStateId } ?: throw SyncImportNotCurrent()
            val imported = repository.importSharedProfile(review.offer, source, draftId, checked.permittedMissingOriginals)
            val pending = imported.pendingIds.isNotEmpty()
            _syncReport.value = if (pending) SyncManualReport(SyncManualResult.PENDING)
                else SyncManualReport(SyncManualResult.CURRENT, imported.enrollment.appliedStateId)
            _phase.value = if (pending) CloudPhase.QUEUED else CloudPhase.IDLE
            if (pending) enqueueSyncSafely(target, delaySeconds = 0)
        } }

    /** Workers cannot enroll, switch accounts, or bypass a paused connection.
     * The same mutex covers manual synchronization and detach. */
    suspend fun runAutomaticSync(target: SyncAutoTarget): Boolean = withContext(Dispatchers.IO) { lock.withLock {
        val current = link.value ?: return@withLock true
        if (syncAutoTarget(current, journal.binding(), namespace) != target) return@withLock true
        if (_phase.value == CloudPhase.AUTH_REQUIRED || _syncReport.value?.result == SyncManualResult.DEVICE_INACTIVE) return@withLock true
        if (editorGate.open.value) {
            _syncReport.value = syncReportDuringCheck(_syncReport.value, SyncManualReport(SyncManualResult.EDITOR_OPEN))
            _phase.value = CloudPhase.IDLE
            return@withLock true
        }
        try {
            !retryAutomaticSync(executeSync(current, allowEnrollment = false))
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { _phase.value != CloudPhase.RETRY }
    } }

    private suspend fun executeSync(current: CloudLink, allowEnrollment: Boolean, token: String? = null,
        replacement: SyncJoinOffer? = null, resolution: SyncResolutionRequest? = null): SyncManualResult {
        // The persisted connection is already the shared-profile connection.
        require(!current.disconnecting)
        val directory = File(cache, UUID.randomUUID().toString())
        _phase.value = CloudPhase.BUSY
        _syncReport.value = syncReportDuringCheck(_syncReport.value, null)
        try {
            check(cache.isDirectory || cache.mkdirs())
            check(directory.mkdir())
            val report = authorized(current, token) { token ->
                val session = deviceSession(token, current.account.permissionId)
                val exchanged = if (resolution != null) session.resolveReviewed(resolution, directory)
                else session.runReported(allowEnrollment, directory,
                        expectedSharedProfileId = current.expectedJoinProfileId, replacement = replacement,
                        onSharedProfileDiscovered = { id ->
                            // A discovery fence is not replacement consent.
                            if (link.value?.expectedJoinProfileId != id) saveLink(current.copy(expectedJoinProfileId = id))
                        })
                // Best-effort maintenance is not synchronization success or a
                // backup receipt. Do not mask an already verified exchange
                // because cleanup encountered a concurrent read or failure.
                // Check the verified image inventory on every CURRENT exchange,
                // not only in the throttled metadata maintenance window.
                var completed = session.maintainUnusedDriveImages(exchanged, directory)
                if (completed.result == SyncManualResult.CURRENT) {
                    try {
                        val target = syncAutoTarget(link.value, journal.binding(), namespace)
                        if (target != null && storageMaintenance.shouldAttempt(target, System.nanoTime())) {
                            session.maintainCurrent(completed)
                            completed = session.retireCurrent(completed, directory) ?: completed
                            if (completed.result == SyncManualResult.CURRENT) session.maintainControl(directory)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Retry in a later maintenance window. */ }
                }
                completed
            }
            _syncReport.value = syncReportDuringCheck(_syncReport.value, report)
            _phase.value = if (report.result == SyncManualResult.PENDING) CloudPhase.QUEUED else CloudPhase.IDLE
            return report.result
        } catch (e: CancellationException) {
            _phase.value = CloudPhase.IDLE
            throw e
        } catch (e: Exception) {
            val contention = syncContentionReport(e, allowEnrollment || replacement != null || resolution != null, _syncReport.value)
            if (contention != null) {
                _syncReport.value = contention
                _phase.value = CloudPhase.QUEUED
                // Automatic workers still retry. A caller requiring CURRENT
                // (e.g. shared import) must not proceed on this result.
                return SyncManualResult.PENDING
            }
            val needsUser = e is DriveConsentRequired || (e is ApiException && e.statusCode in setOf(4, 6, 10, 12501))
            when {
                needsUser -> _phase.value = CloudPhase.AUTH_REQUIRED
                e is SyncJournalStale || e is SyncResolutionInvalid || e is SyncEditorOpen -> {
                    _phase.value = CloudPhase.IDLE
                    if (resolution != null && e is SyncResolutionInvalid)
                        _syncReport.value = SyncManualReport(SyncManualResult.CONFLICT)
                }
                e is BackupSizeLimitExceeded || e is SyncEncodingLimit -> _phase.value = CloudPhase.SIZE_LIMIT
                e is SyncRemoteHistoryBlocked || e is SyncJournalBlocked -> {
                    _syncReport.value = SyncManualReport(SyncManualResult.RECOVERY_REQUIRED)
                    _phase.value = CloudPhase.IDLE
                    return SyncManualResult.RECOVERY_REQUIRED
                }
                else -> _phase.value = CloudPhase.RETRY
            }
            throw e
        } finally { directory.deleteRecursively() }
    }

    companion object {
        private const val SYNC_PERIODIC = "rating-list-sync-catchup"
        private const val SYNC_TAG = "rating-list-sync-automatic"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        @Volatile private var instance: CloudRuntime? = null
        fun get(context: Context): CloudRuntime = instance ?: synchronized(this) {
            instance ?: CloudRuntime(context.applicationContext).also { instance = it }
        }
    }
}
