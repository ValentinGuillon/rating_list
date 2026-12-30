package com.valenting.ratinglist

import com.valenting.ratinglist.ui.components.RatingListDialogButton
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import com.valenting.ratinglist.data.images.AndroidImageStorage
import com.valenting.ratinglist.data.cloud.CloudRuntime
import com.valenting.ratinglist.data.cloud.syncConflictNeedsAttention
import com.valenting.ratinglist.data.cloud.syncProblemNeedsAttention
import com.valenting.ratinglist.data.local.CollectionRepository
import com.valenting.ratinglist.data.local.RatingListDatabase
import com.valenting.ratinglist.data.reminders.ReminderRuntime
import com.valenting.ratinglist.ui.screens.reminders.ReminderAccessHost
import com.valenting.ratinglist.ui.navigation.RatingListNavigation
import com.valenting.ratinglist.ui.screens.backup.ProfileBackupHost
import com.valenting.ratinglist.ui.screens.onboarding.FirstLaunchLanguageHost
import com.valenting.ratinglist.ui.screens.onboarding.WelcomeMessageHost
import com.valenting.ratinglist.ui.screens.onboarding.WelcomeDriveDecision
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import com.valenting.ratinglist.data.preferences.PreferencesRepository
import com.valenting.ratinglist.ui.localization.RatingListLanguage
import com.valenting.ratinglist.ui.theme.RatingListTheme
import java.io.IOException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var notificationBatchId by mutableStateOf<String?>(null)
    private fun batchId(intent: Intent?): String? = intent?.data?.takeIf {
        intent.action == Intent.ACTION_VIEW && it.scheme == "ratinglist" && it.host == "reminder" && it.pathSegments.size == 1
    }?.lastPathSegment?.takeIf { id -> runCatching { java.util.UUID.fromString(id).toString() == id }.getOrDefault(false) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationBatchId = batchId(intent)
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingReminderBatch", notificationBatchId)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        ReminderRuntime.get(applicationContext).resume()
        CloudRuntime.get(applicationContext).setForeground(true)
    }
    override fun onPause() {
        CloudRuntime.get(applicationContext).setForeground(false)
        super.onPause()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationBatchId = if (savedInstanceState == null) batchId(intent) else savedInstanceState.getString("pendingReminderBatch")
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val repository = PreferencesRepository(applicationContext)
        val reminders = ReminderRuntime.get(applicationContext)
        val cloud = CloudRuntime.get(applicationContext)
        val collectionRepository = CollectionRepository(RatingListDatabase.get(applicationContext), images = AndroidImageStorage.get(applicationContext),
            reminderDeviceId = reminders.deviceId)
        val collections = collectionRepository.collections
            .map { Result.success(it) }
            .catch { emit(Result.failure(it)) }
        val profileStates = collectionRepository.profileState.catch { emit(null) }
        setContent {
            androidx.compose.runtime.LaunchedEffect(collectionRepository) {
                // Crash recovery only removes files after reading committed references.
                try { collectionRepository.initializeProfileState(); collectionRepository.recoverImages() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { /* Keep files if recovery cannot safely complete. */ }
            }
            val systemDark = isSystemInDarkTheme()
            val settings by repository.localSettings.collectAsState(initial = null)
            // Do not re-lock an already unlocked Home during a transient read failure.
            var homeMenuComplete by rememberSaveable { mutableStateOf(false) }
            SideEffect { if (settings?.homeMenuAcknowledged == true) homeMenuComplete = true }
            val homeMenuRequired = !homeMenuComplete && settings?.homeMenuAcknowledged != true
            val collectionState by collections.collectAsState(initial = null)
            val profileState by profileStates.collectAsState(initial = null)
            val sharedBinding by cloud.syncEnrollment.collectAsState(initial = null)
            val cloudLink by cloud.link.collectAsState()
            val syncReport by cloud.syncReport.collectAsState()
            val cloudPhase by cloud.phase.collectAsState()
            val syncProblem = syncProblemNeedsAttention(syncReport, cloudPhase, cloudLink, sharedBinding, cloud.namespace)
            val syncConflict = cloud.syncPreviewAvailable &&
                syncConflictNeedsAttention(syncReport, cloudLink, sharedBinding, cloud.namespace)
            val darkTheme = settings?.preferences?.darkTheme ?: systemDark
            val scope = rememberCoroutineScope()
            var writeFailed by remember { mutableStateOf(false) }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            RatingListTheme(darkTheme = darkTheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    FirstLaunchLanguageHost(settings, onSelectLanguage = repository::selectLanguage,
                        onSelectTheme = repository::selectTheme) { current ->
                        RatingListLanguage(current.language, current.use24HourClock) {
                            WelcomeMessageHost(
                                acknowledged = settings?.welcomeAcknowledged,
                                onAcknowledge = repository::acknowledgeWelcome,
                                driveContent = { finish, saving ->
                                    val loaded = collectionState
                                    if (loaded?.isSuccess == true && profileState != null) {
                                        // Use the same connection, legacy recovery and import
                                        // controls as the normal Home dialog. The introduction
                                        // stays in place until the explicit decision is saved.
                                        ProfileBackupHost(collectionRepository, repository,
                                            loaded.getOrThrow().isNotEmpty(), profileState,
                                            welcomeFinish = finish, welcomeSaving = saving) { _, _, cloudSection ->
                                            cloudSection { /* A staged restore stays on this page. */ }
                                        }
                                    } else {
                                        if (loaded?.isFailure == true) Text(stringResource(R.string.database_read_error))
                                        else CircularProgressIndicator()
                                        WelcomeDriveDecision(finish, {}, enabled = !saving, connectEnabled = false)
                                    }
                                },
                            ) {
                                val loaded = collectionState
                                if (loaded == null) {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                                } else if (loaded.isFailure) {
                                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Text(stringResource(R.string.database_read_error))
                                    }
                                } else {
                                    val rows = loaded.getOrThrow()
                                    ProfileBackupHost(collectionRepository, repository, rows.isNotEmpty(), profileState) { onImport, onExport, cloudSection ->
                                        RatingListNavigation(
                                            repository = collectionRepository,
                                            onImport = onImport, onExport = onExport, cloudSection = cloudSection,
                                            collections = rows, backupState = profileState, sharedProfile = sharedBinding != null,
                                            syncConflict = syncConflict, syncProblem = syncProblem,
                                            homeMenuRequired = homeMenuRequired,
                                            onAcknowledgeHomeMenu = {
                                                repository.acknowledgeHomeMenu()
                                                homeMenuComplete = true
                                            },
                                            notificationBatchId = notificationBatchId,
                                            onNotificationOpened = { notificationBatchId = null },
                                            darkTheme = darkTheme,
                                            preferencesAvailable = !current.readFailed,
                                            onToggleTheme = {
                                                scope.launch {
                                                    try { repository.toggleTheme(systemDark) }
                                                    catch (_: IOException) { writeFailed = true }
                                                }
                                            },
                                            onToggleTimeFormat = {
                                                scope.launch {
                                                    try { repository.toggleTimeFormat() }
                                                    catch (_: IOException) { writeFailed = true }
                                                }
                                            },
                                            onToggleLanguage = {
                                                scope.launch {
                                                    try { repository.toggleLanguage() }
                                                    catch (_: IOException) { writeFailed = true }
                                                }
                                            },
                                        )
                                    }
                                    if (!homeMenuRequired) ReminderAccessHost(reminders)
                                }
                                if (writeFailed) {
                                    AlertDialog(
                                        onDismissRequest = { writeFailed = false },
                                        title = { Text(stringResource(R.string.settings_error_title)) },
                                        text = { Text(stringResource(R.string.settings_write_error)) },
                                        confirmButton = {
                                            RatingListDialogButton(onClick = { writeFailed = false }) {
                                                Text(stringResource(R.string.action_close))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
