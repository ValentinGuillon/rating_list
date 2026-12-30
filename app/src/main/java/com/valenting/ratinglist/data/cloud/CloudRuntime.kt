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
import com.valenting.ratinglist.data.backup.BackupLimits
import com.valenting.ratinglist.data.backup.BackupSizeLimitExceeded
import com.valenting.ratinglist.data.backup.ProfileBackup
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.preferences.PreferencesRepository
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
import com.valenting.ratinglist.data.sync.SyncJournalReplacementBlocked
import com.valenting.ratinglist.data.sync.discoverManualSharedProfile
import com.valenting.ratinglist.data.backup.ProfileBackupMetadata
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
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit

internal enum class CloudPhase { IDLE, QUEUED, BUSY, RETRY, AUTH_REQUIRED, SIZE_LIMIT }
internal data class StagedCloudProfile(val profile: ProfileBackup, val snapshot: CloudSnapshot, val generation: String)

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
    private val enrolled = syncEnrollment.map { it != null }.distinctUntilChanged()
    private val preferences = PreferencesRepository(context)
    private val settingsFile = AtomicFile(File(context.noBackupFilesDir, "drive-link.json"))
    val namespace = if (context.packageName.endsWith(".debug")) "debug" else "release"
    private val prefix = "rating-list-v1-$namespace-"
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
            val receipt = j.optJSONObject("receipt")?.let { r -> CloudReceipt(r.getString("profile"), r.getString("state"), r.getString("backup"), r.getLong("at")) }
            CloudLink(DriveAccount(j.getString("email"), j.getString("permission")), j.getString("generation").also {
                require(UUID.fromString(it).toString() == it)
            }, j.getBoolean("automatic"), j.getBoolean("choice"), receipt, j.optBoolean("syncOnly", false),
                j.optString("joinProfile", "").takeIf { it.isNotEmpty() }, j.optBoolean("disconnecting", false))
        }
    } catch (_: Exception) { null } // Unreadable state never authorizes an upload.

    /** Serialize settings with workers; disk commit comes before in-memory state. */
    private fun saveLink(value: CloudLink?) {
        val j = JSONObject().put("connected", value != null)
        if (value != null) {
            j.put("email", value.account.email).put("permission", value.account.permissionId)
                .put("generation", value.generation).put("automatic", value.automatic).put("choice", value.choiceRequired)
                .put("syncOnly", value.syncOnly).put("disconnecting", value.disconnecting)
            value.expectedJoinProfileId?.let { j.put("joinProfile", it) }
            value.receipt?.let { r -> j.put("receipt", JSONObject().put("profile", r.profileId).put("state", r.stateId).put("backup", r.backupId).put("at", r.at)) }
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
        scope.launch {
            combine(repository.profileState, link, enrolled) { state, connection, shared -> legacyCloudPlan(namespace, connection, state, shared) }
                .distinctUntilChanged().retryWhen { cause, _ ->
                    if (cause is CancellationException) false else { delay(2_000); true }
                }.collect { plan -> if (plan != null) {
                    try { enqueueAuto(plan) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { _phase.value = CloudPhase.RETRY }
                } }
        }
        scope.launch {
            combine(link, enrolled) { connection, shared ->
                connection?.takeIf { legacyCloudWritesEnabled(namespace) && it.legacyAllowed(shared) && it.automatic && !it.choiceRequired }?.generation
            }.distinctUntilChanged().collect { generation ->
                try {
                if (generation == null) {
                    work.cancelUniqueWork(PERIODIC)
                    work.cancelAllWorkByTag(AUTO_TAG)
                } else {
                    val periodic = PeriodicWorkRequestBuilder<CloudBackupWorker>(15, TimeUnit.MINUTES)
                        .setConstraints(network).setInputData(workDataOf("catchup" to true, "generation" to generation)).addTag(AUTO_TAG).build()
                    work.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic)
                }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { if (generation != null) _phase.value = CloudPhase.RETRY }
            }
        }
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

    private fun enqueueAuto(plan: CloudPlan) {
        val request = OneTimeWorkRequestBuilder<CloudBackupWorker>()
            .setInputData(workDataOf("generation" to plan.generation, "state" to plan.stateId))
            .setInitialDelay(2, TimeUnit.MINUTES).setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(AUTO_TAG).addTag(plan.generation).build()
        // Per-head unique work: an older queued worker exits without uploading a
        // different head. The newest edit receives its own two-minute delay.
        work.enqueueUniqueWork("rating-list-drive-${plan.generation}-${plan.stateId}", ExistingWorkPolicy.KEEP, request)
    }
    suspend fun catchup(generation: String) {
        if (!legacyCloudWritesEnabled(namespace)) return
        val state = repository.initializeProfileState()
        legacyCloudPlan(namespace, link.value, state, journal.binding() != null)?.takeIf { it.generation == generation }?.let(::enqueueAuto)
    }
    suspend fun backupNow() = withContext(Dispatchers.IO) { lock.withLock {
        require(legacyCloudWritesEnabled(namespace))
        val connection = requireNotNull(link.value)
        require(connection.allowsUpload(repository.initializeProfileState(), true, journal.binding() != null))
        val request = OneTimeWorkRequestBuilder<CloudBackupWorker>()
            .setInputData(workDataOf("generation" to connection.generation, "manual" to true))
            .setConstraints(network).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .addTag(connection.generation).build()
        work.enqueueUniqueWork("rating-list-drive-manual-${connection.generation}", ExistingWorkPolicy.KEEP, request)
        _phase.value = CloudPhase.QUEUED
    } }

    /** Only the foreground can present the consent/account picker. */
    suspend fun requestAuthorization(): AuthorizationResult = auth.request(select = true)
    fun authorizationFromIntent(intent: android.content.Intent): AuthorizationResult = auth.fromIntent(intent)
    suspend fun connect(result: AuthorizationResult) = withContext(Dispatchers.IO) { lock.withLock {
        val token = auth.token(result)
        val service = DriveRestFiles(token, prefix)
        val account = service.account()
        val binding = journal.binding()
        // A paused or recovered link file cannot authorize a different account
        // while Room still owns an enrolled replica and its unpublished work.
        requireBoundAccount(binding, account, namespace)
        val old = link.value
        val same = old?.takeIf { it.account.permissionId == account.permissionId }
        val discovered = if (syncPreviewAvailable && binding == null) discoverShared(token, account.permissionId) else null
        // A previously seen, not yet joined profile must not disappear or turn
        // into another profile during a retry. Enrolled replicas use their journal fence.
        if (binding == null && same?.expectedJoinProfileId != null && same.expectedJoinProfileId != discovered)
            throw SyncJournalStale()
        val inventory = if (!syncPreviewAvailable || (binding == null && same?.syncOnly != true && discovered == null))
            CloudArchive(service, prefix).inventory() else null
        val shared = connectUsesSync(namespace, binding != null, same?.syncOnly == true, discovered, inventory?.hasHistory == true)
        val next = if (shared) {
            // Every authorization is a new connection generation. An old
            // confirmation or queued worker cannot act under the new grant.
            (same?.copy(account = account, generation = UUID.randomUUID().toString()) ?: CloudLink(account))
                .sharedMode(discovered ?: binding?.profileId ?: same?.expectedJoinProfileId)
        } else if (syncPreviewAvailable) {
            // Legacy-only data requires review. Stop old scheduled backups
            // while the user chooses the content to share; retain all files.
            CloudLink(account, automatic = false, choiceRequired = true)
        } else {
            val legacy = requireNotNull(inventory)
            same?.copy(account = account, receipt = same.receipt?.takeIf { receipt -> legacy.snapshots.any {
                it.backupId == receipt.backupId && it.profileId == receipt.profileId && it.stateId == receipt.stateId } })
                ?: CloudLink(account, automatic = !legacy.hasHistory, choiceRequired = legacy.hasHistory)
        }
        saveLink(next)
        if (old != null && old.generation != next.generation) work.cancelAllWorkByTag(old.generation)
        _phase.value = CloudPhase.IDLE
        _syncReport.value = null
        if (shared && !next.disconnecting) executeSync(next, allowEnrollment = binding == null, token = token)
        else legacyCloudPlan(namespace, next, repository.initializeProfileState(), binding != null)?.let(::enqueueAuto)
        Unit
    } }
    private suspend fun discoverShared(token: String, accountId: String): String? {
        val service = DriveRestFiles(token, syncPrefix)
        val authority = publicationAuthority(token, accountId, service, DriveRestFiles(token, deviceRegistryPrefix(namespace)))
        return discoverManualSharedProfile(authority.dataFiles, accountId, namespace) { accountId }
    }
    suspend fun keepProfile() = withContext(Dispatchers.IO) { lock.withLock {
        val current = requireNotNull(link.value)
        require(current.legacyAllowed(journal.binding() != null))
        if (syncPreviewAvailable) executeSync(current, allowEnrollment = true)
        else if (current.choiceRequired) saveLink(current.copy(automatic = true, choiceRequired = false))
        Unit
    } }
    suspend fun setAutomatic(enabled: Boolean) = withContext(Dispatchers.IO) { lock.withLock {
        require(legacyCloudWritesEnabled(namespace))
        val current = requireNotNull(link.value)
        require(current.legacyAllowed(journal.binding() != null) && !current.choiceRequired)
        saveLink(current.copy(automatic = enabled))
        if (!enabled) work.cancelAllWorkByTag(AUTO_TAG)
    } }
    /** For an enrolled profile, disconnect is an online terminal operation.
     * Offline usage does not require disconnecting. Legacy/unenrolled links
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
                    saveLink(current.sharedMode().copy(disconnecting = true))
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
        work.cancelUniqueWork(PERIODIC)
        work.cancelAllWorkByTag(AUTO_TAG)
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
            inventoryTogether = { control.listMatchingPrefixes(setOf(syncPrefix, deviceRegistryPrefix(namespace), syncSlotPrefix(namespace))) }) { accountId }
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
        try {
            val service = DriveRestFiles(token, prefix)
            if (service.account().permissionId != connection.account.permissionId) throw DriveConsentRequired()
            return operation(token)
        } catch (e: DriveHttpException) {
            if (e.status == 401) {
                try { auth.clear(token) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { }
            }
            throw e
        }
    }
    private suspend fun legacyConnection(): CloudLink = requireNotNull(link.value).also {
        if (journal.binding() != null) throw SyncJournalReplacementBlocked()
        require(it.legacyAllowed(false))
    }
    private fun archive(token: String) = CloudArchive(DriveRestFiles(token, prefix), prefix)
    suspend fun snapshots(): CloudInventory = withContext(Dispatchers.IO) { lock.withLock {
        authorized(legacyConnection()) { archive(it).inventory() }
    } }
    suspend fun stage(snapshot: CloudSnapshot, draftId: String): StagedCloudProfile = withContext(Dispatchers.IO) { lock.withLock {
        val current = legacyConnection()
        StagedCloudProfile(authorized(current) { archive(it).stage(snapshot, imageStore, draftId) }, snapshot, current.generation)
    } }
    /** A staged legacy restore belongs to one exact connection generation.
     * Do not apply it after a switch or enrollment, even if the UI is stale. */
    suspend fun restoreStaged(staged: StagedCloudProfile, draftId: String?, protection: ProfileBackupMetadata?) =
        withContext(Dispatchers.IO) { lock.withLock {
            val current = legacyConnection()
            if (current.generation != staged.generation) throw SyncJournalStale()
            if (syncPreviewAvailable) {
                val shared = authorized(current) { discoverShared(it, current.account.permissionId) }
                if (shared != null) {
                    saveLink(current.sharedMode(shared))
                    throw SyncJournalStale()
                }
            }
            repository.replaceProfile(staged.profile, draftId, protection)
        } }
    /** Call only AFTER successful Room replacement. The portable reminder
     * activation path remains the original one in ProfileBackupHost. */
    suspend fun noteRestored(staged: StagedCloudProfile) = withContext(Dispatchers.IO) { lock.withLock {
        val current = link.value
        if (current == null || staged.generation != current.generation || !current.legacyAllowed(journal.binding() != null)) {
            if (syncPreviewAvailable) throw SyncJournalStale()
            return@withLock
        }
        val head = repository.initializeProfileState()
        val receipt = CloudReceipt.from(staged.snapshot)
        if (syncPreviewAvailable) {
            if (!receipt.covers(head)) throw SyncJournalStale()
            // Selecting the legacy restore-and-share path authorizes sharing
            // exactly the restored content. Existing legacy files are retained.
            val next = current.copy(receipt = receipt).sharedMode()
            saveLink(next)
            val result = executeSync(next, allowEnrollment = true)
            if (result != SyncManualResult.CURRENT && result != SyncManualResult.PENDING) throw SyncImportNotCurrent()
        } else {
            if (receipt.covers(head)) saveLink(current.copy(receipt = receipt, choiceRequired = false,
                automatic = current.automatic || current.choiceRequired))
            _phase.value = CloudPhase.IDLE
        }
    } }

    // Both variants use the validated shared path; their OAuth identities and
    // Drive namespaces remain separate. Existing legacy links require review.
    val syncPreviewAvailable: Boolean get() = sharedSyncAvailable(namespace)

    suspend fun syncNow(allowEnrollment: Boolean): SyncManualResult = withContext(Dispatchers.IO) { lock.withLock {
        require(syncPreviewAvailable)
        val current = requireNotNull(link.value)
        require(!current.disconnecting)
        val binding = journal.binding()
        if (binding != null && (binding.accountId != current.account.permissionId || binding.namespace != namespace))
            return@withLock SyncManualResult.WRONG_ACCOUNT
        if (binding == null && !allowEnrollment) return@withLock SyncManualResult.NOT_ENROLLED
        require(binding != null || !current.choiceRequired)
        executeSync(current, allowEnrollment)
    } }

    /** A destructive join is authorized only by the exact currently displayed
     * offer, for the same link generation, while still unenrolled. The session
     * fetches and verifies both sides again; no old staged download is applied. */
    private suspend fun requireJoinOffer(generation: String, offer: SyncJoinOffer): CloudLink {
        val current = link.value ?: throw SyncJournalStale()
        if (!syncPreviewAvailable || !current.syncOnly || current.generation != generation ||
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
            // Every displayed original must be intact before offering an
            // image choice. History pins retain all alternatives; do not
            // rely on a filename or a thumbnail to prove original bytes.
            imageStore.exclusive { review.imageHashes.forEach { imageStore.requireOriginal(it) } }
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
            val imported = repository.importSharedProfile(review.offer, source, draftId)
            val pending = imported.pendingIds.isNotEmpty()
            _syncReport.value = if (pending) SyncManualReport(SyncManualResult.PENDING)
                else SyncManualReport(SyncManualResult.CURRENT, imported.enrollment.appliedStateId)
            _phase.value = if (pending) CloudPhase.QUEUED else CloudPhase.IDLE
            if (pending) enqueueSyncSafely(target, delaySeconds = 0)
        } }

    /** Workers cannot enroll, switch accounts, or bypass a paused connection.
     * The same mutex covers manual synchronization, legacy work and detach. */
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
        // Persist the exclusive mode BEFORE enrollment or any sync transfer.
        // Old queued workers also consult Room, so a link-file failure cannot
        // re-enable legacy backup of an enrolled profile.
        require(!current.disconnecting)
        val shared = current.sharedMode()
        val directory = File(cache, UUID.randomUUID().toString())
        _phase.value = CloudPhase.BUSY
        _syncReport.value = syncReportDuringCheck(_syncReport.value, null)
        try {
            if (shared != current) saveLink(shared)
            check(cache.isDirectory || cache.mkdirs())
            check(directory.mkdir())
            val report = authorized(shared, token) { token ->
                val session = deviceSession(token, shared.account.permissionId)
                val exchanged = if (resolution != null) session.resolveReviewed(resolution, directory)
                else session.runReported(allowEnrollment, directory,
                        expectedSharedProfileId = shared.expectedJoinProfileId, replacement = replacement,
                        onSharedProfileDiscovered = { id ->
                            // A discovery fence is not replacement consent.
                            if (shared.expectedJoinProfileId != id) saveLink(shared.sharedMode(id))
                        })
                // Best-effort maintenance is not synchronization success or a
                // backup receipt. Do not mask an already verified exchange
                // because cleanup encountered a concurrent read or failure.
                var completed = exchanged
                if (exchanged.result == SyncManualResult.CURRENT) {
                    try {
                        val target = syncAutoTarget(link.value, journal.binding(), namespace)
                        if (target != null && storageMaintenance.shouldAttempt(target, System.nanoTime())) {
                            session.maintainCurrent(exchanged)
                            completed = session.retireCurrent(exchanged, directory) ?: exchanged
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

    /** Pin originals while holding the existing image lock, then release it
     * before any network call. Mutations can continue during a slow upload. */
    private suspend fun capture(directory: File): ProfileBackup = imageStore.exclusive {
        val settings = preferences.preferences.first()
        require(!settings.readFailed)
        val profile = repository.exportProfile(settings)
        val hashes = profile.imageHashes
        BackupLimits.checkImageCount(hashes.size)
        // Bound pinned originals here; CloudArchive adds the encoded manifest
        // to the same budget before any remote upload. Encode the JSON only once.
        val content = BackupLimits.contentBudget()
        for (hash in hashes) {
            currentCoroutineContext().ensureActive()
            val source = imageStore.requireOriginal(hash)
            content.add(source.length())
            val target = File(directory, hash)
            try { Files.createLink(target.toPath(), source.toPath()) }
            catch (_: IOException) { source.copyTo(target) }
            catch (_: UnsupportedOperationException) { source.copyTo(target) }
        }
        profile
    }
    /** Returns false for a retryable failure, true for success or obsolete work. */
    suspend fun runBackup(generation: String, expectedState: String?, manual: Boolean): Boolean = withContext(Dispatchers.IO) { lock.withLock {
        if (!legacyCloudWritesEnabled(namespace)) return@withLock true
        val connection = link.value ?: return@withLock true
        if (connection.generation != generation) return@withLock true
        val state = repository.initializeProfileState()
        if (!connection.allowsUpload(state, manual, journal.binding() != null) ||
            (!manual && state.stateId != expectedState)) return@withLock true
        _phase.value = CloudPhase.BUSY
        var scratch: File? = null
        try {
            check(cache.isDirectory || cache.mkdirs())
            val directory = File(cache, UUID.randomUUID().toString())
            check(directory.mkdir()); scratch = directory
            val profile = capture(directory)
            val metadata = requireNotNull(profile.metadata)
            if (!manual && metadata.head.stateId != expectedState) { _phase.value = CloudPhase.IDLE; return@withLock true }
            if (metadata.head.revision == 0L) { _phase.value = CloudPhase.IDLE; return@withLock true }
            authorized(connection) { token ->
                val archive = archive(token)
                val committed = archive.upload(profile, directory)
                // This does not claim that a head edited during upload is backed up.
                repository.recordSuccessfulBackup(metadata, preserveConcurrentReceipt = true)
                saveLink(connection.copy(receipt = CloudReceipt.from(committed)))
                try { archive.prune(committed) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Retention must not negate a committed backup. */ }
            }
            _phase.value = CloudPhase.IDLE
            true
        } catch (e: CancellationException) { _phase.value = CloudPhase.IDLE; throw e }
        catch (_: BackupSizeLimitExceeded) {
            // An unchanged over-limit snapshot cannot succeed through network retries.
            _phase.value = CloudPhase.SIZE_LIMIT
            true
        }
        catch (e: Exception) {
            val needsUser = e is DriveConsentRequired || (e is ApiException && e.statusCode in setOf(4, 6, 10, 12501))
            _phase.value = if (needsUser) CloudPhase.AUTH_REQUIRED else CloudPhase.RETRY
            // Retry network/service failures with backoff. Never open a UI from a worker.
            needsUser
        } finally { scratch?.deleteRecursively() }
    } }

    companion object {
        private const val PERIODIC = "rating-list-drive-catchup"
        private const val AUTO_TAG = "rating-list-drive-auto"
        private const val SYNC_PERIODIC = "rating-list-sync-catchup"
        private const val SYNC_TAG = "rating-list-sync-automatic"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        @Volatile private var instance: CloudRuntime? = null
        fun get(context: Context): CloudRuntime = instance ?: synchronized(this) {
            instance ?: CloudRuntime(context.applicationContext).also { instance = it }
        }
    }
}
