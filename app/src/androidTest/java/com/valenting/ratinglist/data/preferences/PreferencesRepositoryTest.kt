package com.valenting.ratinglist.data.preferences

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreferencesRepositoryTest {
    @Test fun selectionsSurviveReopeningStore() = runBlocking<Unit> {
        // Isolated test file: never touch the user's live settings.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "preferences-test-${UUID.randomUUID()}.preferences_pb")
        var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        fun repository() = PreferencesRepository(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        try {
            withTimeout(10_000) {
                val initial = repository()
                assertNull(initial.preferences.first().darkTheme)
                assertTrue(initial.preferences.first().use24HourClock)
                assertEquals(false, initial.localSettings.first().languageSelected)
                assertEquals(false, initial.localSettings.first().themeSelected)
                initial.toggleTimeFormat()
                initial.toggleTheme(systemDark = false)
                initial.toggleLanguage()
                scope.coroutineContext[Job]!!.cancelAndJoin()
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val reopened = repository()
                val loaded = reopened.preferences.first()
                assertEquals(true, reopened.localSettings.first().languageSelected)
                assertEquals(true, loaded.darkTheme)
                assertEquals(AppLanguage.FRENCH, loaded.language)
                assertFalse(loaded.use24HourClock)
                reopened.toggleTheme(systemDark = true)
                reopened.toggleLanguage()
                assertEquals(AppPreferences(darkTheme = false, use24HourClock = false), reopened.preferences.first())
                reopened.restore(AppPreferences(AppLanguage.FRENCH, null))
                assertEquals(AppPreferences(AppLanguage.FRENCH, null), reopened.preferences.first())
                assertEquals(true, reopened.localSettings.first().languageSelected)
                assertEquals(true, reopened.localSettings.first().themeSelected)
            }
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }

    @Test fun explicitEnglishSurvivesReopeningWithoutChangingThemeOrClock() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "language-test-${UUID.randomUUID()}.preferences_pb")
        var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        fun repository() = PreferencesRepository(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        try {
            withTimeout(10_000) {
                val initial = repository()
                initial.toggleTheme(systemDark = false)
                initial.toggleTimeFormat()
                val before = initial.localSettings.first()
                assertEquals(false, before.languageSelected)
                assertEquals(AppLanguage.ENGLISH, before.preferences.language)
                initial.selectLanguage(AppLanguage.ENGLISH)
                assertEquals(true, initial.localSettings.first().languageSelected)
                assertEquals(before.preferences, initial.preferences.first())
                scope.coroutineContext[Job]!!.cancelAndJoin()
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val reopened = repository()
                assertEquals(LocalAppSettings(before.preferences, true), reopened.localSettings.first())
                reopened.selectLanguage(AppLanguage.FRENCH)
                assertEquals(AppLanguage.FRENCH, reopened.preferences.first().language)
                assertEquals(true, reopened.localSettings.first().languageSelected)
                reopened.restore(AppPreferences(AppLanguage.ENGLISH, null))
                assertEquals(LocalAppSettings(AppPreferences(), true, themeSelected = true), reopened.localSettings.first())
            }
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }

    @Test fun explicitThemeSelectionSurvivesRestoreOfSystemThemePreference() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "theme-test-${UUID.randomUUID()}.preferences_pb")
        var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        fun repository() = PreferencesRepository(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        try {
            withTimeout(10_000) {
                val initial = repository()
                initial.selectLanguage(AppLanguage.FRENCH)
                assertEquals(false, initial.localSettings.first().themeSelected)
                initial.selectTheme(false)
                assertEquals(true, initial.localSettings.first().themeSelected)
                assertEquals(AppPreferences(AppLanguage.FRENCH, false), initial.preferences.first())
                initial.restore(AppPreferences(AppLanguage.ENGLISH, null))
                assertEquals(true, initial.localSettings.first().themeSelected)
                scope.coroutineContext[Job]!!.cancelAndJoin()
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val reopened = repository()
                assertEquals(true, reopened.localSettings.first().themeSelected)
                assertEquals(AppPreferences(), reopened.preferences.first())
            }
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }
    @Test fun homeMenuAcknowledgmentIsSeparatePersistentAndNotPortable() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "home-menu-test-${UUID.randomUUID()}.preferences_pb")
        var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        fun repository() = PreferencesRepository(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        try {
            withTimeout(10_000) {
                val initial = repository()
                assertEquals(false, initial.localSettings.first().homeMenuAcknowledged)
                initial.restore(AppPreferences(AppLanguage.FRENCH, true))
                initial.acknowledgeWelcome()
                assertEquals(false, initial.localSettings.first().homeMenuAcknowledged)
                val portable = initial.preferences.first()
                initial.acknowledgeHomeMenu()
                initial.acknowledgeHomeMenu()
                assertEquals(true, initial.localSettings.first().homeMenuAcknowledged)
                assertEquals(portable, initial.preferences.first())
                scope.coroutineContext[Job]!!.cancelAndJoin()
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val reopened = repository()
                assertEquals(true, reopened.localSettings.first().homeMenuAcknowledged)
                reopened.restore(AppPreferences())
                assertEquals(true, reopened.localSettings.first().homeMenuAcknowledged)
                assertEquals(true, reopened.localSettings.first().welcomeAcknowledged)
                assertEquals(AppPreferences(), reopened.preferences.first())
            }
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }

    @Test fun welcomeAcknowledgmentSurvivesReopeningAndPortablePreferenceRestore() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "welcome-test-${UUID.randomUUID()}.preferences_pb")
        var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        fun repository() = PreferencesRepository(PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        try {
            withTimeout(10_000) {
                val initial = repository()
                assertEquals(false, initial.localSettings.first().welcomeAcknowledged)
                initial.restore(AppPreferences(AppLanguage.FRENCH, true))
                assertEquals(false, initial.localSettings.first().welcomeAcknowledged)
                val portable = initial.preferences.first()
                initial.acknowledgeWelcome()
                initial.acknowledgeWelcome()
                assertEquals(true, initial.localSettings.first().welcomeAcknowledged)
                assertEquals(portable, initial.preferences.first())
                scope.coroutineContext[Job]!!.cancelAndJoin()
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val reopened = repository()
                assertEquals(true, reopened.localSettings.first().welcomeAcknowledged)
                reopened.restore(AppPreferences())
                assertEquals(true, reopened.localSettings.first().welcomeAcknowledged)
                assertEquals(AppPreferences(), reopened.preferences.first())
            }
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }

}
