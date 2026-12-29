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

/** WorkManager is a durable trigger, not a second source of profile data.
 * Workers always check the current link and head before any upload. */
internal class CloudRuntime private constructor(private val context: Context) {
    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val imageStore = AndroidImageStorage.get(context)
    private val repository = CollectionRepository(RatingListDatabase.get(context), images = imageStore)
    private val preferences = PreferencesRepository(context)
    private val settingsFile = AtomicFile(File(context.noBackupFilesDir, "drive-link.json"))
    private val prefix = if (context.packageName.endsWith(".debug")) "rating-list-v1-debug-" else "rating-list-v1-release-"
    private val _link = MutableStateFlow(readLink())
    val link = _link.asStateFlow()
    private val _phase = MutableStateFlow(CloudPhase.IDLE)
    val phase = _phase.asStateFlow()
    private val work get() = WorkManager.getInstance(context)
    private val auth by lazy { DriveAuthorization(context) }
    private val cache = File(context.cacheDir, "rating-list-cloud-snapshots")
    private var started = false

    private fun readLink(): CloudLink? = try {
        val j = JSONObject(settingsFile.readFully().toString(Charsets.UTF_8))
        if (!j.getBoolean("connected")) null else {
            val receipt = j.optJSONObject("receipt")?.let { r -> CloudReceipt(r.getString("profile"), r.getString("state"), r.getString("backup"), r.getLong("at")) }
            CloudLink(DriveAccount(j.getString("email"), j.getString("permission")), j.getString("generation").also {
                require(UUID.fromString(it).toString() == it)
            }, j.getBoolean("automatic"), j.getBoolean("choice"), receipt)
        }
    } catch (_: Exception) { null } // Unreadable state never authorizes an upload.

    /** Serialize settings with workers; disk commit comes before in-memory state. */
    private fun saveLink(value: CloudLink?) {
        val j = JSONObject().put("connected", value != null)
        if (value != null) {
            j.put("email", value.account.email).put("permission", value.account.permissionId)
                .put("generation", value.generation).put("automatic", value.automatic).put("choice", value.choiceRequired)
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
            combine(repository.profileState, link) { state, connection -> cloudPlan(connection, state) }
                .distinctUntilChanged().retryWhen { cause, _ ->
                    if (cause is CancellationException) false else { delay(2_000); true }
                }.collect { plan -> if (plan != null) {
                    try { enqueueAuto(plan) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { _phase.value = CloudPhase.RETRY }
                } }
        }
        scope.launch {
            link.map { it?.takeIf { l -> l.automatic && !l.choiceRequired }?.generation }.distinctUntilChanged().collect { generation ->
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
        val state = repository.initializeProfileState()
        cloudPlan(link.value, state)?.takeIf { it.generation == generation }?.let(::enqueueAuto)
    }
    suspend fun backupNow() = withContext(Dispatchers.IO) { lock.withLock {
        val connection = requireNotNull(link.value)
        require(connection.allowsUpload(repository.initializeProfileState(), true))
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
    suspend fun connect(result: AuthorizationResult): CloudInventory = withContext(Dispatchers.IO) { lock.withLock {
        val token = auth.token(result)
        val service = DriveRestFiles(token, prefix)
        val account = service.account()
        val inventory = CloudArchive(service, prefix).inventory()
        val old = link.value
        // Reconnecting the very same account retains the explicit choice. A new
        // link must inspect history before it is permitted to upload anything.
        val next = if (old?.account?.permissionId == account.permissionId) old.copy(account = account,
            receipt = old.receipt?.takeIf { receipt -> inventory.snapshots.any { it.backupId == receipt.backupId &&
                it.profileId == receipt.profileId && it.stateId == receipt.stateId } })
            else CloudLink(account, automatic = !inventory.hasHistory, choiceRequired = inventory.hasHistory)
        saveLink(next)
        if (old != null && old.generation != next.generation) work.cancelAllWorkByTag(old.generation)
        _phase.value = CloudPhase.IDLE
        // A successful reauthorization should also retry the current head even
        // when the persisted account/settings did not change.
        cloudPlan(next, repository.initializeProfileState())?.let(::enqueueAuto)
        inventory
    } }
    suspend fun keepProfile() = withContext(Dispatchers.IO) { lock.withLock {
        val current = requireNotNull(link.value)
        if (current.choiceRequired) saveLink(current.copy(automatic = true, choiceRequired = false))
    } }
    suspend fun setAutomatic(enabled: Boolean) = withContext(Dispatchers.IO) { lock.withLock {
        val current = requireNotNull(link.value)
        require(!current.choiceRequired)
        saveLink(current.copy(automatic = enabled))
        if (!enabled) work.cancelAllWorkByTag(AUTO_TAG)
    } }
    suspend fun disconnect() = withContext(Dispatchers.IO) { lock.withLock {
        val current = link.value
        saveLink(null)
        current?.let { work.cancelAllWorkByTag(it.generation) }
        work.cancelUniqueWork(PERIODIC)
        work.cancelAllWorkByTag(AUTO_TAG)
        _phase.value = CloudPhase.IDLE
        // Do not revoke/delete the appDataFolder. Disconnect stops this device
        // from using the account; authorization can be revoked in Google settings.
    } }
    private suspend fun <T> authorized(connection: CloudLink, operation: suspend (CloudArchive) -> T): T {
        val token = auth.token(auth.request(email = connection.account.email))
        try {
            val service = DriveRestFiles(token, prefix)
            if (service.account().permissionId != connection.account.permissionId) throw DriveConsentRequired()
            return operation(CloudArchive(service, prefix))
        } catch (e: DriveHttpException) {
            if (e.status == 401) {
                // Do not save an expired token or retry it indefinitely.
                try { auth.clear(token) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { }
            }
            throw e
        }
    }
    suspend fun snapshots(): CloudInventory = withContext(Dispatchers.IO) { lock.withLock {
        authorized(requireNotNull(link.value)) { it.inventory() }
    } }
    suspend fun stage(snapshot: CloudSnapshot, draftId: String): StagedCloudProfile = withContext(Dispatchers.IO) { lock.withLock {
        val current = requireNotNull(link.value)
        StagedCloudProfile(authorized(current) { it.stage(snapshot, imageStore, draftId) }, snapshot, current.generation)
    } }
    /** Call only AFTER successful Room replacement. The portable reminder
     * activation path remains the original one in ProfileBackupHost. */
    suspend fun noteRestored(staged: StagedCloudProfile) = withContext(Dispatchers.IO) { lock.withLock {
        val current = link.value ?: return@withLock
        if (staged.generation != current.generation) return@withLock
        val head = repository.initializeProfileState()
        val receipt = CloudReceipt.from(staged.snapshot)
        if (receipt.covers(head)) saveLink(current.copy(receipt = receipt, choiceRequired = false,
            automatic = current.automatic || current.choiceRequired))
        _phase.value = CloudPhase.IDLE
    } }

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
        val connection = link.value ?: return@withLock true
        if (connection.generation != generation) return@withLock true
        val state = repository.initializeProfileState()
        if (!connection.allowsUpload(state, manual) || (!manual && state.stateId != expectedState)) return@withLock true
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
            authorized(connection) { archive ->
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
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        @Volatile private var instance: CloudRuntime? = null
        fun get(context: Context): CloudRuntime = instance ?: synchronized(this) {
            instance ?: CloudRuntime(context.applicationContext).also { instance = it }
        }
    }
}
