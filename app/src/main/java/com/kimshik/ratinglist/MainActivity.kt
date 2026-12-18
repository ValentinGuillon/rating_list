package com.kimshik.ratinglist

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
import com.kimshik.ratinglist.data.local.CollectionRepository
import com.kimshik.ratinglist.data.local.RatingListDatabase
import com.kimshik.ratinglist.ui.screens.home.HomeCollection
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.view.WindowCompat
import com.kimshik.ratinglist.data.preferences.PreferencesRepository
import com.kimshik.ratinglist.ui.localization.RatingListLanguage
import com.kimshik.ratinglist.ui.screens.home.HomeScreen
import com.kimshik.ratinglist.ui.theme.RatingListTheme
import java.io.IOException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        val repository = PreferencesRepository(applicationContext)
        val collections = CollectionRepository(RatingListDatabase.get(applicationContext)).collections
            .map { Result.success(it) }
            .catch { emit(Result.failure(it)) }
        setContent {
            val systemDark = isSystemInDarkTheme()
            val preferences by repository.preferences.collectAsState(initial = null)
            val collectionState by collections.collectAsState(initial = null)
            val current = preferences
            val darkTheme = current?.darkTheme ?: systemDark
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
                    if (current == null) {
                        Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        RatingListLanguage(current.language) {
                            val loaded = collectionState
                            if (loaded == null) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                            } else if (loaded.isFailure) {
                                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                                    Text(stringResource(R.string.database_read_error))
                                }
                            } else {
                                val rows = loaded.getOrThrow()
                                HomeScreen(
                                    collections = rows.filterNot { it.archived }.map { HomeCollection(it.id, it.name, it.cardCount) },
                                    hasArchives = rows.any { it.archived },
                                    darkTheme = darkTheme,
                                    preferencesAvailable = !current.readFailed,
                                    onToggleTheme = {
                                        scope.launch {
                                            try { repository.toggleTheme(systemDark) }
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
                            if (writeFailed) {
                                AlertDialog(
                                    onDismissRequest = { writeFailed = false },
                                    title = { Text(stringResource(R.string.settings_error_title)) },
                                    text = { Text(stringResource(R.string.settings_write_error)) },
                                    confirmButton = {
                                        TextButton(onClick = { writeFailed = false }) {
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
