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
                initial.toggleTimeFormat()
                initial.toggleTheme(systemDark = false)
                initial.toggleLanguage()
                scope.coroutineContext[Job]!!.cancelAndJoin()
                scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
                val reopened = repository()
                val loaded = reopened.preferences.first()
                assertEquals(true, loaded.darkTheme)
                assertEquals(AppLanguage.FRENCH, loaded.language)
                assertFalse(loaded.use24HourClock)
                reopened.toggleTheme(systemDark = true)
                reopened.toggleLanguage()
                assertEquals(AppPreferences(darkTheme = false, use24HourClock = false), reopened.preferences.first())
                reopened.restore(AppPreferences(AppLanguage.FRENCH, null))
                assertEquals(AppPreferences(AppLanguage.FRENCH, null), reopened.preferences.first())
            }
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            file.delete()
        }
    }
}
