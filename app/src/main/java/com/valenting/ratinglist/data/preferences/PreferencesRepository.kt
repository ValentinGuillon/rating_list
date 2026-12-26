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
        val LANGUAGE = stringPreferencesKey("language")
        val USE_24_HOUR_CLOCK = booleanPreferencesKey("use_24_hour_clock")
    }

    val preferences: Flow<AppPreferences> = store.data
        .map { stored ->
            AppPreferences(
                language = AppLanguage.fromTag(stored[LANGUAGE]),
                darkTheme = stored[DARK_THEME],
                use24HourClock = stored[USE_24_HOUR_CLOCK] ?: true,
            )
        }
        .retryWhen { cause, attempt ->
            if (cause !is IOException) return@retryWhen false
            Log.w("RatingList", "Could not read preferences; retrying", cause)
            emit(AppPreferences(readFailed = true))
            delay((attempt + 1).coerceAtMost(10) * 1_000L)
            true
        }

    suspend fun restore(preferences: AppPreferences) {
        require(!preferences.readFailed)
        store.edit { stored ->
            stored[LANGUAGE] = preferences.language.tag
            stored[USE_24_HOUR_CLOCK] = preferences.use24HourClock
            val dark = preferences.darkTheme
            if (dark == null) stored.remove(DARK_THEME) else stored[DARK_THEME] = dark
        }
    }

    // Resolve toggles inside the transaction so rapid taps cannot lose an update.
    suspend fun toggleTheme(systemDark: Boolean) {
        store.edit { stored -> stored[DARK_THEME] = !(stored[DARK_THEME] ?: systemDark) }
    }

    suspend fun toggleTimeFormat() {
        store.edit { stored -> stored[USE_24_HOUR_CLOCK] = !(stored[USE_24_HOUR_CLOCK] ?: true) }
    }

    suspend fun toggleLanguage() {
        store.edit { stored -> stored[LANGUAGE] = AppLanguage.fromTag(stored[LANGUAGE]).other().tag }
    }
}
