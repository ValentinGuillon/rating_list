package com.valenting.ratinglist

import android.content.ComponentName
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4

import org.junit.Test
import org.junit.runner.RunWith

import org.junit.Assert.*

/**
 * Instrumented test, which will execute on an Android device.
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        // Context of the app under test.
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.valenting.ratinglist.debug", appContext.packageName)
    }

    @Test
    fun debugAppHasDistinctLabel() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val packageManager = appContext.packageManager
        val launcherActivity = packageManager.getActivityInfo(
            ComponentName(appContext, MainActivity::class.java),
            0
        )

        assertEquals("Rating List (debug)", appContext.applicationInfo.loadLabel(packageManager).toString())
        assertEquals("Rating List (debug)", launcherActivity.loadLabel(packageManager).toString())
    }
}