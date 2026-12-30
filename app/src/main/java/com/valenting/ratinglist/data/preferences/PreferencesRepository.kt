package com.valenting.ratinglist.data.preferences

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen

// Exactly one DataStore instance for this file, regardless of Activity recreation.
private val Context.ratingListPreferences by preferencesDataStore(name = "rating_list_settings")

class PreferencesRepository(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.ratingListPreferences)

    private companion object {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val THEME_SELECTED = booleanPreferencesKey("startup_theme_selected")
        val WELCOME_ACKNOWLEDGED = booleanPreferencesKey("welcome_acknowledged")
        val HOME_MENU_ACKNOWLEDGED = booleanPreferencesKey("home_menu_acknowledged")
        val LANGUAGE = stringPreferencesKey("language")
        val USE_24_HOUR_CLOCK = booleanPreferencesKey("use_24_hour_clock")
    }

    val localSettings: Flow<LocalAppSettings> = store.data
        .map { stored ->
            LocalAppSettings.fromStored(stored[LANGUAGE], stored[DARK_THEME], stored[USE_24_HOUR_CLOCK], themeChosen = stored[THEME_SELECTED],
                welcomeAcknowledged = stored[WELCOME_ACKNOWLEDGED], homeMenuAcknowledged = stored[HOME_MENU_ACKNOWLEDGED])
        }
        .retryWhen { cause, attempt ->
            if (cause !is IOException) return@retryWhen false
            Log.w("RatingList", "Could not read preferences; retrying", cause)
            emit(LocalAppSettings.readFailure())
            delay((attempt + 1).coerceAtMost(10) * 1_000L)
            true
        }

    // Export, restore and notification formatting use the existing portable preferences model.
    val preferences: Flow<AppPreferences> = localSettings.map { it.preferences }

    /** The existing key itself records the explicit choice, including English. */
    suspend fun selectLanguage(language: AppLanguage) {
        store.edit { stored -> stored[LANGUAGE] = language.tag }
    }

    suspend fun selectTheme(dark: Boolean) {
        store.edit { stored -> stored[DARK_THEME] = dark; stored[THEME_SELECTED] = true }
    }

    /** A local introduction is not profile content and is never imported/exported. */
    suspend fun acknowledgeWelcome() {
        store.edit { stored -> stored[WELCOME_ACKNOWLEDGED] = true }
    }

    suspend fun acknowledgeHomeMenu() {
        store.edit { stored -> stored[HOME_MENU_ACKNOWLEDGED] = true }
    }

    suspend fun restore(preferences: AppPreferences) {
        require(!preferences.readFailed)
        store.edit { stored ->
            stored[LANGUAGE] = preferences.language.tag
            stored[USE_24_HOUR_CLOCK] = preferences.use24HourClock
            val dark = preferences.darkTheme
            // A portable system-theme preference does not undo completed onboarding.
            if (stored[DARK_THEME] != null || dark != null) stored[THEME_SELECTED] = true
            if (dark == null) stored.remove(DARK_THEME) else stored[DARK_THEME] = dark
        }
    }

    // Resolve toggles inside the transaction so rapid taps cannot lose an update.
    suspend fun toggleTheme(systemDark: Boolean) {
        store.edit { stored ->
            stored[DARK_THEME] = !(stored[DARK_THEME] ?: systemDark)
            stored[THEME_SELECTED] = true
        }
    }

    suspend fun toggleTimeFormat() {
        store.edit { stored -> stored[USE_24_HOUR_CLOCK] = !(stored[USE_24_HOUR_CLOCK] ?: true) }
    }

    suspend fun toggleLanguage() {
        store.edit { stored -> stored[LANGUAGE] = AppLanguage.fromTag(stored[LANGUAGE]).other().tag }
    }
}
